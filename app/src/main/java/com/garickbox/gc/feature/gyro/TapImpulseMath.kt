package com.garickbox.gc.feature.gyro

import com.garickbox.gc.core.model.TapFeedbackType
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure Kotlin body/back-tap impulse detector and 1/2/3-tap sequence classifier.
 *
 * Designed for real handheld phones:
 *  - High-pass jerk spike detection (favors sharp tap over slow tilt/walk)
 *  - Gyroscope motion gate masks taps during rapid wrist turns (> 85 deg/s)
 *  - Debounce refractory window (145 ms) prevents single tap ringing from double-counting
 *  - Multi-tap wait window (280 ms):
 *      1 tap  -> SINGLE (Click)
 *      2 taps -> DOUBLE (Double Click)
 *      3 taps -> TRIPLE (Long Click, fires immediately on 3rd tap!)
 */
class TapImpulseMath {

    sealed interface Result {
        data object None : Result
        data class FirstTapArmed(val timestampMs: Long) : Result
        data class Immediate(val type: TapFeedbackType) : Result
    }

    private var prevMag = 0f
    private var lastRawTapMs = -10_000L
    private var lastFastGyroMs = -10_000L

    var pendingCount: Int = 0
        private set
    private var lastPendingTapMs = 0L

    fun reset() {
        prevMag = 0f
        lastRawTapMs = -10_000L
        lastFastGyroMs = -10_000L
        pendingCount = 0
        lastPendingTapMs = 0L
    }

    /**
     * Feeds a linear acceleration sample (m/s²). Returns impulse magnitude in G.
     */
    fun computeImpulseG(ax: Float, ay: Float, az: Float): Float {
        // Favor Z (back/screen tap axis) while still catching side/frame taps
        val weighted = sqrt((ax * ax * 0.55f + ay * ay * 0.55f + az * az * 1.25f).toDouble()).toFloat()
        val jerk = abs(weighted - prevMag)
        prevMag = weighted
        val blended = maxOf(weighted, jerk * 0.85f)
        return blended / GRAVITY
    }

    fun onSample(
        ax: Float,
        ay: Float,
        az: Float,
        nowMs: Long,
        thresholdG: Float,
        gyroRadPerSec: Float,
    ): Pair<Float, Result> {
        if (gyroRadPerSec > GYRO_BLOCK_RAD_PER_SEC) {
            lastFastGyroMs = nowMs
        }

        val impulseG = computeImpulseG(ax, ay, az)
        val blockedByMotion = (nowMs - lastFastGyroMs) < GYRO_MASK_MS
        val inCooldown = (nowMs - lastRawTapMs) < DEBOUNCE_MS

        if (impulseG >= thresholdG.coerceIn(0.18f, 1.30f) && !blockedByMotion && !inCooldown) {
            lastRawTapMs = nowMs
            pendingCount = (pendingCount + 1).coerceAtMost(3)
            lastPendingTapMs = nowMs
            return when (pendingCount) {
                1 -> impulseG to Result.FirstTapArmed(nowMs)
                3 -> {
                    pendingCount = 0
                    impulseG to Result.Immediate(TapFeedbackType.TRIPLE)
                }
                else -> impulseG to Result.None
            }
        }
        return impulseG to Result.None
    }

    /** Call periodically (or on sensor tick) to flush 1-tap or 2-tap after the wait window. */
    fun pollFlush(nowMs: Long): TapFeedbackType? {
        if (pendingCount in 1..2 && (nowMs - lastPendingTapMs) >= MULTI_TAP_WINDOW_MS) {
            val out = if (pendingCount == 1) TapFeedbackType.SINGLE else TapFeedbackType.DOUBLE
            pendingCount = 0
            return out
        }
        return null
    }

    companion object {
        private const val GRAVITY = 9.80665f
        private const val GYRO_BLOCK_RAD_PER_SEC = 1.50f // ~86 deg/s
        private const val GYRO_MASK_MS = 160L
        private const val DEBOUNCE_MS = 145L
        const val MULTI_TAP_WINDOW_MS = 290L
    }
}
