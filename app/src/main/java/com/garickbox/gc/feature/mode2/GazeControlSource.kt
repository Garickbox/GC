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
import com.garickbox.gc.core.model.SnapRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Mode 2 (Gaze + native MediaPipe Face Blendshapes) controller.
 *
 *  - Left eye close (150..740 ms): Tap (Click)
 *  - Left eye hold  (750..2200 ms): Long Click (rose ring)
 *  - Both eyes blink together: ignored
 *  - Right eye hold (>= 480 ms): Toggle Pause / Lock cursor (violet ring)
 *  - Cheek puff (optional, default ON): System Back
 *  - Mouth left/right (optional, default ON): Scroll Down / Up
 *  - Jaw open (optional, default OFF): Backup Click
 *  - Brow inner up (optional, default OFF): Quick Recenter
 *  - Real target snapping (TargetSnapper) + glowing highlight box
 *  - Silent background auto-calibration (ImplicitCalibrator) persisted in DataStore
 *  - Brief face-loss hold (1.2 s) before switching cursor tint to gray "lost"
 */
class GazeControlSource(
    private val context: Context,
    private val windowManager: WindowManager,
    private val preferences: GcPreferences,
    private val targetSnapper: TargetSnapper,
) : ControlSource {

    override val id: String = "mode2_gaze"
    override val title: String = "Режим 2 · Взгляд (Камера)"
    override val description: String =
        "MediaPipe трекинг глаз: стабилизация, прилипание к кнопкам, автокалибровка и жесты лица."
    override val requiresCamera: Boolean = true

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tracker = MediaPipeGazeTracker.shared(context)
    private val implicitCalibrator = ImplicitCalibrator()
    private val noseJoystick = NoseJoystick()
    private val phoneImu = PhoneImuTracker(context)

    private var job: Job? = null
    private var statusJob: Job? = null
    private var activeScope: CoroutineScope? = null
    private var config = ModeConfig()
    private var calibration: GazeCalibrationModel? = null
    private var sink: ((ControlCommand) -> Unit)? = null

    private var isPaused = false
    private var lastSample: GazeSample? = null
    private var lastAcceptedSample: GazeSample? = null
    private var lastMappedPoint: CursorPoint? = null
    private var lastRawMappedPoint: CursorPoint? = null
    private var lastSnappedRect: SnapRect? = null
    private var lastFaceSeenMs = 0L

    private var recenterOffsetX = 0f
    private var recenterOffsetY = 0f

    private var leftDownMs = 0L
    private var leftLongNotified = false

    private var rightDownMs = 0L
    private var rightActionFired = false

    private var lastCheekFireMs = 0L
    private var lastMouthScrollMs = 0L
    private var lastJawFireMs = 0L
    private var lastBrowFireMs = 0L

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
    private var driverBtn: TextView? = null
    private var temporarilyHidden = false

    override fun start(scope: CoroutineScope, config: ModeConfig, sink: (ControlCommand) -> Unit) {
        this.config = config
        this.sink = sink
        this.activeScope = scope
        isPaused = false
        recenterOffsetX = 0f
        recenterOffsetY = 0f
        noseJoystick.reset()
        if (config.noseImuStabilizeEnabled) phoneImu.start() else phoneImu.stop()
        tracker.setFaceCropEnabled(config.faceCropZoomEnabled)
        lastFaceSeenMs = System.currentTimeMillis()
        resetGestures()

        job?.cancel()
        statusJob?.cancel()

        job = scope.launch {
            calibration = preferences.calibrationFlow.firstOrNull()
            val (bx, by) = preferences.autoBiasFlow.firstOrNull() ?: (0f to 0f)
            implicitCalibrator.setBias(bx, by)
        }
        statusJob = scope.launch {
            tracker.status.collect { snap ->
                val runUi: () -> Unit = {
                    updateHudStatus(snap.state)
                    if (snap.state == GazeTrackerState.NO_FACE) {
                        val elapsed = System.currentTimeMillis() - lastFaceSeenMs
                        if (elapsed >= FACE_LOSS_HOLD_MS && !isPaused) {
                            sink(ControlCommand.CursorTint("lost"))
                            sink(ControlCommand.SnapTarget(null))
                            lastSnappedRect = null
                        }
                    }
                }
                mainHandler.post(runUi)
            }
        }

        val attach: () -> Unit = { attachMiniHud() }
        mainHandler.post(attach)
        tracker.acquire(OWNER_ID) { sample ->
            val runSample: () -> Unit = { processSample(sample) }
            mainHandler.post(runSample)
        }
    }

    override fun updateConfig(config: ModeConfig) {
        val driverChanged = config.cursorDriver != this.config.cursorDriver
        this.config = config
        tracker.setFaceCropEnabled(config.faceCropZoomEnabled)
        if (driverChanged) {
            noseJoystick.reset()
            if (config.cursorDriver == "nose" && config.noseImuStabilizeEnabled) phoneImu.start() else phoneImu.stop()
            driverBtn?.text = if (config.cursorDriver == "nose") "👃" else "👁"
        } else if (config.cursorDriver == "nose") {
            if (config.noseImuStabilizeEnabled) phoneImu.start() else phoneImu.stop()
        }
        if (!config.targetSnapEnabled && lastSnappedRect != null) {
            lastSnappedRect = null
            sink?.invoke(ControlCommand.SnapTarget(null))
        }
    }

    fun reloadCalibration() {
        activeScope?.launch {
            calibration = preferences.calibrationFlow.firstOrNull()
            val (bx, by) = preferences.autoBiasFlow.firstOrNull() ?: (0f to 0f)
            implicitCalibrator.setBias(bx, by)
            recenterOffsetX = 0f
            recenterOffsetY = 0f
        }
    }

    fun resetAutoBias() {
        implicitCalibrator.reset()
        recenterOffsetX = 0f
        recenterOffsetY = 0f
    }

    /** Called by GcAccessibilityService when a click lands while snapped to a real UI target. */
    fun onTargetClicked(target: SnapRect?) {
        if (!config.autoCalibrateEnabled || target == null) return
        val raw = lastRawMappedPoint ?: return
        val updated = implicitCalibrator.recordSnappedClick(raw, target) ?: return
        activeScope?.launch {
            preferences.saveAutoBias(updated.first, updated.second)
        }
    }

    fun currentSnappedRect(): SnapRect? = lastSnappedRect

    override fun stop() {
        tracker.release(OWNER_ID)
        phoneImu.stop()
        job?.cancel()
        statusJob?.cancel()
        job = null
        statusJob = null
        lastSnappedRect = null
        sink?.invoke(ControlCommand.SnapTarget(null))
        sink?.invoke(ControlCommand.DwellProgress(0f))
        sink?.invoke(ControlCommand.CursorTint("normal"))
        val detach: () -> Unit = { detachMiniHud() }
        mainHandler.post(detach)
        sink = null
        resetGestures()
    }

    fun temporarilyHideIfCovering(pt: CursorPoint): Boolean {
        val v = hudView ?: return false
        val lp = hudLp ?: return false
        val r = Rect(lp.x, lp.y, lp.x + v.width, lp.y + v.height)
        if (r.contains(pt.x.toInt(), pt.y.toInt())) {
            v.visibility = View.INVISIBLE
            temporarilyHidden = true
            return true
        }
        return false
    }

    fun restoreVisibility() {
        if (temporarilyHidden) {
            hudView?.visibility = View.VISIBLE
            temporarilyHidden = false
        }
    }

    private fun resetGestures() {
        leftDownMs = 0L
        leftLongNotified = false
        rightDownMs = 0L
        rightActionFired = false
        dwellAnchor = null
        dwellStartMs = 0L
        dwellFired = false
        currentEdgeDir = null
        edgeScrollEnterMs = 0L
        lastAcceptedSample = null
    }

    private fun recenterToScreenMiddle() {
        val s = lastSample ?: return
        if (config.cursorDriver == "nose") {
            phoneImu.rezero()
            noseJoystick.recenter(s.headYaw, s.headPitch)
            val dm = context.resources.displayMetrics
            val cx = dm.widthPixels * 0.5f
            val cy = dm.heightPixels * 0.5f
            lastMappedPoint = CursorPoint(cx, cy)
            sink?.invoke(ControlCommand.MoveTo(cx, cy))
            return
        }
        val model = calibration ?: return
        val dm = context.resources.displayMetrics
        val base = model.map(s)
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.5f
        recenterOffsetX = (cx - (base.x + implicitCalibrator.biasX)).coerceIn(-360f, 360f)
        recenterOffsetY = (cy - (base.y + implicitCalibrator.biasY)).coerceIn(-460f, 460f)
        lastSnappedRect = null
        sink?.invoke(ControlCommand.SnapTarget(null))
        sink?.invoke(ControlCommand.MoveTo(cx, cy))
    }

    private fun processSample(sample: GazeSample) {
        val out = sink ?: return
        val now = System.currentTimeMillis()
        lastFaceSeenMs = now
        lastSample = sample

        val thresh = config.blinkThreshold.coerceIn(0.35f, 0.78f)
        val rawLeft = sample.leftBlinkScore >= thresh
        val rawRight = sample.rightBlinkScore >= thresh
        val clickClosed = if (config.swapEyes) rawRight else rawLeft
        val pauseClosed = if (config.swapEyes) rawLeft else rawRight
        val bothClosed = rawLeft && rawRight

        // 1. Pause gesture (hold pause eye >= 480 ms)
        if (config.rightEyePauseEnabled && pauseClosed && !bothClosed) {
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

        if (isPaused) {
            out(ControlCommand.CursorTint("paused"))
            return
        }

        // 2. Click / Long-Click gesture (click eye alone)
        if (config.leftEyeClickEnabled && !bothClosed) {
            if (clickClosed) {
                if (leftDownMs == 0L) {
                    leftDownMs = now
                    leftLongNotified = false
                    out(ControlCommand.CursorTint("wink"))
                } else {
                    val held = now - leftDownMs
                    if (held >= 750L && !leftLongNotified) {
                        leftLongNotified = true
                        out(ControlCommand.CursorTint("long"))
                    }
                }
                // Freeze cursor cleanly during wink so it doesn't drift off button
                return
            } else if (leftDownMs > 0L) {
                val held = now - leftDownMs
                leftDownMs = 0L
                leftLongNotified = false
                out(ControlCommand.CursorTint("normal"))
                when {
                    held in 150L..740L -> out(ControlCommand.Click)
                    held in 750L..2200L -> out(ControlCommand.LongClick)
                }
                return
            }
        } else if (bothClosed) {
            // Natural blink — reset timers and freeze cursor briefly
            leftDownMs = 0L
            leftLongNotified = false
            rightDownMs = 0L
            rightActionFired = false
            return
        }

        // 3. Native MediaPipe Face Blendshapes gestures
        if (config.cheekPuffBackEnabled &&
            sample.cheekPuffScore >= 0.42f &&
            now - lastCheekFireMs >= 1150L
        ) {
            lastCheekFireMs = now
            out(ControlCommand.Back)
            return
        }

        if (config.mouthShiftScrollEnabled && now - lastMouthScrollMs >= 900L) {
            when {
                sample.mouthLeftScore >= 0.42f -> {
                    lastMouthScrollMs = now
                    out(ControlCommand.Scroll(ScrollDirection.DOWN))
                    return
                }
                sample.mouthRightScore >= 0.42f -> {
                    lastMouthScrollMs = now
                    out(ControlCommand.Scroll(ScrollDirection.UP))
                    return
                }
            }
        }

        if (config.jawOpenClickEnabled &&
            sample.jawOpenScore >= 0.52f &&
            now - lastJawFireMs >= 950L
        ) {
            lastJawFireMs = now
            out(ControlCommand.Click)
            return
        }

        if (config.browUpRecenterEnabled &&
            sample.browInnerUpScore >= 0.58f &&
            now - lastBrowFireMs >= 1500L
        ) {
            lastBrowFireMs = now
            recenterToScreenMiddle()
            return
        }

        // 3b. Analog "Нос" (Head-Pose Joystick) driver — zero calibration needed, smooth velocity!
        val dm = context.resources.displayMetrics
        if (config.cursorDriver == "nose") {
            val (dx, dy) = noseJoystick.update(
                yawRad = sample.headYaw,
                pitchRad = sample.headPitch,
                timestampNs = sample.timestampNs,
                deadzoneDeg = config.noseDeadzoneDeg,
                speedMultiplierX = config.noseSpeed,
                speedMultiplierY = config.noseSpeedY,
                downBoost = config.noseDownBoost,
                invertX = config.noseInvertX,
                invertY = config.noseInvertY,
                screenWidthPx = dm.widthPixels.toFloat(),
                phoneDeltaYawRad = if (config.noseImuStabilizeEnabled) phoneImu.deltaYawRad else 0f,
                phoneDeltaPitchRad = if (config.noseImuStabilizeEnabled) phoneImu.deltaPitchRad else 0f,
            )
            out(ControlCommand.CursorTint("normal"))
            if (dx != 0f || dy != 0f) {
                out(ControlCommand.MoveDelta(dx, dy, rawPixels = true))
                val prevPt = lastMappedPoint ?: CursorPoint(dm.widthPixels * 0.5f, dm.heightPixels * 0.5f)
                val nextPt = CursorPoint(
                    (prevPt.x + dx).coerceIn(0f, dm.widthPixels.toFloat()),
                    (prevPt.y + dy).coerceIn(0f, dm.heightPixels.toFloat()),
                )
                lastMappedPoint = nextPt
                // Highlight real button under cursor WITHOUT fighting joystick velocity
                val snap = if (config.targetSnapEnabled) {
                    targetSnapper.findBestSnap(nextPt.x, nextPt.y, 14f * dm.density)
                } else {
                    null
                }
                if (snap != lastSnappedRect) {
                    lastSnappedRect = snap
                    out(ControlCommand.SnapTarget(snap))
                }
            }
            return
        }

        // 4. Outlier gate on raw iris motion (prevents single bad webcam frame jump)
        val prev = lastAcceptedSample
        if (prev != null) {
            val delta = hypot(sample.irisX - prev.irisX, sample.irisY - prev.irisY)
            if (delta > OUTLIER_IRIS_DELTA) {
                return
            }
        }
        lastAcceptedSample = sample

        // 5. Map eye + head pose to screen coordinates + bias + recenter
        val model = calibration
        val basePoint = if (model != null) {
            model.map(sample)
        } else {
            val cx = dm.widthPixels * 0.5f
            val cy = dm.heightPixels * 0.5f
            CursorPoint(
                x = cx + (sample.irisX * 0.65f + sample.headYaw * 0.85f) * dm.widthPixels * 0.7f,
                y = cy + (sample.irisY * 0.90f + sample.headPitch * 0.85f) * dm.heightPixels * 0.55f,
            )
        }

        val rawMapped = CursorPoint(
            x = (basePoint.x + implicitCalibrator.biasX + recenterOffsetX)
                .coerceIn(0f, dm.widthPixels.toFloat()),
            y = (basePoint.y + implicitCalibrator.biasY + recenterOffsetY)
                .coerceIn(0f, dm.heightPixels.toFloat()),
        )
        lastRawMappedPoint = rawMapped

        // 6. Real UI Target Snapping
        val snapTarget = if (config.targetSnapEnabled) {
            targetSnapper.findBestSnap(rawMapped.x, rawMapped.y, config.snapRadiusDp * dm.density)
        } else {
            null
        }
        if (snapTarget != lastSnappedRect) {
            lastSnappedRect = snapTarget
            out(ControlCommand.SnapTarget(snapTarget))
        }

        val finalPoint = if (snapTarget != null) {
            CursorPoint(snapTarget.centerX, snapTarget.centerY)
        } else {
            rawMapped
        }
        lastMappedPoint = finalPoint

        out(ControlCommand.CursorTint("normal"))
        out(ControlCommand.MoveTo(finalPoint.x, finalPoint.y))

        // 7. Optional edge auto-scroll
        if (config.edgeScrollEnabled) {
            val topBand = dm.heightPixels * 0.07f
            val botBand = dm.heightPixels * 0.93f
            val desired = when {
                finalPoint.y <= topBand -> ScrollDirection.UP
                finalPoint.y >= botBand -> ScrollDirection.DOWN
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

        // 8. Optional dwell click
        if (config.dwellClickEnabled) {
            val radiusPx = 42f * dm.density
            val anchor = dwellAnchor
            if (anchor == null || hypot(finalPoint.x - anchor.x, finalPoint.y - anchor.y) > radiusPx) {
                dwellAnchor = finalPoint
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
        if (isPaused) {
            lastSnappedRect = null
            sink?.invoke(ControlCommand.SnapTarget(null))
        }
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
        val driver = pillButton(if (config.cursorDriver == "nose") "👃" else "👁", "#0F766E") {
            val next = if (config.cursorDriver == "nose") "gaze" else "nose"
            activeScope?.launch {
                preferences.updateConfig { it.copy(cursorDriver = next) }
            }
        }
        driverBtn = driver
        val recenter = pillButton("⌖", "#1D4ED8") { recenterToScreenMiddle() }
        val click = pillButton("Клик", "#0EA5E9") { sink?.invoke(ControlCommand.Click) }
        val up = pillButton("▲", "#1E293B") { sink?.invoke(ControlCommand.Scroll(ScrollDirection.UP)) }
        val down = pillButton("▼", "#1E293B") { sink?.invoke(ControlCommand.Scroll(ScrollDirection.DOWN)) }
        val close = pillButton("✕", "#7F1D1D") { sink?.invoke(ControlCommand.HideControls) }

        row.addView(dot)
        row.addView(pause)
        row.addView(driver)
        row.addView(recenter)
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
        driverBtn = null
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
        private const val FACE_LOSS_HOLD_MS = 1200L
        private const val OUTLIER_IRIS_DELTA = 0.38f
    }
}
