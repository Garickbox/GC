package com.garickbox.gc.feature.mode2

import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.SnapRect
import java.util.ArrayDeque
import kotlin.math.hypot

/**
 * Silent background auto-calibration based on real snapped target clicks.
 * Collects up to 12 confident residuals (targetCenter - rawPredictedPoint).
 * When at least 6 clicks reveal a consistent drift > 18 px, gently nudges
 * autoBiasX/autoBiasY (20% step, clamped to +/-160 px).
 */
class ImplicitCalibrator(
    initialBiasX: Float = 0f,
    initialBiasY: Float = 0f,
) {
    private val residuals = ArrayDeque<Pair<Float, Float>>(MAX_SAMPLES + 2)

    var biasX: Float = initialBiasX.coerceIn(-MAX_BIAS_PX, MAX_BIAS_PX)
        private set

    var biasY: Float = initialBiasY.coerceIn(-MAX_BIAS_PX, MAX_BIAS_PX)
        private set

    fun setBias(x: Float, y: Float) {
        biasX = x.coerceIn(-MAX_BIAS_PX, MAX_BIAS_PX)
        biasY = y.coerceIn(-MAX_BIAS_PX, MAX_BIAS_PX)
        residuals.clear()
    }

    fun reset() {
        biasX = 0f
        biasY = 0f
        residuals.clear()
    }

    /**
     * Records a confident click on a snapped UI target.
     * Returns updated (biasX, biasY) if an adjustment was applied, otherwise null.
     */
    fun recordSnappedClick(rawPredicted: CursorPoint, target: SnapRect): Pair<Float, Float>? {
        val dx = target.centerX - rawPredicted.x
        val dy = target.centerY - rawPredicted.y
        val err = hypot(dx, dy)
        // Ignore wild outliers or already dead-on hits
        if (err > MAX_RESIDUAL_PX) return null

        if (residuals.size >= MAX_SAMPLES) {
            residuals.removeFirst()
        }
        residuals.addLast(dx to dy)

        if (residuals.size < MIN_HITS_TO_NUDGE) return null

        val medDx = median(residuals.map { it.first })
        val medDy = median(residuals.map { it.second })
        val drift = hypot(medDx, medDy)
        if (drift <= DRIFT_THRESHOLD_PX) return null

        val nextX = (biasX + medDx * NUDGE_FACTOR).coerceIn(-MAX_BIAS_PX, MAX_BIAS_PX)
        val nextY = (biasY + medDy * NUDGE_FACTOR).coerceIn(-MAX_BIAS_PX, MAX_BIAS_PX)
        val changed = hypot(nextX - biasX, nextY - biasY) >= 1.5f
        biasX = nextX
        biasY = nextY
        // Drain half the buffer so one burst doesn't over-correct repeatedly
        repeat(residuals.size / 2) {
            if (residuals.isNotEmpty()) residuals.removeFirst()
        }
        return if (changed) biasX to biasY else null
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 0) (s[mid - 1] + s[mid]) * 0.5f else s[mid]
    }

    companion object {
        private const val MAX_SAMPLES = 12
        private const val MIN_HITS_TO_NUDGE = 6
        private const val DRIFT_THRESHOLD_PX = 18f
        private const val MAX_RESIDUAL_PX = 240f
        private const val NUDGE_FACTOR = 0.20f
        private const val MAX_BIAS_PX = 160f
    }
}
