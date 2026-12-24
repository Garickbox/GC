package com.garickbox.gc.feature.gyro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.garickbox.gc.core.model.TapDebugSnapshot
import com.garickbox.gc.core.model.TapFeedbackType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Listens to TYPE_LINEAR_ACCELERATION (fallback TYPE_ACCELEROMETER with gravity high-pass)
 * to recognize 1/2/3 sharp body taps on the phone chassis.
 * Also publishes live impulseTelemetry so the user can tune sensitivity in 5 seconds.
 */
class TapDetector(
    context: Context,
    private val gyroSpeedProvider: () -> Float,
    private val onFirstTapArmed: () -> Unit,
    private val onTapSequence: (TapFeedbackType) -> Unit,
) : SensorEventListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val linearSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val accelSensor: Sensor? = if (linearSensor == null) {
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    } else {
        null
    }

    private val math = TapImpulseMath()
    private val gravity = FloatArray(3)
    private var gravityInit = false
    private var active = false
    private var tapSeq = 0
    private var peakG = 0f
    private var peakTimeMs = 0L

    @Volatile
    var thresholdG: Float = 0.42f

    private val flushRunnable = Runnable {
        val flushed = math.pollFlush(SystemClock.uptimeMillis())
        if (flushed != null) {
            emitTap(flushed)
        }
    }

    fun hasSensor(): Boolean = linearSensor != null || accelSensor != null

    fun start() {
        if (active) return
        val sm = sensorManager ?: return
        val s = linearSensor ?: accelSensor ?: return
        active = true
        gravityInit = false
        math.reset()
        runCatching {
            sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        if (!active) return
        active = false
        mainHandler.removeCallbacks(flushRunnable)
        runCatching { sensorManager?.unregisterListener(this) }
        math.reset()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        val nowMs = SystemClock.uptimeMillis()

        val ax: Float
        val ay: Float
        val az: Float
        if (ev.sensor.type == Sensor.TYPE_LINEAR_ACCELERATION) {
            ax = ev.values[0]
            ay = ev.values[1]
            az = ev.values[2]
        } else {
            if (!gravityInit) {
                gravity[0] = ev.values[0]
                gravity[1] = ev.values[1]
                gravity[2] = ev.values[2]
                gravityInit = true
            }
            val a = 0.80f
            gravity[0] = a * gravity[0] + (1f - a) * ev.values[0]
            gravity[1] = a * gravity[1] + (1f - a) * ev.values[1]
            gravity[2] = a * gravity[2] + (1f - a) * ev.values[2]
            ax = ev.values[0] - gravity[0]
            ay = ev.values[1] - gravity[1]
            az = ev.values[2] - gravity[2]
        }

        val (impulseG, res) = math.onSample(
            ax = ax,
            ay = ay,
            az = az,
            nowMs = nowMs,
            thresholdG = thresholdG,
            gyroRadPerSec = gyroSpeedProvider(),
        )

        if (impulseG > peakG || nowMs - peakTimeMs > 1200L) {
            peakG = impulseG
            peakTimeMs = nowMs
        }
        val current = _telemetry.value
        _telemetry.value = current.copy(
            liveImpulseG = impulseG,
            peakImpulseG = peakG,
        )

        when (res) {
            is TapImpulseMath.Result.FirstTapArmed -> {
                onFirstTapArmed()
                mainHandler.removeCallbacks(flushRunnable)
                mainHandler.postDelayed(flushRunnable, TapImpulseMath.MULTI_TAP_WINDOW_MS + 10L)
            }
            is TapImpulseMath.Result.Immediate -> {
                mainHandler.removeCallbacks(flushRunnable)
                emitTap(res.type)
            }
            TapImpulseMath.Result.None -> {
                val flushed = math.pollFlush(nowMs)
                if (flushed != null) {
                    mainHandler.removeCallbacks(flushRunnable)
                    emitTap(flushed)
                } else if (math.pendingCount in 1..2) {
                    mainHandler.removeCallbacks(flushRunnable)
                    mainHandler.postDelayed(flushRunnable, TapImpulseMath.MULTI_TAP_WINDOW_MS + 10L)
                }
            }
        }
    }

    private fun emitTap(type: TapFeedbackType) {
        tapSeq += 1
        val label = when (type) {
            TapFeedbackType.SINGLE -> "1 стук → Клик"
            TapFeedbackType.DOUBLE -> "2 стука → Двойной клик"
            TapFeedbackType.TRIPLE -> "3 стука → Долгий клик"
        }
        _telemetry.value = _telemetry.value.copy(
            lastTapLabel = label,
            lastTapSeq = tapSeq,
        )
        onTapSequence(type)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private val _telemetry = MutableStateFlow(TapDebugSnapshot())
        val telemetry: StateFlow<TapDebugSnapshot> = _telemetry.asStateFlow()
    }
}
