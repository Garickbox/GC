package com.garickbox.gc.core.inject

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.control.ModeRegistry
import com.garickbox.gc.core.data.GcPreferences
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.ModeConfig
import com.garickbox.gc.core.model.ScrollDirection
import com.garickbox.gc.core.overlay.OverlayRenderer
import com.garickbox.gc.core.service.GcForegroundService
import com.garickbox.gc.feature.mode1.TouchpadControlSource
import com.garickbox.gc.feature.mode2.GazeControlSource
import com.garickbox.gc.feature.mode2.TargetSnapper
import com.garickbox.gc.feature.mode3.ExternalStubControlSource
import com.garickbox.gc.feature.mode4.GyroControlSource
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
 * Core accessibility execution engine hardened against crashes:
 *  - Every framework boundary is guarded so Android 13-16 runtime errors never unbind the service
 *  - Event-driven TargetSnapper cache (throttled >= 450 ms, never polled per camera frame)
 *  - Supports ControlCommand.Back (GLOBAL_ACTION_BACK) and ControlCommand.SnapTarget
 *  - Feeds snapped-target click feedback into ImplicitCalibrator for silent auto-calibration
 *  - Explicit () -> Unit Runnable typing for mainHandler.post / postDelayed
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
    private var modeRegistry: ModeRegistry? = null
    private val targetSnapper = TargetSnapper()

    private var activeSource: ControlSource? = null
    private var currentConfig = ModeConfig()
    private var dragModeActive = false
    private var dragAnchor: CursorPoint? = null
    private var lastTargetScanMs = 0L

    private var touchpadSource: TouchpadControlSource? = null
    private var gazeSource: GazeControlSource? = null
    private var gyroSource: GyroControlSource? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching {
            instance = this
            _isConnected.value = true

            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val prefs = GcPreferences(applicationContext)
            windowManager = wm
            preferences = prefs
            overlayRenderer = OverlayRenderer(this, wm)
            touchpadSource = TouchpadControlSource(this, wm)
            gazeSource = GazeControlSource(this, wm, prefs, targetSnapper)
            gyroSource = GyroControlSource(this, wm, targetSnapper)

            modeRegistry = ModeRegistry().apply {
                register(touchpadSource!!)
                register(gazeSource!!)
                register(gyroSource!!)
                register(ExternalStubControlSource())
            }

            serviceScope.launch {
                prefs.configFlow.collect { cfg ->
                    val modeChanged = cfg.activeModeId != currentConfig.activeModeId
                    currentConfig = cfg
                    overlayRenderer?.applyConfig(cfg)
                    activeSource?.updateConfig(cfg)
                    if (modeChanged && _isOverlayActive.value) {
                        val wantsCamera = (modeRegistry?.get(cfg.activeModeId)?.requiresCamera == true) || (cfg.activeModeId == "mode4_gyro" && cfg.gyroWinkClickEnabled)
                        GcForegroundService.startSafe(this@GcAccessibilityService, wantsCamera)
                        switchActiveSource(cfg.activeModeId)
                    }
                    if ((cfg.activeModeId == "mode2_gaze" || cfg.activeModeId == "mode4_gyro") && cfg.targetSnapEnabled && _isOverlayActive.value) {
                        scheduleTargetRefresh(force = true)
                    }
                }
            }
            _lastStatusMessage.value = "Сервис готов"
        }.onFailure { e ->
            Log.e(TAG, "onServiceConnected error", e)
            _lastStatusMessage.value = "Ошибка инициализации: ${e.javaClass.simpleName}"
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val snapMode = currentConfig.activeModeId == "mode2_gaze" || currentConfig.activeModeId == "mode4_gyro"
        if (!_isOverlayActive.value || !snapMode || !currentConfig.targetSnapEnabled) {
            return
        }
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
            val root = rootInActiveWindow
            targetSnapper.refreshFromRoot(root, bounds.width(), bounds.height())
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

    fun availableModes(): List<ControlSource> = modeRegistry?.all() ?: emptyList()

    fun startControl(modeId: String? = null) {
        val renderer = overlayRenderer ?: return
        runCatching {
            val targetMode = modeId ?: currentConfig.activeModeId
            if (targetMode != currentConfig.activeModeId) {
                currentConfig = currentConfig.copy(activeModeId = targetMode)
            }
            val useCamera = (modeRegistry?.get(targetMode)?.requiresCamera == true) || (targetMode == "mode4_gyro" && currentConfig.gyroWinkClickEnabled)
            GcForegroundService.startSafe(this, useCamera)
            renderer.attach(currentConfig)
            switchActiveSource(targetMode)
            _isOverlayActive.value = true
            if ((targetMode == "mode2_gaze" || targetMode == "mode4_gyro") && currentConfig.targetSnapEnabled) {
                scheduleTargetRefresh(force = true)
            }
            _lastStatusMessage.value = "Активно: ${activeSource?.title ?: targetMode}"
        }.onFailure { e ->
            Log.e(TAG, "startControl failed", e)
            _lastStatusMessage.value = "Не удалось запустить: ${e.javaClass.simpleName}"
        }
    }

    fun stopControl() {
        runCatching { activeSource?.stop() }
        activeSource = null
        dragModeActive = false
        dragAnchor = null
        targetSnapper.clear()
        runCatching {
            overlayRenderer?.setDragMode(false)
            overlayRenderer?.setSnapTarget(null)
            overlayRenderer?.setTintMode("normal")
            overlayRenderer?.setDwellProgress(0f)
            overlayRenderer?.detach()
        }
        _isOverlayActive.value = false
        _lastStatusMessage.value = "Управление остановлено"
        GcForegroundService.stopSafe(this)
    }

    fun reloadCalibrationIfActive() {
        gazeSource?.reloadCalibration()
    }

    fun resetAutoBiasIfActive() {
        gazeSource?.resetAutoBias()
    }

    private fun switchActiveSource(modeId: String) {
        runCatching { activeSource?.stop() }
        overlayRenderer?.setSnapTarget(null)
        overlayRenderer?.setTintMode("normal")
        overlayRenderer?.setDwellProgress(0f)
        val reg = modeRegistry ?: return
        val next = reg.get(modeId) ?: reg.default() ?: return
        activeSource = next
        runCatching {
            next.start(serviceScope, currentConfig) { cmd ->
                val runCmd: () -> Unit = { handleCommand(cmd) }
                mainHandler.post(runCmd)
            }
            _lastStatusMessage.value = "Режим: ${next.title}"
        }.onFailure { e ->
            Log.e(TAG, "switchActiveSource failed for $modeId", e)
            _lastStatusMessage.value = "Ошибка режима $modeId: ${e.message}"
        }
    }

    private fun handleCommand(cmd: ControlCommand) {
        val renderer = overlayRenderer ?: return
        runCatching {
            when (cmd) {
                is ControlCommand.MoveDelta ->
                    renderer.moveDelta(cmd.dx, cmd.dy, if (cmd.rawPixels) 1f else currentConfig.cursorSpeed, bypassFilter = cmd.rawPixels)
                is ControlCommand.MoveTo ->
                    renderer.moveTo(cmd.x, cmd.y)
                is ControlCommand.DwellProgress ->
                    renderer.setDwellProgress(cmd.progress)
                is ControlCommand.CursorTint ->
                    renderer.setTintMode(cmd.tint)
                is ControlCommand.SnapTarget ->
                    renderer.setSnapTarget(cmd.rect)
                ControlCommand.Click -> {
                    val pt = renderer.currentPoint
                    if (dragModeActive) {
                        val anchor = dragAnchor
                        if (anchor == null) {
                            dragAnchor = pt
                            _lastStatusMessage.value = "Перетаскивание: наведи цель и кликни"
                        } else {
                            performSwipe(anchor, pt, 360L)
                            dragAnchor = null
                            dragModeActive = false
                            renderer.setDragMode(false)
                        }
                    } else {
                        if (currentConfig.activeModeId == "mode2_gaze" && currentConfig.cursorDriver != "nose") {
                            gazeSource?.onTargetClicked(gazeSource?.currentSnappedRect())
                        }
                        performTapWithHiding(pt, 65L)
                    }
                }
                ControlCommand.DoubleClick -> {
                    val pt = renderer.currentPoint
                    performTapWithHiding(pt, 55L)
                    val secondTap: () -> Unit = { performTapWithHiding(pt, 55L) }
                    mainHandler.postDelayed(secondTap, 140L)
                }
                ControlCommand.LongClick -> {
                    performTapWithHiding(renderer.currentPoint, 650L)
                }
                ControlCommand.Back -> {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    _lastStatusMessage.value = "Жест: Назад"
                }
                is ControlCommand.Swipe ->
                    performSwipe(cmd.from, cmd.to, cmd.durationMs)
                is ControlCommand.Scroll -> performScroll(cmd.direction)
                ControlCommand.ToggleDragMode -> {
                    dragModeActive = !dragModeActive
                    dragAnchor = if (dragModeActive) renderer.currentPoint else null
                    renderer.setDragMode(dragModeActive)
                    _lastStatusMessage.value = if (dragModeActive) {
                        "Режим перетаскивания включён"
                    } else {
                        "Режим перетаскивания выключен"
                    }
                }
                ControlCommand.HideControls -> stopControl()
            }
        }.onFailure { e ->
            Log.e(TAG, "handleCommand error for $cmd", e)
        }
    }

    private fun performTapWithHiding(pt: CursorPoint, durationMs: Long) {
        val hidPad = touchpadSource?.temporarilyHideIfCovering(pt) == true
        val hidGaze = gazeSource?.temporarilyHideIfCovering(pt) == true
        val hidGyro = gyroSource?.temporarilyHideIfCovering(pt) == true
        val restoreAll: () -> Unit = {
            if (hidPad) touchpadSource?.restoreVisibility()
            if (hidGaze) gazeSource?.restoreVisibility()
            if (hidGyro) gyroSource?.restoreVisibility()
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
        if (hidPad || hidGaze || hidGyro) mainHandler.postDelayed(exec, 45L) else exec()
    }

    private fun performSwipe(from: CursorPoint, to: CursorPoint, durationMs: Long) {
        runCatching {
            val path = Path().apply {
                moveTo(from.x, from.y)
                lineTo(to.x, to.y)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1200L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, mainHandler)
        }.onFailure { e ->
            Log.w(TAG, "performSwipe failed: ${e.message}")
        }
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
        performSwipe(from, to, 280L)
    }

    private fun tryNodeClickFallback(pt: CursorPoint) {
        runCatching {
            val root = rootInActiveWindow ?: return
            val target = findClickableNodeAt(root, pt.x.toInt(), pt.y.toInt(), 0)
            if (target != null) {
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                _lastStatusMessage.value = "Клик через fallback ACTION_CLICK"
            } else {
                _lastStatusMessage.value = "Система заблокировала жест в этой области"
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

    companion object {
        private const val TAG = "GcAccessibility"
        private const val TARGET_SCAN_THROTTLE_MS = 450L

        @Volatile
        var instance: GcAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isOverlayActive = MutableStateFlow(false)
        val isOverlayActive: StateFlow<Boolean> = _isOverlayActive.asStateFlow()

        private val _lastStatusMessage = MutableStateFlow("Ожидание запуска")
        val lastStatusMessage: StateFlow<String> = _lastStatusMessage.asStateFlow()
    }
}
