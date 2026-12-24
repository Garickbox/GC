package com.garickbox.gc.feature.mode2

import com.garickbox.gc.core.model.CalibrationPair
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

data class CalibrationFitReport(
    val model: GazeCalibrationModel,
    val pointErrorsPx: List<Float>,
    val flaggedIndices: List<Int>,
    val medianErrorPx: Float,
    val avgErrorPx: Float,
)

/**
 * 20+ point quadratic ridge-regularized least-squares calibrator.
 * Features: [1, irisX, irisY, headYaw, headPitch, irisX^2, irisY^2, irisX*irisY]
 * Automatically detects disputed/outlier points so the user only recalibrates weak dots.
 */
object GazeCalibrator {
    private const val FEATURES = 8
    const val MIN_POINTS = 20

    fun defaultGrid20(): List<Pair<Float, Float>> {
        val xs = listOf(0.09f, 0.36f, 0.64f, 0.91f)
        val ys = listOf(0.10f, 0.30f, 0.50f, 0.70f, 0.90f)
        val out = ArrayList<Pair<Float, Float>>(20)
        ys.forEachIndexed { row, y ->
            val rowXs = if (row % 2 == 0) xs else xs.reversed()
            for (x in rowXs) out.add(x to y)
        }
        return out
    }

    fun medianSample(samples: List<GazeSample>): GazeSample? {
        if (samples.isEmpty()) return null
        fun medianOf(values: List<Float>): Float {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5f
        }
        return GazeSample(
            irisX = medianOf(samples.map { it.irisX }),
            irisY = medianOf(samples.map { it.irisY }),
            headYaw = medianOf(samples.map { it.headYaw }),
            headPitch = medianOf(samples.map { it.headPitch }),
        )
    }

    fun fit(pairs: List<CalibrationPair>, lambda: Double = 2e-3): GazeCalibrationModel? =
        fitAndEvaluate(pairs, lambda)?.model

    fun fitAndEvaluate(
        pairs: List<CalibrationPair>,
        lambda: Double = 2e-3,
    ): CalibrationFitReport? {
        if (pairs.size < 8) return null
        val useFeatures = if (pairs.size >= 12) FEATURES else 5

        val ata = Array(useFeatures) { DoubleArray(useFeatures) }
        val atbx = DoubleArray(useFeatures)
        val atby = DoubleArray(useFeatures)

        for (p in pairs) {
            val f = featuresFor(p.sample, useFeatures)
            val tx = p.targetX.toDouble()
            val ty = p.targetY.toDouble()
            for (i in 0 until useFeatures) {
                atbx[i] += f[i] * tx
                atby[i] += f[i] * ty
                for (j in 0 until useFeatures) {
                    ata[i][j] += f[i] * f[j]
                }
            }
        }
        for (i in 1 until useFeatures) ata[i][i] += lambda
        ata[0][0] += 1e-6

        val wx = solveGaussian(ata.map { it.copyOf() }.toTypedArray(), atbx.copyOf()) ?: return null
        val wy = solveGaussian(ata.map { it.copyOf() }.toTypedArray(), atby.copyOf()) ?: return null

        val rawModel = GazeCalibrationModel(wx, wy, pairs.size, 0f)
        val errors = pairs.map { p ->
            val pred = rawModel.map(p.sample)
            hypot(pred.x - p.targetX, pred.y - p.targetY)
        }
        val sortedErr = errors.sorted()
        val medianErr = sortedErr[sortedErr.size / 2]
        val avgErr = if (errors.isNotEmpty()) errors.sum() / errors.size else 0f

        val threshold = max(110f, medianErr * 1.75f)
        val flagged = errors.mapIndexedNotNull { idx, err ->
            if (err > threshold) idx to err else null
        }.sortedByDescending { it.second }
            .take(6)
            .map { it.first }
            .sorted()

        return CalibrationFitReport(
            model = rawModel.copy(avgErrorPx = avgErr),
            pointErrorsPx = errors,
            flaggedIndices = flagged,
            medianErrorPx = medianErr,
            avgErrorPx = avgErr,
        )
    }

    private fun featuresFor(s: GazeSample, count: Int): DoubleArray {
        val ix = s.irisX.toDouble()
        val iy = s.irisY.toDouble()
        val hy = s.headYaw.toDouble()
        val hp = s.headPitch.toDouble()
        return if (count == 8) {
            doubleArrayOf(1.0, ix, iy, hy, hp, ix * ix, iy * iy, ix * iy)
        } else {
            doubleArrayOf(1.0, ix, iy, hy, hp)
        }
    }

    private fun solveGaussian(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        for (col in 0 until n) {
            var pivotRow = col
            var maxVal = abs(a[col][col])
            for (row in col + 1 until n) {
                val v = abs(a[row][col])
                if (v > maxVal) {
                    maxVal = v
                    pivotRow = row
                }
            }
            if (maxVal < 1e-12) return null
            if (pivotRow != col) {
                val tmp = a[col]
                a[col] = a[pivotRow]
                a[pivotRow] = tmp
                val tb = b[col]
                b[col] = b[pivotRow]
                b[pivotRow] = tb
            }
            val pivot = a[col][col]
            for (row in col + 1 until n) {
                val factor = a[row][col] / pivot
                for (k in col until n) a[row][k] -= factor * a[col][k]
                b[row] -= factor * b[col]
            }
        }
        val x = DoubleArray(n)
        for (row in n - 1 downTo 0) {
            var sum = b[row]
            for (k in row + 1 until n) sum -= a[row][k] * x[k]
            x[row] = sum / a[row][row]
        }
        return x
    }
}
