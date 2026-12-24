package com.garickbox.gc.feature.mode2

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI

/**
 * Lightweight hardware IMU listener (TYPE_GAME_ROTATION_VECTOR, fallback TYPE_ROTATION_VECTOR).
 * Tracks relative phone tilt/turn so camera-based Nose mode can subtract hand tremor!
 */
class PhoneImuTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rotMatrix = FloatArray(9)
    private val angles = FloatArray(3)

    @Volatile
    private var hasBase = false

    @Volatile
    private var baseAzimuth = 0f

    @Volatile
    private var basePitch = 0f

    @Volatile
    var deltaYawRad: Float = 0f
        private set

    @Volatile
    var deltaPitchRad: Float = 0f
        private set

    fun isAvailable(): Boolean = rotSensor != null

    fun start() {
        val sm = sensorManager ?: return
        val s = rotSensor ?: return
        hasBase = false
        deltaYawRad = 0f
        deltaPitchRad = 0f
        runCatching { sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun rezero() {
        hasBase = false
        deltaYawRad = 0f
        deltaPitchRad = 0f
    }

    fun stop() {
        runCatching { sensorManager?.unregisterListener(this) }
        hasBase = false
        deltaYawRad = 0f
        deltaPitchRad = 0f
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        runCatching {
            SensorManager.getRotationMatrixFromVector(rotMatrix, ev.values)
            SensorManager.getOrientation(rotMatrix, angles)
            val az = angles[0] // yaw around gravity
            val pt = angles[1] // pitch tilt
            if (!hasBase) {
                baseAzimuth = az
                basePitch = pt
                hasBase = true
                deltaYawRad = 0f
                deltaPitchRad = 0f
                return
            }
            deltaYawRad = wrapAngle(az - baseAzimuth)
            deltaPitchRad = wrapAngle(pt - basePitch)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun wrapAngle(raw: Float): Float {
        var a = raw
        val twoPi = (2.0 * PI).toFloat()
        while (a > PI.toFloat()) a -= twoPi
        while (a < -PI.toFloat()) a += twoPi
        return a
    }
}
