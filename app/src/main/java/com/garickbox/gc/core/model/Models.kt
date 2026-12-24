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

sealed interface ControlCommand {
    data class MoveDelta(val dx: Float, val dy: Float) : ControlCommand
    data class MoveTo(val x: Float, val y: Float) : ControlCommand
    data class DwellProgress(val progress: Float) : ControlCommand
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
    val smoothingStrength: Float = 0.5f, // 0 = crisp, 1 = extra smooth
    val dwellClickMs: Long = 1800L,
    val blinkClickEnabled: Boolean = false,
)

/**
 * Raw observation produced by Mode 2 (gaze / head-tracking backend).
 * irisX/irisY are normalized eye-center offsets (-1..1).
 * headYaw/headPitch are radians or normalized head pose angles (-1..1).
 */
data class GazeSample(
    val irisX: Float,
    val irisY: Float,
    val headYaw: Float = 0f,
    val headPitch: Float = 0f,
    val leftEyeClosed: Boolean = false,
    val rightEyeClosed: Boolean = false,
    val timestampNs: Long = System.nanoTime(),
)

data class CalibrationPair(
    val sample: GazeSample,
    val targetX: Float,
    val targetY: Float,
)

/**
 * 5-weight linear model per axis:
 * screenX = wX[0] + wX[1]*irisX + wX[2]*irisY + wX[3]*headYaw + wX[4]*headPitch
 * screenY = wY[0] + wY[1]*irisX + wY[2]*irisY + wY[3]*headYaw + wY[4]*headPitch
 */
data class GazeCalibrationModel(
    val weightsX: DoubleArray,
    val weightsY: DoubleArray,
    val pointCount: Int,
) {
    fun map(sample: GazeSample): CursorPoint {
        val sx = weightsX[0] +
            weightsX[1] * sample.irisX +
            weightsX[2] * sample.irisY +
            weightsX[3] * sample.headYaw +
            weightsX[4] * sample.headPitch
        val sy = weightsY[0] +
            weightsY[1] * sample.irisX +
            weightsY[2] * sample.irisY +
            weightsY[3] * sample.headYaw +
            weightsY[4] * sample.headPitch
        return CursorPoint(sx.toFloat(), sy.toFloat())
    }

    fun serialize(): String =
        "${pointCount};" +
            weightsX.joinToString(",") + ";" +
            weightsY.joinToString(",")

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GazeCalibrationModel) return false
        return pointCount == other.pointCount &&
            weightsX.contentEquals(other.weightsX) &&
            weightsY.contentEquals(other.weightsY)
    }

    override fun hashCode(): Int {
        var result = weightsX.contentHashCode()
        result = 31 * result + weightsY.contentHashCode()
        result = 31 * result + pointCount
        return result
    }

    companion object {
        fun deserialize(raw: String?): GazeCalibrationModel? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val parts = raw.split(";")
                if (parts.size != 3) return null
                val count = parts[0].toInt()
                val wx = parts[1].split(",").map { it.toDouble() }.toDoubleArray()
                val wy = parts[2].split(",").map { it.toDouble() }.toDoubleArray()
                if (wx.size != 5 || wy.size != 5) return null
                GazeCalibrationModel(wx, wy, count)
            }.getOrNull()
        }
    }
}
