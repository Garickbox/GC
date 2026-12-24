package com.garickbox.gc.feature.mode2

import com.garickbox.gc.core.model.CalibrationPair
import com.garickbox.gc.core.model.GazeCalibrationModel
import kotlin.math.abs

/**
 * Ridge-regularized least-squares solver mapping [1, irisX, irisY, headYaw, headPitch]
 * to screen coordinates (x, y). Unlike Matrix.setPolyToPoly (max 4 points), this
 * cleanly fits 5-9 calibration points and accounts for head pose compensation.
 */
object GazeCalibrator {

    private const val FEATURES = 5

    fun fit(pairs: List<CalibrationPair>, lambda: Double = 1e-3): GazeCalibrationModel? {
        if (pairs.size < 4) return null

        val ata = Array(FEATURES) { DoubleArray(FEATURES) }
        val atbx = DoubleArray(FEATURES)
        val atby = DoubleArray(FEATURES)

        for (p in pairs) {
            val f = doubleArrayOf(
                1.0,
                p.sample.irisX.toDouble(),
                p.sample.irisY.toDouble(),
                p.sample.headYaw.toDouble(),
                p.sample.headPitch.toDouble(),
            )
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

        // Ridge regularization on non-bias weights avoids singular matrices
        for (i in 1 until FEATURES) ata[i][i] += lambda
        ata[0][0] += 1e-6

        val wx = solveGaussian(ata.map { it.copyOf() }.toTypedArray(), atbx.copyOf()) ?: return null
        val wy = solveGaussian(ata.map { it.copyOf() }.toTypedArray(), atby.copyOf()) ?: return null
        return GazeCalibrationModel(wx, wy, pairs.size)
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
