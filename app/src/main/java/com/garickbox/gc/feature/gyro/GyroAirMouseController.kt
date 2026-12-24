package com.garickbox.gc.feature.gyro

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.GyroConfig
import com.garickbox.gc.core.model.ScrollDirection
import com.garickbox.gc.core.model.TapFeedbackType
import com.garickbox.gc.core.overlay.OverlayRenderer
import com.garickbox.gc.core.overlay.TargetSnapper
import kotlin.math.PI
import kotlin.math.abs

/**
 * Pure Gyroscope Air-Mouse + Body-Tap controller (Scenario 3, zero camera!).
 *
 *  - Gyroscope 50-100 Hz (fallback GAME_ROTATION_VECTOR) moves the cursor smoothly
 *  - Body taps (1 / 2 / 3) trigger Click / Double-Click / Long-Click rolled back 120 ms
 *  - Floating overlay defaults to a tiny draggable edge dot (or optional compact bar)
 */
class GyroAirMouseController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val overlayRenderer: OverlayRenderer,
    private val targetSnapper: TargetSnapper,
    private val onCommand: (ControlCommand) -> Unit,
) : SensorEventListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val rotSensor: Sensor? = if (gyroSensor == null) {
        sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    } else {
        null
    }

    private val math = GyroMouseMath()
    private val tapDetector = TapDetector(
        context = context,
        gyroSpeedProvider = { math.lastAngularSpeedRadPerSec },
        onFirstTapArmed = {
            preTapPoint = overlayRenderer.pointBeforeMs(config.tapRollbackMs)
        },
        onTapSequence = { type ->
            if (!isPaused && config.tapEnabled) {
                val anchor = preTapPoint ?: overlayRenderer.currentPoint
                val runTap: () -> Unit = {
                    flashTint(if (type == TapFeedbackType.TRIPLE) "long" else "tap")
                    when (type) {
                        TapFeedbackType.SINGLE -> onCommand(ControlCommand.ClickAt(anchor))
                        TapFeedbackType.DOUBLE -> onCommand(ControlCommand.DoubleClickAt(anchor))
                        TapFeedbackType.TRIPLE -> onCommand(ControlCommand.LongClickAt(anchor))
                    }
                }
                mainHandler.post(runTap)
            }
        },
    )

    private var config = GyroConfig()
    private var isRunning = false
    private var isPaused = false
    private var preTapPoint: CursorPoint? = null

    private val rotMatrix = FloatArray(9)
    private val angles = FloatArray(3)
    private var hasPrevRot = false
    private var prevAz = 0f
    private var prevPitch = 0f
    private var prevRotTs = 0L

    private var hudView: View? = null
    private var hudLp: WindowManager.LayoutParams? = null
    private var statusDot: View? = null
    private var pauseBtn: TextView? = null
    private var renderedMinimalMode: Boolean? = null
    private var temporarilyHidden = false

    fun hasMotionSensor(): Boolean = gyroSensor != null || rotSensor != null
    fun hasTapSensor(): Boolean = tapDetector.hasSensor()
    fun paused(): Boolean = isPaused

    fun start(cfg: GyroConfig) {
        config = cfg
        tapDetector.thresholdG = cfg.tapThresholdG
        if (isRunning) {
            updateConfig(cfg)
            return
        }
        isRunning = true
        isPaused = false
        hasPrevRot = false
        preTapPoint = null
        math.resetAll()

        val activeSensor = gyroSensor ?: rotSensor
        if (sensorManager != null && activeSensor != null) {
            runCatching {
                sensorManager.registerListener(this, activeSensor, SensorManager.SENSOR_DELAY_GAME)
            }
        }
        if (cfg.tapEnabled) tapDetector.start()

        val attach: () -> Unit = { attachHud() }
        mainHandler.post(attach)
    }

    fun updateConfig(cfg: GyroConfig) {
        val uiChanged = renderedMinimalMode != null && renderedMinimalMode != cfg.minimalDotMode
        config = cfg
        tapDetector.thresholdG = cfg.tapThresholdG
        if (isRunning) {
            if (cfg.tapEnabled && !isPaused) tapDetector.start() else tapDetector.stop()
        }
        if (!cfg.targetSnapEnabled) {
            overlayRenderer.setSnapTarget(null)
        }
        if (uiChanged && isRunning) {
            val reattach: () -> Unit = {
                detachHud()
                attachHud()
            }
            mainHandler.post(reattach)
        }
    }

    fun setPaused(paused: Boolean) {
        isPaused = paused
        math.reset()
        preTapPoint = null
        if (paused) {
            tapDetector.stop()
            overlayRenderer.setSnapTarget(null)
            overlayRenderer.setTintMode("paused")
        } else {
            if (isRunning && config.tapEnabled) tapDetector.start()
            overlayRenderer.setTintMode("normal")
        }
        val upd: () -> Unit = {
            pauseBtn?.text = if (isPaused) "▶" else "⏸"
            updateDotColor(if (isPaused) "#A855F7" else "#10B981")
        }
        mainHandler.post(upd)
    }

    fun resetMotion() {
        math.reset()
        preTapPoint = null
    }

    fun stop() {
        isRunning = false
        isPaused = false
        runCatching { sensorManager?.unregisterListener(this) }
        tapDetector.stop()
        overlayRenderer.setSnapTarget(null)
        val detach: () -> Unit = { detachHud() }
        mainHandler.post(detach)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        if (!isRunning || isPaused) return

        val (rateYaw, ratePitch) = if (ev.sensor.type == Sensor.TYPE_GYROSCOPE) {
            mapForDisplayRotation(ev.values[1], ev.values[0])
        } else {
            runCatching {
                SensorManager.getRotationMatrixFromVector(rotMatrix, ev.values)
                SensorManager.getOrientation(rotMatrix, angles)
            }.onFailure { return }
            val az = angles[0]
            val pt = angles[1]
            if (!hasPrevRot) {
                prevAz = az; prevPitch = pt; prevRotTs = ev.timestamp; hasPrevRot = true
                return
            }
            val dt = ((ev.timestamp - prevRotTs) / 1_000_000_000.0).toFloat().coerceIn(0.005f, 0.1f)
            val dAz = wrapAngle(az - prevAz) / dt
            val dPt = wrapAngle(pt - prevPitch) / dt
            prevAz = az; prevPitch = pt; prevRotTs = ev.timestamp
            mapForDisplayRotation(dAz, dPt)
        }

        val dm = context.resources.displayMetrics
        val (dx, dy) = math.update(
            rateYawRadPerSec = rateYaw,
            ratePitchRadPerSec = ratePitch,
            timestampNs = ev.timestamp,
            sensitivity = config.gyroSensitivity,
            deadzoneDegPerSec = config.gyroDeadzoneDegPerSec,
            invertX = config.gyroInvertX,
            invertY = config.gyroInvertY,
            screenWidthPx = dm.widthPixels.toFloat(),
        )
        if (dx == 0f && dy == 0f) return

        val runMove: () -> Unit = {
            overlayRenderer.moveDelta(dx, dy)
            val pt = overlayRenderer.currentPoint
            val snap = if (config.targetSnapEnabled) {
                targetSnapper.findBestSnap(pt.x, pt.y, 12f * dm.density)
            } else {
                null
            }
            overlayRenderer.setSnapTarget(snap)
        }
        mainHandler.post(runMove)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun flashTint(tint: String) {
        overlayRenderer.setTintMode(tint)
        updateDotColor(if (tint == "long") "#F43F5E" else "#FBBF24")
        val restore: () -> Unit = {
            overlayRenderer.setTintMode(if (isPaused) "paused" else "normal")
            updateDotColor(if (isPaused) "#A855F7" else "#10B981")
        }
        mainHandler.postDelayed(restore, 220L)
    }

    fun temporarilyHideIfCovering(pt: CursorPoint): Boolean {
        val v = hudView ?: return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val r = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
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

    private fun mapForDisplayRotation(ry: Float, rx: Float): Pair<Float, Float> {
        val rot = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display?.rotation ?: Surface.ROTATION_0
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.rotation
            }
        }.getOrDefault(Surface.ROTATION_0)
        return when (rot) {
            Surface.ROTATION_90 -> -rx to ry
            Surface.ROTATION_180 -> -ry to -rx
            Surface.ROTATION_270 -> rx to -ry
            else -> ry to rx
        }
    }

    private fun wrapAngle(raw: Float): Float {
        var a = raw
        val twoPi = (2.0 * PI).toFloat()
        while (a > PI.toFloat()) a -= twoPi
        while (a < -PI.toFloat()) a += twoPi
        return a
    }

    private fun updateDotColor(hex: String) {
        statusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(hex))
            setStroke(3, Color.parseColor("#CCFFFFFF"))
        }
    }

    private fun attachHud() {
        if (hudView != null) return
        val d = context.resources.displayMetrics.density
        renderedMinimalMode = config.minimalDotMode

        if (config.minimalDotMode) {
            val sizePx = (24 * d).toInt()
            val dot = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(if (isPaused) "#A855F7" else "#10B981"))
                    setStroke((2 * d).toInt(), Color.parseColor("#CCFFFFFF"))
                }
            }
            statusDot = dot
            pauseBtn = null

            val lp = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                x = (6 * d).toInt()
                y = 0
            }

            var initY = 0
            var touchY = 0f
            var downAt = 0L
            var moved = false
            dot.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initY = lp.y
                        touchY = ev.rawY
                        downAt = System.currentTimeMillis()
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = ev.rawY - touchY
                        if (abs(dy) > 8f) {
                            moved = true
                            lp.y = initY + dy.toInt()
                            runCatching { windowManager.updateViewLayout(dot, lp) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            val held = System.currentTimeMillis() - downAt
                            if (held >= 650L) {
                                onCommand(ControlCommand.HideControls)
                            } else {
                                onCommand(ControlCommand.TogglePause)
                            }
                        }
                        true
                    }
                    else -> false
                }
            }
            runCatching {
                windowManager.addView(dot, lp)
                hudView = dot
                hudLp = lp
            }
            return
        }

        // Optional compact button bar
        val pad = (6 * d).toInt()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB06171A"))
                cornerRadius = 22 * d
                setStroke((1.5f * d).toInt(), Color.parseColor("#10B981"))
            }
        }
        val dot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((12 * d).toInt(), (12 * d).toInt()).apply {
                marginStart = (4 * d).toInt()
                marginEnd = (6 * d).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (isPaused) "#A855F7" else "#10B981"))
            }
        }
        statusDot = dot
        val pause = pillButton(if (isPaused) "▶" else "⏸", "#334155") { onCommand(ControlCommand.TogglePause) }
        pauseBtn = pause
        val center = pillButton("⌖", "#0F766E") { onCommand(ControlCommand.CenterCursor) }
        val click = pillButton("Клик", "#10B981") { onCommand(ControlCommand.Click) }
        val back = pillButton("↩", "#1E293B") { onCommand(ControlCommand.Back) }
        val up = pillButton("▲", "#1E293B") { onCommand(ControlCommand.Scroll(ScrollDirection.UP)) }
        val down = pillButton("▼", "#1E293B") { onCommand(ControlCommand.Scroll(ScrollDirection.DOWN)) }
        val close = pillButton("✕", "#7F1D1D") { onCommand(ControlCommand.HideControls) }
        row.addView(dot)
        row.addView(pause)
        row.addView(center)
        row.addView(click)
        row.addView(back)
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
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (72 * d).toInt()
        }
        var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f
        row.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = lp.x; initY = lp.y
                    touchX = ev.rawX; touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - touchX; val dy = ev.rawY - touchY
                    if (abs(dx) + abs(dy) > 4f) {
                        lp.x = initX + dx.toInt()
                        lp.y = initY - dy.toInt()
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

    private fun detachHud() {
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
            setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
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
}
