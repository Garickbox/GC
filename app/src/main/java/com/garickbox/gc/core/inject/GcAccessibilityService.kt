package com.garickbox.gc.core.inject

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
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
import com.garickbox.gc.feature.mode3.ExternalStubControlSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Core accessibility execution engine:
 *  - Manages the FLAG_NOT_TOUCHABLE virtual cursor overlay (TYPE_ACCESSIBILITY_OVERLAY).
 *  - Dispatches real taps, long clicks, swipes and scrolls via dispatchGesture().
 *  - Falls back to AccessibilityNodeInfo ACTION_CLICK if dispatchGesture fails or is blocked.
 *  - Hosts ModeRegistry so ControlSources can be switched live without restarting the app.
 */
class GcAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private lateinit var preferences: GcPreferences
    private lateinit var overlayRenderer: OverlayRenderer
    private lateinit var modeRegistry: ModeRegistry

    private var activeSource: ControlSource? = null
    private var currentConfig = ModeConfig()
    private var dragModeActive = false
    private var dragAnchor: CursorPoint? = null

    private var touchpadSource: TouchpadControlSource? = null
    private var gazeSource: GazeControlSource? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        preferences = GcPreferences(this)
        overlayRenderer = OverlayRenderer(this, windowManager)

        touchpadSource = TouchpadControlSource(this, windowManager)
        gazeSource = GazeControlSource(this, preferences)
        modeRegistry = ModeRegistry().apply {
            register(touchpadSource!!)
            register(gazeSource!!)
            register(ExternalStubControlSource())
        }

        serviceScope.launch {
            preferences.configFlow.collect { cfg ->
                val modeChanged = cfg.activeModeId != currentConfig.activeModeId
                currentConfig = cfg
                overlayRenderer.applyConfig(cfg)
                if (_isOverlayActive.value) {
                    if (modeChanged) {
                        switchActiveSource(cfg.activeModeId)
                    } else {
                        activeSource?.updateConfig(cfg)
                    }
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        mainHandler.post { stopControl() }
    }

    override fun onDestroy() {
        stopControl()
        serviceScope.cancel()
        if (instance === this) instance = null
        _isConnected.value = false
        super.onDestroy()
    }

    fun availableModes(): List<ControlSource> =
        if (::modeRegistry.isInitialized) modeRegistry.all() else emptyList()

    fun startControl(modeId: String? = null) {
        if (!::overlayRenderer.isInitialized) return
        val targetMode = modeId ?: currentConfig.activeModeId
        if (targetMode != currentConfig.activeModeId) {
            currentConfig = currentConfig.copy(activeModeId = targetMode)
        }
        overlayRenderer.attach(currentConfig)
        switchActiveSource(targetMode)
        _isOverlayActive.value = true
        _lastStatusMessage.value = "Активно: ${activeSource?.title ?: targetMode}"

        runCatching {
            val useCamera = activeSource?.requiresCamera == true
            startForegroundService(GcForegroundService.startIntent(this, useCamera))
        }
    }

    fun stopControl() {
        activeSource?.stop()
        activeSource = null
        dragModeActive = false
        dragAnchor = null
        if (::overlayRenderer.isInitialized) {
            overlayRenderer.setDragMode(false)
            overlayRenderer.setDwellProgress(0f)
            overlayRenderer.detach()
        }
        _isOverlayActive.value = false
        _lastStatusMessage.value = "Управление остановлено"
        runCatching {
            stopService(Intent(this, GcForegroundService::class.java))
        }
    }

    private fun switchActiveSource(modeId: String) {
        activeSource?.stop()
        val next = modeRegistry.get(modeId) ?: modeRegistry.default() ?: return
        activeSource = next
        next.start(serviceScope, currentConfig) { cmd ->
            mainHandler.post { handleCommand(cmd) }
        }
        _lastStatusMessage.value = "Режим: ${next.title}"
    }

    private fun handleCommand(cmd: ControlCommand) {
        when (cmd) {
            is ControlCommand.MoveDelta ->
                overlayRenderer.moveDelta(cmd.dx, cmd.dy, currentConfig.cursorSpeed)

            is ControlCommand.MoveTo ->
                overlayRenderer.moveTo(cmd.x, cmd.y)

            is ControlCommand.DwellProgress ->
                overlayRenderer.setDwellProgress(cmd.progress)

            ControlCommand.Click -> {
                val pt = overlayRenderer.currentPoint
                if (dragModeActive) {
                    val anchor = dragAnchor
                    if (anchor == null) {
                        dragAnchor = pt
                        _lastStatusMessage.value = "Перетаскивание: наведи цель и снова нажми Клик"
                    } else {
                        performSwipe(anchor, pt, 360L)
                        dragAnchor = null
                        dragModeActive = false
                        overlayRenderer.setDragMode(false)
                    }
                } else {
                    performTapWithHiding(pt, 65L)
                }
            }

            ControlCommand.DoubleClick -> {
                val pt = overlayRenderer.currentPoint
                performTapWithHiding(pt, 55L)
                mainHandler.postDelayed({ performTapWithHiding(pt, 55L) }, 140L)
            }

            ControlCommand.LongClick -> {
                performTapWithHiding(overlayRenderer.currentPoint, 650L)
            }

            is ControlCommand.Swipe ->
                performSwipe(cmd.from, cmd.to, cmd.durationMs)

            is ControlCommand.Scroll -> performScroll(cmd.direction)

            ControlCommand.ToggleDragMode -> {
                dragModeActive = !dragModeActive
                dragAnchor = if (dragModeActive) overlayRenderer.currentPoint else null
                overlayRenderer.setDragMode(dragModeActive)
                _lastStatusMessage.value = if (dragModeActive) {
                    "Режим перетаскивания включён"
                } else {
                    "Режим перетаскивания выключен"
                }
            }

            ControlCommand.HideControls -> stopControl()
        }
    }

    private fun performTapWithHiding(pt: CursorPoint, durationMs: Long) {
        val hid = touchpadSource?.temporarilyHideIfCovering(pt) == true
        val exec = {
            val path = Path().apply { moveTo(pt.x, pt.y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val ok = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (hid) touchpadSource?.restoreVisibility()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (hid) touchpadSource?.restoreVisibility()
                        tryNodeClickFallback(pt)
                    }
                },
                mainHandler,
            )
            if (!ok) {
                if (hid) touchpadSource?.restoreVisibility()
                tryNodeClickFallback(pt)
            }
        }
        if (hid) mainHandler.postDelayed(exec, 45L) else exec()
    }

    private fun performSwipe(from: CursorPoint, to: CursorPoint, durationMs: Long) {
        val path = Path().apply {
            moveTo(from.x, from.y)
            lineTo(to.x, to.y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, mainHandler)
    }

    private fun performScroll(direction: ScrollDirection) {
        val b = overlayRenderer.screenBounds()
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

    /**
     * Fallback for Android 14-16 sensitive views or cancelled gestures:
     * walk the active window node tree and invoke ACTION_CLICK on the smallest hit node.
     */
    private fun tryNodeClickFallback(pt: CursorPoint) {
        val root = rootInActiveWindow ?: return
        val target = findClickableNodeAt(root, pt.x.toInt(), pt.y.toInt())
        if (target != null) {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            _lastStatusMessage.value = "Клик выполнен через fallback ACTION_CLICK"
        } else {
            _lastStatusMessage.value = "Система заблокировала жест в этой области"
        }
    }

    private fun findClickableNodeAt(node: AccessibilityNodeInfo, x: Int, y: Int): AccessibilityNodeInfo? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.contains(x, y)) return null

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findClickableNodeAt(child, x, y)
            if (hit != null) return hit
        }
        return if (node.isClickable) node else null
    }

    companion object {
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
