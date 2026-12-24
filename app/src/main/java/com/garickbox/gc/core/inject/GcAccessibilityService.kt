package com.garickbox.gc.core.inject

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.garickbox.gc.core.data.GcPreferences
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.GyroConfig
import com.garickbox.gc.core.model.ScrollDirection
import com.garickbox.gc.core.overlay.OverlayRenderer
import com.garickbox.gc.core.overlay.TargetSnapper
import com.garickbox.gc.core.service.GcForegroundService
import com.garickbox.gc.feature.gyro.GyroAirMouseController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Pure Gyroscope Air-Mouse Accessibility Engine (Scenario 3, zero camera!).
 *
 *  - Gyroscope 50-100 Hz moves cursor smoothly with pre-tap history rollback
 *  - Body taps (1 / 2 / 3) trigger Click / Double-Click / Long-Click with crisp haptics
 *  - Volume Up   short -> Back | hold >= 480 ms -> Center cursor
 *  - Volume Down short -> Enter / Send (ACTION_IME_ENTER + smart button finder) | hold -> Long Click
 *  - Both Volume Up + Down together -> Pause / Resume (returns normal OS volume while paused)
 */
class GcAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Recovered from coroutine error", throwable)
        _lastStatusMessage.value = "Восстановлено после ошибки: ${throwable.javaClass.simpleName}"
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)

    private var windowManager: WindowManager? = null
    private var preferences: GcPreferences? = null
    private var overlayRenderer: OverlayRenderer? = null
    private var gyroController: GyroAirMouseController? = null
    private val targetSnapper = TargetSnapper()
    private val volumeController = VolumeKeyController()

    private var currentConfig = GyroConfig()
    private var lastTargetScanMs = 0L

    private var pendingHoldKey: VolumeKeyController.Key? = null
    private val holdTimeoutRunnable = Runnable {
        val k = pendingHoldKey ?: return@Runnable
        pendingHoldKey = null
        val isPaused = gyroController?.paused() == true
        val act = volumeController.onHoldTimeout(k, isPaused) ?: return@Runnable
        dispatchVolumeAction(act)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching {
            instance = this
            _isConnected.value = true

            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val prefs = GcPreferences(applicationContext)
            val renderer = OverlayRenderer(this, wm)
            val controller = GyroAirMouseController(
                context = this,
                windowManager = wm,
                overlayRenderer = renderer,
                targetSnapper = targetSnapper,
                onCommand = { cmd -> handleCommand(cmd) },
            )
            windowManager = wm
            preferences = prefs
            overlayRenderer = renderer
            gyroController = controller

            serviceScope.launch {
                prefs.configFlow.collect { cfg ->
                    currentConfig = cfg
                    renderer.applyConfig(cfg)
                    controller.updateConfig(cfg)
                    if (cfg.targetSnapEnabled && _isOverlayActive.value) {
                        scheduleTargetRefresh(force = true)
                    }
                }
            }
            _lastStatusMessage.value = "Готов (гироскоп без камеры)"
        }.onFailure { e ->
            Log.e(TAG, "onServiceConnected error", e)
            _lastStatusMessage.value = "Ошибка инициализации: ${e.javaClass.simpleName}"
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        val ev = event ?: return false
        val key = when (ev.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> VolumeKeyController.Key.UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> VolumeKeyController.Key.DOWN
            else -> return false
        }

        val active = _isOverlayActive.value
        val paused = gyroController?.paused() == true
        val decision = when (ev.action) {
            KeyEvent.ACTION_DOWN -> volumeController.onKeyDown(
                key = key,
                nowMs = SystemClock.uptimeMillis(),
                repeatCount = ev.repeatCount,
                isOverlayActive = active,
                isPaused = paused,
                interceptEnabled = currentConfig.volumeKeysEnabled,
            )
            KeyEvent.ACTION_UP -> volumeController.onKeyUp(
                key = key,
                isOverlayActive = active,
                isPaused = paused,
                interceptEnabled = currentConfig.volumeKeysEnabled,
            )
            else -> return false
        }

        if (decision.cancelHold) {
            mainHandler.removeCallbacks(holdTimeoutRunnable)
            pendingHoldKey = null
        }
        decision.scheduleHoldKey?.let { holdKey ->
            mainHandler.removeCallbacks(holdTimeoutRunnable)
            pendingHoldKey = holdKey
            mainHandler.postDelayed(holdTimeoutRunnable, VolumeKeyController.HOLD_MS)
        }
        decision.immediateAction?.let { act ->
            dispatchVolumeAction(act)
        }
        return decision.consume
    }

    private fun dispatchVolumeAction(action: VolumeKeyController.Action) {
        when (action) {
            VolumeKeyController.Action.BACK -> handleCommand(ControlCommand.Back)
            VolumeKeyController.Action.CENTER_CURSOR -> handleCommand(ControlCommand.CenterCursor)
            VolumeKeyController.Action.ENTER_OR_SEND -> handleCommand(ControlCommand.EnterOrSend)
            VolumeKeyController.Action.LONG_CLICK -> handleCommand(ControlCommand.LongClick)
            VolumeKeyController.Action.TOGGLE_PAUSE -> handleCommand(ControlCommand.TogglePause)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!_isOverlayActive.value || !currentConfig.targetSnapEnabled) return
        val type = event?.eventType ?: return
        val force = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (force ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            scheduleTargetRefresh(force = force)
        }
    }

    private fun scheduleTargetRefresh(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastTargetScanMs < TARGET_SCAN_THROTTLE_MS) return
        lastTargetScanMs = now
        val renderer = overlayRenderer ?: return
        val bounds = renderer.screenBounds()
        runCatching {
            targetSnapper.refreshFromRoot(rootInActiveWindow, bounds.width(), bounds.height())
        }.onFailure { e ->
            Log.w(TAG, "TargetSnapper refresh failed: ${e.message}")
        }
    }

    override fun onInterrupt() {
        val stop: () -> Unit = { stopControl() }
        mainHandler.post(stop)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        runCatching { stopControl() }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runCatching { stopControl() }
        runCatching { serviceScope.cancel() }
        if (instance === this) instance = null
        _isConnected.value = false
        super.onDestroy()
    }

    fun startControl() {
        val renderer = overlayRenderer ?: return
        val controller = gyroController ?: return
        runCatching {
            GcForegroundService.startSafe(this)
            volumeController.reset()
            renderer.attach(currentConfig)
            controller.start(currentConfig)
            _isOverlayActive.value = true
            _isPaused.value = false
            if (currentConfig.targetSnapEnabled) {
                scheduleTargetRefresh(force = true)
            }
            _lastStatusMessage.value = "Гироскоп активен"
            vibrate(25L, 120)
        }.onFailure { e ->
            Log.e(TAG, "startControl failed", e)
            _lastStatusMessage.value = "Не удалось запустить: ${e.javaClass.simpleName}"
        }
    }

    fun stopControl() {
        mainHandler.removeCallbacks(holdTimeoutRunnable)
        pendingHoldKey = null
        volumeController.reset()
        runCatching { gyroController?.stop() }
        targetSnapper.clear()
        runCatching {
            overlayRenderer?.setSnapTarget(null)
            overlayRenderer?.setTintMode("normal")
            overlayRenderer?.detach()
        }
        _isOverlayActive.value = false
        _isPaused.value = false
        _lastStatusMessage.value = "Управление остановлено"
        GcForegroundService.stopSafe(this)
    }

    fun centerCursorNow() {
        handleCommand(ControlCommand.CenterCursor)
    }

    fun togglePauseNow() {
        handleCommand(ControlCommand.TogglePause)
    }

    private fun handleCommand(cmd: ControlCommand) {
        val renderer = overlayRenderer ?: return
        runCatching {
            when (cmd) {
                is ControlCommand.MoveDelta -> renderer.moveDelta(cmd.dx, cmd.dy)
                is ControlCommand.MoveTo -> renderer.moveTo(cmd.x, cmd.y)
                is ControlCommand.CursorTint -> renderer.setTintMode(cmd.tint)
                is ControlCommand.SnapTarget -> renderer.setSnapTarget(cmd.rect)
                is ControlCommand.ClickAt -> {
                    vibrate(18L, 140)
                    performTapWithHiding(cmd.point, 65L)
                }
                is ControlCommand.DoubleClickAt -> {
                    vibrate(18L, 160)
                    performTapWithHiding(cmd.point, 55L)
                    val second: () -> Unit = {
                        vibrate(18L, 160)
                        performTapWithHiding(cmd.point, 55L)
                    }
                    mainHandler.postDelayed(second, 135L)
                }
                is ControlCommand.LongClickAt -> {
                    vibrate(45L, 210)
                    performTapWithHiding(cmd.point, 650L)
                }
                ControlCommand.Click -> {
                    vibrate(18L, 140)
                    performTapWithHiding(renderer.currentPoint, 65L)
                }
                ControlCommand.DoubleClick -> {
                    val pt = renderer.currentPoint
                    vibrate(18L, 160)
                    performTapWithHiding(pt, 55L)
                    val second: () -> Unit = { performTapWithHiding(pt, 55L) }
                    mainHandler.postDelayed(second, 135L)
                }
                ControlCommand.LongClick -> {
                    vibrate(45L, 210)
                    performTapWithHiding(renderer.currentPoint, 650L)
                }
                ControlCommand.Back -> {
                    vibrate(20L, 120)
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    _lastStatusMessage.value = "Назад"
                }
                ControlCommand.EnterOrSend -> {
                    vibrate(22L, 150)
                    performEnterOrSend()
                }
                ControlCommand.CenterCursor -> {
                    vibrate(24L, 130)
                    gyroController?.resetMotion()
                    renderer.center()
                    _lastStatusMessage.value = "Курсор по центру"
                }
                ControlCommand.TogglePause -> {
                    val next = !(gyroController?.paused() == true)
                    gyroController?.setPaused(next)
                    _isPaused.value = next
                    vibrate(if (next) 35L else 20L, 150)
                    _lastStatusMessage.value = if (next) "Пауза (громкость обычная)" else "Гироскоп активен"
                }
                is ControlCommand.Scroll -> performScroll(cmd.direction)
                ControlCommand.HideControls -> stopControl()
            }
        }.onFailure { e ->
            Log.e(TAG, "handleCommand error for $cmd", e)
        }
    }

    private fun performEnterOrSend() {
        val root = runCatching { rootInActiveWindow }.getOrNull()
        if (root != null) {
            // 1. Native ACTION_IME_ENTER (Android 11+) on currently focused text field
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                if (focused != null) {
                    val ok = runCatching {
                        focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }.getOrDefault(false)
                    if (ok) {
                        _lastStatusMessage.value = "Enter / Отправка (IME)"
                        return
                    }
                }
            }
            // 2. Smart search for Send / Submit / Search button on screen
            val sendBtn = findSendButtonNode(root, 0)
            if (sendBtn != null) {
                val ok = runCatching {
                    sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }.getOrDefault(false)
                if (ok) {
                    _lastStatusMessage.value = "Нажата кнопка «Отправить»"
                    return
                }
            }
        }
        // 3. Fallback click at cursor position
        overlayRenderer?.currentPoint?.let { pt ->
            performTapWithHiding(pt, 60L)
            _lastStatusMessage.value = "Клик по курсору (поле ввода не найдено)"
        }
    }

    private fun findSendButtonNode(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 20) return null
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        if (!visible) return null
        if (node.isClickable) {
            val label = buildString {
                node.contentDescription?.let { append(it).append(' ') }
                node.text?.let { append(it) }
            }.lowercase()
            if (SEND_KEYWORDS.any { label.contains(it) }) {
                return node
            }
        }
        val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(48)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val hit = findSendButtonNode(child, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    private fun performTapWithHiding(pt: CursorPoint, durationMs: Long) {
        val hidHud = gyroController?.temporarilyHideIfCovering(pt) == true
        val restoreAll: () -> Unit = {
            if (hidHud) gyroController?.restoreVisibility()
        }
        val exec: () -> Unit = {
            runCatching {
                val path = Path().apply { moveTo(pt.x, pt.y) }
                val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val ok = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            restoreAll()
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            restoreAll()
                            tryNodeClickFallback(pt)
                        }
                    },
                    mainHandler,
                )
                if (!ok) {
                    restoreAll()
                    tryNodeClickFallback(pt)
                }
            }.onFailure { e ->
                Log.w(TAG, "dispatchGesture failed: ${e.message}")
                restoreAll()
                tryNodeClickFallback(pt)
            }
        }
        if (hidHud) mainHandler.postDelayed(exec, 45L) else exec()
    }

    private fun performScroll(direction: ScrollDirection) {
        val renderer = overlayRenderer ?: return
        val b = renderer.screenBounds()
        val cx = b.width() * 0.5f
        val cy = b.height() * 0.5f
        val dy = b.height() * 0.28f
        val dx = b.width() * 0.32f
        val (from, to) = when (direction) {
            ScrollDirection.DOWN -> CursorPoint(cx, cy + dy) to CursorPoint(cx, cy - dy)
            ScrollDirection.UP -> CursorPoint(cx, cy - dy) to CursorPoint(cx, cy + dy)
            ScrollDirection.RIGHT -> CursorPoint(cx + dx, cy) to CursorPoint(cx - dx, cy)
            ScrollDirection.LEFT -> CursorPoint(cx - dx, cy) to CursorPoint(cx + dx, cy)
        }
        runCatching {
            val path = Path().apply {
                moveTo(from.x, from.y)
                lineTo(to.x, to.y)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, mainHandler)
        }
    }

    private fun tryNodeClickFallback(pt: CursorPoint) {
        runCatching {
            val root = rootInActiveWindow ?: return
            val target = findClickableNodeAt(root, pt.x.toInt(), pt.y.toInt(), 0)
            if (target != null) {
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                _lastStatusMessage.value = "Клик (fallback ACTION_CLICK)"
            }
        }.onFailure { e ->
            Log.w(TAG, "Node fallback error: ${e.message}")
        }
    }

    private fun findClickableNodeAt(
        node: AccessibilityNodeInfo,
        x: Int,
        y: Int,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (depth > 24) return null
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }.onFailure { return null }
        if (!rect.contains(x, y)) return null
        val count = node.childCount.coerceAtMost(64)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val hit = findClickableNodeAt(child, x, y, depth + 1)
            if (hit != null) return hit
        }
        return if (node.isClickable || node.isCheckable) node else null
    }

    private fun vibrate(durationMs: Long, amplitude: Int) {
        if (!currentConfig.hapticEnabled) return
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createOneShot(durationMs, amplitude.coerceIn(1, 255)))
            }
        }
    }

    companion object {
        private const val TAG = "GcAccessibility"
        private const val TARGET_SCAN_THROTTLE_MS = 450L
        private val SEND_KEYWORDS = listOf(
            "отправить", "отпр.", "send", "поиск", "search", "готово", "done", "enter", "найти",
        )

        @Volatile
        var instance: GcAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isOverlayActive = MutableStateFlow(false)
        val isOverlayActive: StateFlow<Boolean> = _isOverlayActive.asStateFlow()

        private val _isPaused = MutableStateFlow(false)
        val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

        private val _lastStatusMessage = MutableStateFlow("Ожидание запуска")
        val lastStatusMessage: StateFlow<String> = _lastStatusMessage.asStateFlow()
    }
}
