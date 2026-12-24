package com.garickbox.gc.core.model

data class CursorPoint(
    val x: Float,
    val y: Float,
)

data class SnapRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()
}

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
    val eyeSpan: Float = 0f,
    val stability: Float = 0f,
    val zoomFactor: Float = 1f,
    val isCropped: Boolean = false,
    val eyeNoiseNorm: Float = 0f,
    val headNoiseDeg: Float = 0f,
)

sealed interface ControlCommand {
    data class MoveDelta(val dx: Float, val dy: Float, val rawPixels: Boolean = false) : ControlCommand
    data class MoveTo(val x: Float, val y: Float) : ControlCommand
    data class DwellProgress(val progress: Float) : ControlCommand
    data class CursorTint(val tint: String) : ControlCommand // normal, drag, paused, wink, long, lost
    data class SnapTarget(val rect: SnapRect?) : ControlCommand
    data object Click : ControlCommand
    data object DoubleClick : ControlCommand
    data object LongClick : ControlCommand
    data object Back : ControlCommand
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
    val smoothingStrength: Float = 0.72f, // stronger default stability for eye tracking
    val deadzonePx: Float = 22f,
    val targetSnapEnabled: Boolean = true,
    val snapRadiusDp: Float = 42f,
    val autoCalibrateEnabled: Boolean = true,
    val dwellClickEnabled: Boolean = false,
    val dwellClickMs: Long = 1800L,
    val leftEyeClickEnabled: Boolean = true,
    val rightEyePauseEnabled: Boolean = true,
    val swapEyes: Boolean = false,
    val blinkThreshold: Float = 0.55f,
    val edgeScrollEnabled: Boolean = false,
    // Native MediaPipe Face Blendshapes gestures (zero extra CV cost)
    val cheekPuffBackEnabled: Boolean = true,
    val mouthShiftScrollEnabled: Boolean = true,
    val jawOpenClickEnabled: Boolean = false,
    val browUpRecenterEnabled: Boolean = false,
    // v0.4.0: HD face ROI crop-zoom + Analog Head-Pose ("Нос") cursor driver
    val cursorDriver: String = "gaze", // "gaze" | "nose"
    val faceCropZoomEnabled: Boolean = true,
    val noseSpeed: Float = 1.15f,
    val noseDeadzoneDeg: Float = 3.8f,
    val noseInvertX: Boolean = true,
    val noseInvertY: Boolean = false,
    // v0.5.0: IMU-stabilized Nose downward boost + dedicated Hardware Gyroscope Air-Mouse (mode4_gyro)
    val noseSpeedY: Float = 1.65f,
    val noseDownBoost: Float = 1.65f,
    val noseImuStabilizeEnabled: Boolean = true,
    val gyroSensitivity: Float = 1.25f,
    val gyroDeadzoneDegPerSec: Float = 1.8f,
    val gyroInvertX: Boolean = false,
    val gyroInvertY: Boolean = false,
    val gyroWinkClickEnabled: Boolean = false,
)

/**
 * Rich observation from MediaPipe Face Landmarker.
 * Both irisX and irisY are normalized by EYE WIDTH (never open-eyelid height!)
 * and roll-compensated so squinting or tilting your head doesn't explode Y.
 */
data class GazeSample(
    val irisX: Float,
    val irisY: Float,
    val leftIrisX: Float = irisX,
    val leftIrisY: Float = irisY,
    val rightIrisX: Float = irisX,
    val rightIrisY: Float = irisY,
    val headYaw: Float = 0f,
    val headPitch: Float = 0f,
    val headRoll: Float = 0f,
    val eyeSpan: Float = 0.24f, // inter-ocular outer distance (proxy for camera distance)
    val leftBlinkScore: Float = 0f,
    val rightBlinkScore: Float = 0f,
    val jawOpenScore: Float = 0f,
    val cheekPuffScore: Float = 0f,
    val mouthLeftScore: Float = 0f,
    val mouthRightScore: Float = 0f,
    val browInnerUpScore: Float = 0f,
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
 * Saved personal 3D face reference captured during calibration.
 * Helps reject background faces, warn on large posture shifts, and hold position on brief loss.
 */
data class FaceProfile(
    val baseEyeSpan: Float = 0.24f,
    val baseYaw: Float = 0f,
    val basePitch: Float = 0f,
    val baseRoll: Float = 0f,
) {
    fun serialize(): String = "$baseEyeSpan;$baseYaw;$basePitch;$baseRoll"

    companion object {
        fun deserialize(raw: String?): FaceProfile? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val p = raw.split(";")
                if (p.size != 4) return null
                FaceProfile(p[0].toFloat(), p[1].toFloat(), p[2].toFloat(), p[3].toFloat())
            }.getOrNull()
        }
    }
}

/**
 * Regularized linear regression model (5 weights per axis) + backward compatibility
 * with older 8-weight records. Linear ridge regression avoids parabolic edge explosion
 * under mobile webcam noise.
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
        fun deserialize(raw: String?): GazeCalibrationModel? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val parts = raw.split(";")
                when (parts.size) {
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
