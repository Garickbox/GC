package com.garickbox.gc.core.model

data class CursorPoint(
    val x: Float,
    val y: Float,
)

enum class ScrollDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT,
}

enum class GazeTrackerState {
    IDLE,
    STARTING,
    NO_FACE,
    TRACKING,
    PAUSED,
    ERROR,
}

data class GazeStatusSnapshot(
    val state: GazeTrackerState = GazeTrackerState.IDLE,
    val message: String = "Камера не запущена",
    val leftBlink: Float = 0f,
    val rightBlink: Float = 0f,
)

sealed interface ControlCommand {
    data class MoveDelta(val dx: Float, val dy: Float) : ControlCommand
    data class MoveTo(val x: Float, val y: Float) : ControlCommand
    data class DwellProgress(val progress: Float) : ControlCommand
    data class CursorTint(val tint: String) : ControlCommand // "normal", "drag", "paused", "wink", "long"
    data object Click : ControlCommand
    data object DoubleClick : ControlCommand
    data object LongClick : ControlCommand
    data class Swipe(
        val from: CursorPoint,
        val to: CursorPoint,
        val durationMs: Long = 280L,
    ) : ControlCommand
    data class Scroll(val direction: ScrollDirection) : ControlCommand
    data object ToggleDragMode : ControlCommand
    data object HideControls : ControlCommand
}

data class ModeConfig(
    val activeModeId: String = "mode1_touchpad",
    val cursorSizeDp: Float = 26f,
    val cursorAlpha: Float = 0.92f,
    val cursorSpeed: Float = 1.4f,
    val smoothingStrength: Float = 0.55f, // 0 = crisp, 1 = extra smooth
    val dwellClickEnabled: Boolean = false,
    val dwellClickMs: Long = 1800L,
    val leftEyeClickEnabled: Boolean = true,
    val rightEyePauseEnabled: Boolean = true,
    val swapEyes: Boolean = false,
    val blinkThreshold: Float = 0.55f, // 0.35..0.80
    val edgeScrollEnabled: Boolean = false,
)

/**
 * Raw observation produced by Mode 2 (MediaPipe Face Landmarker).
 * irisX/irisY are normalized eye-center offsets (-1..1).
 * headYaw/headPitch are radians or normalized head pose angles (-1..1).
 * leftBlinkScore/rightBlinkScore are MediaPipe eyeBlinkLeft/Right blendshape scores (0..1).
 */
data class GazeSample(
    val irisX: Float,
    val irisY: Float,
    val headYaw: Float = 0f,
    val headPitch: Float = 0f,
    val leftBlinkScore: Float = 0f,
    val rightBlinkScore: Float = 0f,
    val leftEyeClosed: Boolean = false,
    val rightEyeClosed: Boolean = false,
    val timestampNs: Long = System.nanoTime(),
)

data class CalibrationPair(
    val sample: GazeSample,
    val targetX: Float,
    val targetY: Float,
    val normX: Float = 0f,
    val normY: Float = 0f,
)

/**
 * 8-weight quadratic ridge regression model per axis:
 * [1, irisX, irisY, headYaw, headPitch, irisX^2, irisY^2, irisX*irisY]
 * Captures edge curvature accurately when fitted on 20+ calibration points.
 */
data class GazeCalibrationModel(
    val weightsX: DoubleArray,
    val weightsY: DoubleArray,
    val pointCount: Int,
    val avgErrorPx: Float = 0f,
) {
    fun map(sample: GazeSample): CursorPoint {
        val ix = sample.irisX.toDouble()
        val iy = sample.irisY.toDouble()
        val hy = sample.headYaw.toDouble()
        val hp = sample.headPitch.toDouble()
        val f = if (weightsX.size >= 8) {
            doubleArrayOf(1.0, ix, iy, hy, hp, ix * ix, iy * iy, ix * iy)
        } else {
            doubleArrayOf(1.0, ix, iy, hy, hp)
        }
        var sx = 0.0
        var sy = 0.0
        val n = minOf(f.size, weightsX.size, weightsY.size)
        for (i in 0 until n) {
            sx += weightsX[i] * f[i]
            sy += weightsY[i] * f[i]
        }
        return CursorPoint(sx.toFloat(), sy.toFloat())
    }

    fun serialize(): String =
        "${pointCount};${avgErrorPx};" +
            weightsX.joinToString(",") + ";" +
            weightsY.joinToString(",")

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GazeCalibrationModel) return false
        return pointCount == other.pointCount &&
            avgErrorPx == other.avgErrorPx &&
            weightsX.contentEquals(other.weightsX) &&
            weightsY.contentEquals(other.weightsY)
    }

    override fun hashCode(): Int {
        var result = weightsX.contentHashCode()
        result = 31 * result + weightsY.contentHashCode()
        result = 31 * result + pointCount
        result = 31 * result + avgErrorPx.hashCode()
        return result
    }

    companion object {
        const val FEATURE_COUNT = 8

        fun deserialize(raw: String?): GazeCalibrationModel? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val parts = raw.split(";")
                when (parts.size) {
                    // Backward compatibility with v0.1 5-weight format
                    3 -> {
                        val count = parts[0].toInt()
                        val wx = parts[1].split(",").map { it.toDouble() }.toDoubleArray()
                        val wy = parts[2].split(",").map { it.toDouble() }.toDoubleArray()
                        if (wx.size != 5 || wy.size != 5) return null
                        GazeCalibrationModel(wx, wy, count, 0f)
                    }
                    4 -> {
                        val count = parts[0].toInt()
                        val err = parts[1].toFloat()
                        val wx = parts[2].split(",").map { it.toDouble() }.toDoubleArray()
                        val wy = parts[3].split(",").map { it.toDouble() }.toDoubleArray()
                        if (wx.size !in listOf(5, 8) || wy.size != wx.size) return null
                        GazeCalibrationModel(wx, wy, count, err)
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }
}
