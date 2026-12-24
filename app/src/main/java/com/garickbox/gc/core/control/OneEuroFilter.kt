package com.garickbox.gc.core.control

import kotlin.math.PI
import kotlin.math.abs

/**
 * Low-latency adaptive low-pass filter (Casiez et al., 2012).
 * Smooths slow jitter while staying responsive during fast cursor movement.
 */
class OneEuroFilter(
    var minCutoff: Double = 1.4,
    var beta: Double = 0.04,
    private val dCutoff: Double = 1.0,
) {
    private var prevX: Double? = null
    private var prevDx: Double = 0.0
    private var prevTimeNs: Long? = null

    fun filter(x: Double, timestampNs: Long): Double {
        val lastX = prevX
        val lastT = prevTimeNs
        if (lastX == null || lastT == null) {
            prevX = x
            prevDx = 0.0
            prevTimeNs = timestampNs
            return x
        }
        val dt = ((timestampNs - lastT).coerceAtLeast(1_000_000L)) / 1_000_000_000.0
        val dx = (x - lastX) / dt
        val aD = alpha(dCutoff, dt)
        val edx = aD * dx + (1.0 - aD) * prevDx
        val cutoff = minCutoff + beta * abs(edx)
        val a = alpha(cutoff, dt)
        val filtered = a * x + (1.0 - a) * lastX

        prevX = filtered
        prevDx = edx
        prevTimeNs = timestampNs
        return filtered
    }

    fun reset() {
        prevX = null
        prevDx = 0.0
        prevTimeNs = null
    }

    private fun alpha(cutoff: Double, dt: Double): Double {
        val tau = 1.0 / (2.0 * PI * cutoff.coerceAtLeast(0.01))
        return 1.0 / (1.0 + tau / dt)
    }
}
