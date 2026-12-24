package com.garickbox.gc.feature.mode2

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.data.GcPreferences
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.core.model.GazeTrackerState
import com.garickbox.gc.core.model.ModeConfig
import com.garickbox.gc.core.model.ScrollDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Mode 2 (Gaze / Head-tracking) controller powered by MediaPipeGazeTracker.
 *
 *  - Left eye close (150..740 ms): Tap (Click)
 *  - Left eye hold  (750..2200 ms): Long Click (rose ring indicator)
 *  - Both eyes blink together: ignored as natural blink
 *  - Right eye hold (>= 480 ms): Toggle Pause / Lock cursor (violet ring)
 *  - Cursor position freezes during a wink so it never slips off target
 *  - Optional Dwell-click and Screen-Edge Auto-Scroll
 *  - Compact floating mini-HUD (status dot, Pause, Click, Scroll, Close)
 */
class GazeControlSource(
    private val context: Context,
    private val windowManager: WindowManager,
    private val preferences: GcPreferences,
) : ControlSource {

    override val id: String = "mode2_gaze"
    override val title: String = "Режим 2 · Взгляд (Камера)"
    override val description: String =
        "MediaPipe трекинг глаз, 20+ точек калибровки, клик левым глазом, пауза правым."
    override val requiresCamera: Boolean = true

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tracker = MediaPipeGazeTracker.shared(context)

    private var job: Job? = null
    private var statusJob: Job? = null
    private var activeScope: CoroutineScope? = null
    private var config = ModeConfig()
    private var calibration: GazeCalibrationModel? = null
    private var sink: ((ControlCommand) -> Unit)? = null

    private var isPaused = false
    private var lastMappedPoint: CursorPoint? = null

    private var leftDownMs = 0L
    private var leftLongNotified = false

    private var rightDownMs = 0L
    private var rightActionFired = false

    private var dwellAnchor: CursorPoint? = null
    private var dwellStartMs = 0L
    private var dwellFired = false

    private var edgeScrollEnterMs = 0L
    private var lastEdgeScrollFireMs = 0L
    private var currentEdgeDir: ScrollDirection? = null

    private var hudView: LinearLayout? = null
    private var hudLp: WindowManager.LayoutParams? = null
    private var statusDot: View? = null
    private var pauseBtn: TextView? = null
    private var temporarilyHidden = false

    override fun start(scope: CoroutineScope, config: ModeConfig, sink: (ControlCommand) -> Unit) {
        this.config = config
        this.sink = sink
        this.activeScope = scope
        isPaused = false
        resetGestures()

        job?.cancel()
        statusJob?.cancel()

        job = scope.launch {
            calibration = preferences.calibrationFlow.firstOrNull()
        }
        statusJob = scope.launch {
            tracker.status.collect { snap ->
                mainHandler.post { updateHudStatus(snap.state) }
            }
        }

        mainHandler.post { attachMiniHud() }
        tracker.acquire(OWNER_ID) { sample ->
            mainHandler.post { processSample(sample) }
        }
    }

    override fun updateConfig(config: ModeConfig) {
        this.config = config
    }

    fun reloadCalibration() {
        activeScope?.launch {
            calibration = preferences.calibrationFlow.firstOrNull()
        }
    }

    override fun stop() {
        tracker.release(OWNER_ID)
        job?.cancel()
        statusJob?.cancel()
        job = null
        statusJob = null
        activeScope = null
        sink?.invoke(ControlCommand.DwellProgress(0f))
        sink?.invoke(ControlCommand.CursorTint("normal"))
        sink = null
        isPaused = false
        resetGestures()
        mainHandler.post { detachMiniHud() }
    }

    fun temporarilyHideIfCovering(pt: CursorPoint): Boolean {
        val v = hudView ?: return false
        if (v.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val rect = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        if (!rect.contains(pt.x.toInt(), pt.y.toInt())) return false
        v.visibility = View.INVISIBLE
        temporarilyHidden = true
        return true
    }

    fun restoreVisibility() {
        if (!temporarilyHidden) return
        temporarilyHidden = false
        hudView?.visibility = View.VISIBLE
    }

    private fun resetGestures() {
        leftDownMs = 0L
        leftLongNotified = false
        rightDownMs = 0L
        rightActionFired = false
        dwellAnchor = null
        dwellFired = false
        edgeScrollEnterMs = 0L
        currentEdgeDir = null
    }

    private fun processSample(sample: GazeSample) {
        val out = sink ?: return
        val now = System.currentTimeMillis()
        val dm = context.resources.displayMetrics
        val closeTh = config.blinkThreshold.coerceIn(0.35f, 0.80f)
        val openTh = (closeTh - 0.22f).coerceAtLeast(0.18f)

        val rawLeft = if (config.swapEyes) sample.rightBlinkScore else sample.leftBlinkScore
        val rawRight = if (config.swapEyes) sample.leftBlinkScore else sample.rightBlinkScore

        val leftClosed = if (leftDownMs != 0L) rawLeft > openTh else rawLeft > closeTh
        val rightClosed = if (rightDownMs != 0L) rawRight > openTh else rawRight > closeTh
        val bothClosed = rawLeft > closeTh && rawRight > closeTh

        if (config.rightEyePauseEnabled) {
            if (rightClosed && !leftClosed) {
                if (rightDownMs == 0L) {
                    rightDownMs = now
                    rightActionFired = false
                } else if (!rightActionFired && now - rightDownMs >= 480L) {
                    rightActionFired = true
                    togglePause()
                }
            } else {
                rightDownMs = 0L
                rightActionFired = false
            }
        } else {
            rightDownMs = 0L
            rightActionFired = false
        }

        if (isPaused) {
            out(ControlCommand.DwellProgress(0f))
            out(ControlCommand.CursorTint("paused"))
            return
        }

        if (bothClosed) {
            leftDownMs = 0L
            leftLongNotified = false
            out(ControlCommand.DwellProgress(0f))
            out(ControlCommand.CursorTint("normal"))
            return
        }

        if (config.leftEyeClickEnabled) {
            if (leftClosed) {
                if (leftDownMs == 0L) {
                    leftDownMs = now
                    leftLongNotified = false
                    out(ControlCommand.CursorTint("wink"))
                } else {
                    val held = now - leftDownMs
                    val prog = (held.toFloat() / 750f).coerceIn(0f, 1f)
                    out(ControlCommand.DwellProgress(prog))
                    if (held >= 750L && !leftLongNotified) {
                        leftLongNotified = true
                        out(ControlCommand.CursorTint("long"))
                    }
                }
                lastMappedPoint?.let { out(ControlCommand.MoveTo(it.x, it.y)) }
                return
            } else if (leftDownMs != 0L) {
                val dur = now - leftDownMs
                leftDownMs = 0L
                leftLongNotified = false
                out(ControlCommand.DwellProgress(0f))
                out(ControlCommand.CursorTint("normal"))
                when {
                    dur in 150L..740L -> {
                        out(ControlCommand.Click)
                        return
                    }
                    dur in 750L..2200L -> {
                        out(ControlCommand.LongClick)
                        return
                    }
                }
            }
        }

        val point = calibration?.map(sample) ?: CursorPoint(
            x = ((0.5f - sample.irisX * 0.5f) * dm.widthPixels),
            y = ((sample.irisY + 1f) * 0.5f) * dm.heightPixels,
        )
        val clamped = CursorPoint(
            x = point.x.coerceIn(0f, dm.widthPixels.toFloat()),
            y = point.y.coerceIn(0f, dm.heightPixels.toFloat()),
        )
        lastMappedPoint = clamped
        out(ControlCommand.CursorTint("normal"))
        out(ControlCommand.MoveTo(clamped.x, clamped.y))

        if (config.edgeScrollEnabled) {
            val topBand = dm.heightPixels * 0.07f
            val botBand = dm.heightPixels * 0.93f
            val desired = when {
                clamped.y <= topBand -> ScrollDirection.UP
                clamped.y >= botBand -> ScrollDirection.DOWN
                else -> null
            }
            if (desired == null) {
                currentEdgeDir = null
                edgeScrollEnterMs = 0L
            } else if (desired != currentEdgeDir) {
                currentEdgeDir = desired
                edgeScrollEnterMs = now
            } else if (now - edgeScrollEnterMs >= 950L && now - lastEdgeScrollFireMs >= 950L) {
                lastEdgeScrollFireMs = now
                out(ControlCommand.Scroll(desired))
            }
        }

        if (config.dwellClickEnabled) {
            val radiusPx = 42f * dm.density
            val anchor = dwellAnchor
            if (anchor == null || hypot(clamped.x - anchor.x, clamped.y - anchor.y) > radiusPx) {
                dwellAnchor = clamped
                dwellStartMs = now
                dwellFired = false
                out(ControlCommand.DwellProgress(0f))
                return
            }
            if (!dwellFired) {
                val p = ((now - dwellStartMs).toFloat() / config.dwellClickMs.coerceAtLeast(600L)).coerceIn(0f, 1f)
                out(ControlCommand.DwellProgress(p))
                if (p >= 1f) {
                    dwellFired = true
                    out(ControlCommand.Click)
                    out(ControlCommand.DwellProgress(0f))
                }
            }
        }
    }

    private fun togglePause() {
        isPaused = !isPaused
        pauseBtn?.text = if (isPaused) "▶" else "⏸"
        sink?.invoke(ControlCommand.CursorTint(if (isPaused) "paused" else "normal"))
        sink?.invoke(ControlCommand.DwellProgress(0f))
        updateHudStatus(if (isPaused) GazeTrackerState.PAUSED else tracker.status.value.state)
    }

    private fun updateHudStatus(state: GazeTrackerState) {
        val hex = when {
            isPaused -> "#A855F7"
            state == GazeTrackerState.TRACKING -> "#34D399"
            state == GazeTrackerState.NO_FACE || state == GazeTrackerState.STARTING -> "#FBBF24"
            state == GazeTrackerState.ERROR -> "#EF4444"
            else -> "#64748B"
        }
        statusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(hex))
        }
    }

    private fun attachMiniHud() {
        if (hudView != null) return
        val d = context.resources.displayMetrics.density
        val pad = (6 * d).toInt()

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60B1222"))
                cornerRadius = 22 * d
                setStroke((1.5f * d).toInt(), Color.parseColor("#38BDF8"))
            }
        }

        val dot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((12 * d).toInt(), (12 * d).toInt()).apply {
                marginStart = (4 * d).toInt()
                marginEnd = (6 * d).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FBBF24"))
            }
        }
        statusDot = dot

        val pause = pillButton("⏸", "#334155") { togglePause() }
        pauseBtn = pause
        val click = pillButton("Клик", "#0EA5E9") { sink?.invoke(ControlCommand.Click) }
        val up = pillButton("▲", "#1E293B") { sink?.invoke(ControlCommand.Scroll(ScrollDirection.UP)) }
        val down = pillButton("▼", "#1E293B") { sink?.invoke(ControlCommand.Scroll(ScrollDirection.DOWN)) }
        val close = pillButton("✕", "#7F1D1D") { sink?.invoke(ControlCommand.HideControls) }

        row.addView(dot)
        row.addView(pause)
        row.addView(click)
        row.addView(up)
        row.addView(down)
        row.addView(close)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (56 * d).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        row.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = lp.x; initY = lp.y
                    touchX = ev.rawX; touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - touchX
                    val dy = ev.rawY - touchY
                    if (abs(dx) + abs(dy) > 4f) {
                        lp.x = initX + dx.toInt()
                        lp.y = initY + dy.toInt()
                        runCatching { windowManager.updateViewLayout(row, lp) }
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(row, lp)
            hudView = row
            hudLp = lp
        }
    }

    private fun detachMiniHud() {
        hudView?.let { v -> runCatching { windowManager.removeView(v) } }
        hudView = null
        hudLp = null
        statusDot = null
        pauseBtn = null
    }

    private fun pillButton(label: String, hexColor: String, onClick: () -> Unit): TextView {
        val d = context.resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding((9 * d).toInt(), (5 * d).toInt(), (9 * d).toInt(), (5 * d).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = 12 * d
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = (4 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    companion object {
        private const val OWNER_ID = "gaze_control_source"
    }
}
