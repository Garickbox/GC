package com.garickbox.gc.feature.mode2

import com.garickbox.gc.core.model.CalibrationPair
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.FaceProfile
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

data class CalibrationFitReport(
    val model: GazeCalibrationModel,
    val pointErrorsPx: List<Float>,
    val predictedPoints: List<CursorPoint>,
    val flaggedIndices: List<Int>,
    val medianErrorPx: Float,
    val avgErrorPx: Float,
)

/**
 * Pure Kotlin calibration solver using regularized LINEAR ridge regression (5 features):
 *   [1, irisX, irisY, headYaw, headPitch]
 *
 * v0.3.0 improvements:
 *  - Linear ridge (lambda = 0.08) prevents parabolic edge explosion under mobile webcam noise
 *  - Trimmed median (drops farthest 25% of frames around initial median) eliminates blink/saccade spikes
 *  - Generates a personal FaceProfile baseline (eyeSpan, yaw, pitch, roll) for distance & posture checks
 *  - Supports live online fitting starting from just 5 points so the calibration cursor moves in real time
 */
object GazeCalibrator {
    private const val FEATURES = 5

    /** 20-point grid (4 columns x 5 rows) across safe viewport margins (8%..92%). */
    fun defaultGrid20(): List<Pair<Float, Float>> {
        val xs = listOf(0.08f, 0.36f, 0.64f, 0.92f)
        val ys = listOf(0.11f, 0.305f, 0.50f, 0.695f, 0.88f)
        return buildList {
            for ((rowIdx, y) in ys.withIndex()) {
                val orderedXs = if (rowIdx % 2 == 0) xs else xs.reversed()
                for (x in orderedXs) {
                    add(x to y)
                }
            }
        }
    }

    /** Robust trimmed median: discards the farthest 25% of frames from the initial median. */
    fun trimmedMedianSample(samples: List<GazeSample>): GazeSample? {
        if (samples.isEmpty()) return null
        if (samples.size <= 3) return medianOfList(samples)
        val initX = medianOf(samples.map { it.irisX })
        val initY = medianOf(samples.map { it.irisY })
        val keepCount = max(3, (samples.size * 0.75f).toInt())
        val trimmed = samples
            .sortedBy { hypot(it.irisX - initX, it.irisY - initY) }
            .take(keepCount)
        return medianOfList(trimmed)
    }

    /** Alias kept for compatibility with existing callers/tests. */
    fun medianSample(samples: List<GazeSample>): GazeSample? = trimmedMedianSample(samples)

    fun buildFaceProfile(pairs: List<CalibrationPair>): FaceProfile? {
        if (pairs.isEmpty()) return null
        return FaceProfile(
            baseEyeSpan = medianOf(pairs.map { it.sample.eyeSpan }).coerceIn(0.08f, 0.7f),
            baseYaw = medianOf(pairs.map { it.sample.headYaw }),
            basePitch = medianOf(pairs.map { it.sample.headPitch }),
            baseRoll = medianOf(pairs.map { it.sample.headRoll }),
        )
    }

    fun fit(pairs: List<CalibrationPair>, lambda: Double = 0.08): GazeCalibrationModel? =
        fitAndEvaluate(pairs, lambda)?.model

    fun fitAndEvaluate(
        pairs: List<CalibrationPair>,
        lambda: Double = 0.08,
        minPoints: Int = 5,
    ): CalibrationFitReport? {
        if (pairs.size < minPoints) return null

        val ata = Array(FEATURES) { DoubleArray(FEATURES) }
        val atbx = DoubleArray(FEATURES)
        val atby = DoubleArray(FEATURES)

        for (p in pairs) {
            val f = featuresFor(p.sample)
            val tx = p.targetX.toDouble()
            val ty = p.targetY.toDouble()
            for (i in 0 until FEATURES) {
                atbx[i] += f[i] * tx
                atby[i] += f[i] * ty
                for (j in 0 until FEATURES) {
                    ata[i][j] += f[i] * f[j]
                }
            }
        }
        // Ridge penalty on slope weights only (keep intercept unpenalized)
        for (i in 1 until FEATURES) ata[i][i] += lambda
        ata[0][0] += 1e-6

        val wx = solveGaussian(ata.map { it.copyOf() }.toTypedArray(), atbx.copyOf()) ?: return null
        val wy = solveGaussian(ata.map { it.copyOf() }.toTypedArray(), atby.copyOf()) ?: return null

        val rawModel = GazeCalibrationModel(wx, wy, pairs.size, 0f)
        val predicted = pairs.map { p -> rawModel.map(p.sample) }
        val errors = pairs.mapIndexed { idx, p ->
            hypot(predicted[idx].x - p.targetX, predicted[idx].y - p.targetY)
        }
        val sortedErr = errors.sorted()
        val medianErr = sortedErr[sortedErr.size / 2]
        val avgErr = if (errors.isNotEmpty()) errors.sum() / errors.size else 0f

        val threshold = max(115f, medianErr * 1.75f)
        val flagged = errors.mapIndexedNotNull { idx, err ->
            if (err > threshold) idx to err else null
        }.sortedByDescending { it.second }
            .take(6)
            .map { it.first }
            .sorted()

        return CalibrationFitReport(
            model = rawModel.copy(avgErrorPx = avgErr),
            pointErrorsPx = errors,
            predictedPoints = predicted,
            flaggedIndices = flagged,
            medianErrorPx = medianErr,
            avgErrorPx = avgErr,
        )
    }

    private fun medianOfList(samples: List<GazeSample>): GazeSample = GazeSample(
        irisX = medianOf(samples.map { it.irisX }),
        irisY = medianOf(samples.map { it.irisY }),
        leftIrisX = medianOf(samples.map { it.leftIrisX }),
        leftIrisY = medianOf(samples.map { it.leftIrisY }),
        rightIrisX = medianOf(samples.map { it.rightIrisX }),
        rightIrisY = medianOf(samples.map { it.rightIrisY }),
        headYaw = medianOf(samples.map { it.headYaw }),
        headPitch = medianOf(samples.map { it.headPitch }),
        headRoll = medianOf(samples.map { it.headRoll }),
        eyeSpan = medianOf(samples.map { it.eyeSpan }),
    )

    private fun medianOf(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 0) (s[mid - 1] + s[mid]) * 0.5f else s[mid]
    }

    private fun featuresFor(s: GazeSample): DoubleArray = doubleArrayOf(
        1.0,
        s.irisX.toDouble(),
        s.irisY.toDouble(),
        s.headYaw.toDouble(),
        s.headPitch.toDouble(),
    )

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
