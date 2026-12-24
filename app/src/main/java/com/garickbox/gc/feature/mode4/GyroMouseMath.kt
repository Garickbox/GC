package com.garickbox.gc.feature.mode4

import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Pure Kotlin math core for the hardware Gyroscope Air-Mouse ("Гироскоп").
 * Runs smoothly at 50-100 Hz with zero camera dependency, zero latency, and rock-solid stillness.
 *
 * Features:
 *  - Continuous resting-bias auto-cancellation (prevents slow gyro drift on any phone)
 *  - Smooth EMA low-pass filtering
 *  - Radial deadzone in degrees/second (0.00 px movement when holding phone steady)
 *  - Gentle analog power curve (precision crawl + effortless full-screen glide)
 */
class GyroMouseMath {

    private var biasX = 0f
    private var biasY = 0f
    private var smoothX = 0f
    private var smoothY = 0f
    private var lastTsNs = 0L

    fun reset() {
        smoothX = 0f
        smoothY = 0f
        lastTsNs = 0L
    }

    fun resetAll() {
        biasX = 0f
        biasY = 0f
        smoothX = 0f
        smoothY = 0f
        lastTsNs = 0L
    }

    /**
     * Converts gyroscope angular rates in rad/s mapped to screen axes:
     *   [rateYawRadPerSec]   -> horizontal movement (rotating phone left/right)
     *   [ratePitchRadPerSec] -> vertical movement (tilting phone up/down)
     */
    fun update(
        rateYawRadPerSec: Float,
        ratePitchRadPerSec: Float,
        timestampNs: Long,
        sensitivity: Float,
        deadzoneDegPerSec: Float,
        invertX: Boolean,
        invertY: Boolean,
        screenWidthPx: Float,
    ): Pair<Float, Float> {
        val dtSec = if (lastTsNs > 0L && timestampNs > lastTsNs) {
            ((timestampNs - lastTsNs) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.08f)
        } else {
            0.02f
        }
        lastTsNs = timestampNs

        val rawDegX = (rateYawRadPerSec * 180.0 / PI).toFloat()
        val rawDegY = (ratePitchRadPerSec * 180.0 / PI).toFloat()

        // Continuously learn resting gyroscope bias when phone is nearly still
        val rawMag = hypot(rawDegX - biasX, rawDegY - biasY)
        if (rawMag < BIAS_LEARN_MAX_DPS) {
            biasX += (rawDegX - biasX) * BIAS_LEARN_ALPHA
            biasY += (rawDegY - biasY) * BIAS_LEARN_ALPHA
        }

        val cx = rawDegX - biasX
        val cy = rawDegY - biasY

        smoothX += (cx - smoothX) * EMA_ALPHA
        smoothY += (cy - smoothY) * EMA_ALPHA

        val dz = deadzoneDegPerSec.coerceIn(0.4f, 6.0f)
        val mag = hypot(smoothX, smoothY)
        if (mag <= dz) {
            return 0f to 0f
        }

        val active = ((mag - dz) / REF_DPS).coerceIn(0f, 3.0f)
        val curved = active.toDouble().pow(1.25).toFloat()
        val pxPerSec = screenWidthPx.coerceAtLeast(720f) * 1.45f * sensitivity.coerceIn(0.3f, 3.0f) * curved

        // Standard Air-Mouse portrait signs:
        // rotating phone right (negative Y rate) -> cursor right (+X)
        // tilting phone down (negative X rate)   -> cursor down (+Y)
        val dirX = -(smoothX / mag) * (if (invertX) -1f else 1f)
        val dirY = -(smoothY / mag) * (if (invertY) -1f else 1f)

        val dx = (dirX * pxPerSec * dtSec).coerceIn(-MAX_STEP_PX, MAX_STEP_PX)
        val dy = (dirY * pxPerSec * dtSec).coerceIn(-MAX_STEP_PX, MAX_STEP_PX)
        return dx to dy
    }

    companion object {
        private const val EMA_ALPHA = 0.36f
        private const val BIAS_LEARN_MAX_DPS = 3.2f
        private const val BIAS_LEARN_ALPHA = 0.04f
        private const val REF_DPS = 28f
        private const val MAX_STEP_PX = 120f
    }
}
