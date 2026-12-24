package com.garickbox.gc.feature.mode4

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
import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.core.model.ModeConfig
import com.garickbox.gc.core.model.ScrollDirection
import com.garickbox.gc.core.model.SnapRect
import com.garickbox.gc.feature.mode2.MediaPipeGazeTracker
import com.garickbox.gc.feature.mode2.TargetSnapper
import kotlinx.coroutines.CoroutineScope
import kotlin.math.PI
import kotlin.math.abs

/**
 * Mode 4: Hardware Gyroscope Air-Mouse ("Гироскоп / Воздушная мышь").
 *
 *  - Runs natively at 50-100 Hz on Android's MEMS Gyroscope (ZERO latency, ZERO camera required!)
 *  - Automatic fallback to TYPE_GAME_ROTATION_VECTOR angular deltas if device lacks a raw gyroscope
 *  - Handles display rotation cleanly so left/right & up/down always match the screen
 *  - Optional camera wink-click hybrid when gyroWinkClickEnabled is toggled ON
 *  - Highlights real on-screen buttons via TargetSnapper without fighting mouse motion
 */
class GyroControlSource(
    private val context: Context,
    private val windowManager: WindowManager,
    private val targetSnapper: TargetSnapper,
) : ControlSource, SensorEventListener {

    override val id: String = "mode4_gyro"
    override val title: String = "Режим 4 · Гироскоп (Воздушная мышь)"
    override val description: String =
        "Плавный аналоговый курсор как настоящая мышь от датчика гироскопа (100 Гц, без камеры и дрожи)."
    override val requiresCamera: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val rotSensor: Sensor? =
        if (gyroSensor == null) {
            sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
                ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        } else {
            null
        }
    private val math = GyroMouseMath()
    private val gazeTracker = MediaPipeGazeTracker.shared(context)

    private var config = ModeConfig()
    private var sink: ((ControlCommand) -> Unit)? = null
    private var isPaused = false
    private var lastMappedPoint: CursorPoint? = null
    private var lastSnappedRect: SnapRect? = null
    private var winkAttached = false

    // Fallback rotation-vector delta state
    private val rotMatrix = FloatArray(9)
    private val angles = FloatArray(3)
    private var hasPrevRot = false
    private var prevAz = 0f
    private var prevPitch = 0f
    private var prevRotTs = 0L

    // Optional wink-click gesture state
    private var leftDownMs = 0L
    private var leftLongNotified = false
    private var lastCheekFireMs = 0L

    private var hudView: LinearLayout? = null
    private var hudLp: WindowManager.LayoutParams? = null
    private var statusDot: View? = null
    private var pauseBtn: TextView? = null
    private var temporarilyHidden = false

    fun hasHardwareSensor(): Boolean = gyroSensor != null || rotSensor != null

    override fun start(scope: CoroutineScope, config: ModeConfig, sink: (ControlCommand) -> Unit) {
        this.config = config
        this.sink = sink
        isPaused = false
        hasPrevRot = false
        lastMappedPoint = null
        lastSnappedRect = null
        leftDownMs = 0L
        leftLongNotified = false
        math.resetAll()

        val sm = sensorManager
        val activeSensor = gyroSensor ?: rotSensor
        if (sm != null && activeSensor != null) {
            runCatching {
                sm.registerListener(this, activeSensor, SensorManager.SENSOR_DELAY_GAME)
            }
        }

        syncWinkHybrid()
        val attach: () -> Unit = {
            attachMiniHud(hasSensor = activeSensor != null)
        }
        mainHandler.post(attach)
    }

    override fun updateConfig(config: ModeConfig) {
        this.config = config
        syncWinkHybrid()
        if (!config.targetSnapEnabled && lastSnappedRect != null) {
            lastSnappedRect = null
            sink?.invoke(ControlCommand.SnapTarget(null))
        }
    }

    override fun stop() {
        runCatching { sensorManager?.unregisterListener(this) }
        detachWinkHybrid()
        lastSnappedRect = null
        sink?.invoke(ControlCommand.SnapTarget(null))
        sink?.invoke(ControlCommand.CursorTint("normal"))
        val detach: () -> Unit = { detachMiniHud() }
        mainHandler.post(detach)
        sink = null
    }

    private fun syncWinkHybrid() {
        val want = config.gyroWinkClickEnabled && sink != null
        if (want && !winkAttached) {
            winkAttached = true
            gazeTracker.acquire(OWNER_ID) { sample ->
                val runWink: () -> Unit = { handleOptionalFaceGesture(sample) }
                mainHandler.post(runWink)
            }
        } else if (!want && winkAttached) {
            detachWinkHybrid()
        }
    }

    private fun detachWinkHybrid() {
        if (winkAttached) {
            winkAttached = false
            gazeTracker.release(OWNER_ID)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        val out = sink ?: return
        if (isPaused) return

        val (rateYaw, ratePitch) = if (ev.sensor.type == Sensor.TYPE_GYROSCOPE) {
            val rx = ev.values[0] // tilt up/down in portrait
            val ry = ev.values[1] // turn left/right in portrait
            mapForDisplayRotation(ry, rx)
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

        val prev = lastMappedPoint ?: CursorPoint(dm.widthPixels * 0.5f, dm.heightPixels * 0.5f)
        val next = CursorPoint(
            (prev.x + dx).coerceIn(0f, dm.widthPixels.toFloat()),
            (prev.y + dy).coerceIn(0f, dm.heightPixels.toFloat()),
        )
        lastMappedPoint = next

        val runMove: () -> Unit = {
            out(ControlCommand.MoveDelta(dx, dy, rawPixels = true))
            val snap = if (config.targetSnapEnabled) {
                targetSnapper.findBestSnap(next.x, next.y, 12f * dm.density)
            } else {
                null
            }
            if (snap != lastSnappedRect) {
                lastSnappedRect = snap
                out(ControlCommand.SnapTarget(snap))
            }
        }
        mainHandler.post(runMove)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun handleOptionalFaceGesture(sample: GazeSample) {
        val out = sink ?: return
        if (isPaused) return
        val now = System.currentTimeMillis()
        val thresh = config.blinkThreshold.coerceIn(0.35f, 0.78f)
        val rawLeft = sample.leftBlinkScore >= thresh
        val rawRight = sample.rightBlinkScore >= thresh
        val clickClosed = if (config.swapEyes) rawRight else rawLeft
        val bothClosed = rawLeft && rawRight

        if (config.leftEyeClickEnabled && !bothClosed) {
            if (clickClosed) {
                if (leftDownMs == 0L) {
                    leftDownMs = now
                    leftLongNotified = false
                    out(ControlCommand.CursorTint("wink"))
                } else if (now - leftDownMs >= 750L && !leftLongNotified) {
                    leftLongNotified = true
                    out(ControlCommand.CursorTint("long"))
                }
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
            leftDownMs = 0L
            leftLongNotified = false
        }

        if (config.cheekPuffBackEnabled &&
            sample.cheekPuffScore >= 0.42f &&
            now - lastCheekFireMs >= 1150L
        ) {
            lastCheekFireMs = now
            out(ControlCommand.Back)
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

    private fun togglePause() {
        isPaused = !isPaused
        pauseBtn?.text = if (isPaused) "▶" else "⏸"
        sink?.invoke(ControlCommand.CursorTint(if (isPaused) "paused" else "normal"))
        statusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (isPaused) "#A855F7" else "#10B981"))
        }
    }

    private fun recenterCursor() {
        val dm = context.resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.5f
        lastMappedPoint = CursorPoint(cx, cy)
        lastSnappedRect = null
        math.reset()
        sink?.invoke(ControlCommand.SnapTarget(null))
        sink?.invoke(ControlCommand.MoveTo(cx, cy))
    }

    private fun attachMiniHud(hasSensor: Boolean) {
        if (hudView != null) return
        val d = context.resources.displayMetrics.density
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
                setColor(Color.parseColor(if (hasSensor) "#10B981" else "#EF4444"))
            }
        }
        statusDot = dot

        val pause = pillButton("⏸", "#334155") { togglePause() }
        pauseBtn = pause
        val center = pillButton("⌖", "#0F766E") { recenterCursor() }
        val click = pillButton("Клик", "#10B981") { sink?.invoke(ControlCommand.Click) }
        val dbl = pillButton("2×", "#1E293B") { sink?.invoke(ControlCommand.DoubleClick) }
        val back = pillButton("↩", "#1E293B") { sink?.invoke(ControlCommand.Back) }
        val up = pillButton("▲", "#1E293B") { sink?.invoke(ControlCommand.Scroll(ScrollDirection.UP)) }
        val down = pillButton("▼", "#1E293B") { sink?.invoke(ControlCommand.Scroll(ScrollDirection.DOWN)) }
        val close = pillButton("✕", "#7F1D1D") { sink?.invoke(ControlCommand.HideControls) }

        row.addView(dot)
        row.addView(pause)
        row.addView(center)
        row.addView(click)
        row.addView(dbl)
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

    companion object {
        private const val OWNER_ID = "gyro_wink_hybrid"
    }
}
