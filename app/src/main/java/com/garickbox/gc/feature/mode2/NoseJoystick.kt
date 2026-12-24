package com.garickbox.gc.feature.mode2

import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.pow

/**
 * IMU-stabilized Analog Head-Pose ("Нос") velocity cursor controller.
 *
 * v0.5.0 upgrades solving jitter & hard downward movement:
 *  - Median-of-3 pre-filter rejects single-frame camera spikes completely
 *  - Subtracts live phone IMU rotation (hand tremor) when PhoneImuTracker is active
 *  - Separate vertical range (11.5° vs 19° horizontal) + downward boost (1.65x default)
 *  - Gentler response curve (pow 1.22 instead of 1.55) so small tilts feel natural & responsive
 */
class NoseJoystick {

    private var calibrated = false
    private var baseYaw = 0f
    private var basePitch = 0f
    private var smoothDyaw = 0f
    private var smoothDpitch = 0f
    private var lastTimestampNs = 0L

    private val yawHist = FloatArray(3)
    private val pitchHist = FloatArray(3)
    private var histCount = 0
    private var histIdx = 0

    var lastActiveDegX: Float = 0f
        private set
    var lastActiveDegY: Float = 0f
        private set

    fun isZeroed(): Boolean = calibrated

    fun reset() {
        calibrated = false
        baseYaw = 0f
        basePitch = 0f
        smoothDyaw = 0f
        smoothDpitch = 0f
        lastTimestampNs = 0L
        histCount = 0
        histIdx = 0
        lastActiveDegX = 0f
        lastActiveDegY = 0f
    }

    /** Re-zeros the neutral "straight ahead" head angle to the current pose. */
    fun recenter(yawRad: Float, pitchRad: Float) {
        baseYaw = yawRad
        basePitch = pitchRad
        smoothDyaw = 0f
        smoothDpitch = 0f
        histCount = 0
        histIdx = 0
        lastActiveDegX = 0f
        lastActiveDegY = 0f
        calibrated = true
    }

    fun update(
        yawRad: Float,
        pitchRad: Float,
        timestampNs: Long,
        deadzoneDeg: Float,
        speedMultiplierX: Float,
        speedMultiplierY: Float,
        downBoost: Float,
        invertX: Boolean,
        invertY: Boolean,
        screenWidthPx: Float,
        phoneDeltaYawRad: Float = 0f,
        phoneDeltaPitchRad: Float = 0f,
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

        // Subtract phone hand-shake rotation before computing relative head tilt
        val compYaw = yawRad - phoneDeltaYawRad
        val compPitch = pitchRad - phoneDeltaPitchRad

        // Median-of-3 spike rejection
        yawHist[histIdx] = compYaw
        pitchHist[histIdx] = compPitch
        histIdx = (histIdx + 1) % 3
        if (histCount < 3) histCount += 1

        val medYaw = median3(yawHist, histCount)
        val medPitch = median3(pitchHist, histCount)

        val rawDyaw = (medYaw - baseYaw).coerceIn(-MAX_ANGLE_RAD, MAX_ANGLE_RAD)
        val rawDpitch = (medPitch - basePitch).coerceIn(-MAX_ANGLE_RAD, MAX_ANGLE_RAD)

        // Smooth EMA low-pass
        smoothDyaw += (rawDyaw - smoothDyaw) * EMA_ALPHA
        smoothDpitch += (rawDpitch - smoothDpitch) * EMA_ALPHA

        lastActiveDegX = (smoothDyaw * 180.0 / PI).toFloat()
        lastActiveDegY = (smoothDpitch * 180.0 / PI).toFloat()

        // Axis-normalized angle so nodding UP/DOWN takes less angle than turning LEFT/RIGHT
        val nxAngle = smoothDyaw / MAX_ACTIVE_YAW_RAD
        val nyAngle = smoothDpitch / MAX_ACTIVE_PITCH_RAD
        val mag = hypot(nxAngle, nyAngle)
        val deadzoneNorm = (deadzoneDeg.coerceIn(1.0f, 12.0f) * PI / 180.0).toFloat() / MAX_ACTIVE_YAW_RAD
        if (mag <= deadzoneNorm) {
            return 0f to 0f
        }

        val active = ((mag - deadzoneNorm) / (1f - deadzoneNorm).coerceAtLeast(0.25f)).coerceIn(0f, 1.45f)
        val curved = active.toDouble().pow(1.22).toFloat()
        val dirX = (nxAngle / mag) * (if (invertX) -1f else 1f)
        val dirY = (nyAngle / mag) * (if (invertY) -1f else 1f)

        val baseSpeedPxPerSec = screenWidthPx.coerceAtLeast(720f) * 1.15f
        val downFactor = if (dirY > 0f) downBoost.coerceIn(1.0f, 2.8f) else 1.0f

        val dx = (dirX * curved * baseSpeedPxPerSec * speedMultiplierX.coerceIn(0.3f, 3.0f) * dtSec)
            .coerceIn(-MAX_STEP_PX, MAX_STEP_PX)
        val dy = (dirY * curved * baseSpeedPxPerSec * speedMultiplierY.coerceIn(0.4f, 3.2f) * downFactor * dtSec)
            .coerceIn(-MAX_STEP_PX, MAX_STEP_PX)
        return dx to dy
    }

    private fun median3(buf: FloatArray, count: Int): Float = when (count) {
        1 -> buf[0]
        2 -> (buf[0] + buf[1]) * 0.5f
        else -> {
            val a = buf[0]; val b = buf[1]; val c = buf[2]
            maxOf(minOf(a, b), minOf(maxOf(a, b), c))
        }
    }

    companion object {
        private const val EMA_ALPHA = 0.22f
        private const val MAX_ANGLE_RAD = 0.65f
        private const val MAX_ACTIVE_YAW_RAD = 0.30f   // ~17° for full horizontal speed
        private const val MAX_ACTIVE_PITCH_RAD = 0.20f // ~11.5° for full vertical speed
        private const val MAX_STEP_PX = 140f
    }
}
