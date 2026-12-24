package com.garickbox.gc.feature.mode2

import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Analog head-pose ("Нос") velocity cursor controller.
 *
 * Unlike absolute iris-to-pixel mapping (3-6 px travel in RGB video),
 * head yaw/pitch has ~10x larger signal-to-noise ratio. Combined with:
 *  - Auto-captured neutral head angle (re-zero anytime with ⌖ or brow raise)
 *  - Radial deadzone cone (cursor sits 100% still when you hold your head comfortably)
 *  - Nonlinear power curve (tiny tilt = pixel-accurate crawl, bigger tilt = fast glide)
 *  - Low-pass EMA smoothing on head angle deltas
 */
class NoseJoystick {

    private var calibrated = false
    private var baseYaw = 0f
    private var basePitch = 0f
    private var smoothDyaw = 0f
    private var smoothDpitch = 0f
    private var lastTimestampNs = 0L

    fun isZeroed(): Boolean = calibrated

    fun reset() {
        calibrated = false
        baseYaw = 0f
        basePitch = 0f
        smoothDyaw = 0f
        smoothDpitch = 0f
        lastTimestampNs = 0L
    }

    /** Re-zeros the neutral "straight ahead" head angle to the current pose. */
    fun recenter(yawRad: Float, pitchRad: Float) {
        baseYaw = yawRad
        basePitch = pitchRad
        smoothDyaw = 0f
        smoothDpitch = 0f
        calibrated = true
    }

    /**
     * Converts current head pose (radians) into smooth relative cursor pixel delta (dx, dy).
     */
    fun update(
        yawRad: Float,
        pitchRad: Float,
        timestampNs: Long,
        deadzoneDeg: Float,
        speedMultiplier: Float,
        invertX: Boolean,
        invertY: Boolean,
        screenWidthPx: Float,
    ): Pair<Float, Float> {
        if (!calibrated) {
            recenter(yawRad, pitchRad)
            lastTimestampNs = timestampNs
            return 0f to 0f
        }

        val dtSec = if (lastTimestampNs > 0L && timestampNs > lastTimestampNs) {
            ((timestampNs - lastTimestampNs) / 1_000_000_000.0).toFloat().coerceIn(0.008f, 0.12f)
        } else {
            0.04f
        }
        lastTimestampNs = timestampNs

        val rawDyaw = (yawRad - baseYaw).coerceIn(-MAX_ANGLE_RAD, MAX_ANGLE_RAD)
        val rawDpitch = (pitchRad - basePitch).coerceIn(-MAX_ANGLE_RAD, MAX_ANGLE_RAD)

        // Low-pass smooth raw head angle deltas
        smoothDyaw += (rawDyaw - smoothDyaw) * EMA_ALPHA
        smoothDpitch += (rawDpitch - smoothDpitch) * EMA_ALPHA

        val deadzoneRad = (deadzoneDeg.coerceIn(1.0f, 12.0f) * PI / 180.0).toFloat()
        val mag = hypot(smoothDyaw, smoothDpitch)
        if (mag <= deadzoneRad) {
            return 0f to 0f
        }

        val active = ((mag - deadzoneRad) / (MAX_ACTIVE_RAD - deadzoneRad)).coerceIn(0f, 1.35f)
        val curved = active.toDouble().pow(1.55).toFloat()
        val baseMaxPxPerSec = screenWidthPx.coerceAtLeast(720f) * 1.15f
        val speedPxPerSec = baseMaxPxPerSec * speedMultiplier.coerceIn(0.3f, 3.0f) * curved

        val nx = (smoothDyaw / mag) * (if (invertX) -1f else 1f)
        val ny = (smoothDpitch / mag) * (if (invertY) -1f else 1f)

        val dx = (nx * speedPxPerSec * dtSec).coerceIn(-MAX_STEP_PX, MAX_STEP_PX)
        val dy = (ny * speedPxPerSec * dtSec).coerceIn(-MAX_STEP_PX, MAX_STEP_PX)
        return dx to dy
    }

    companion object {
        private const val EMA_ALPHA = 0.28f
        private const val MAX_ANGLE_RAD = 0.65f
        private const val MAX_ACTIVE_RAD = 0.34f // ~19.5 degrees for full cruise speed
        private const val MAX_STEP_PX = 140f
    }
}
