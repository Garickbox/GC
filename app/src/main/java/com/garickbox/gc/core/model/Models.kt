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

enum class TapFeedbackType {
    SINGLE,
    DOUBLE,
    TRIPLE,
}

data class TapDebugSnapshot(
    val liveImpulseG: Float = 0f,
    val peakImpulseG: Float = 0f,
    val lastTapLabel: String = "Постучи по корпусу для проверки",
    val lastTapSeq: Int = 0,
)

sealed interface ControlCommand {
    data class MoveDelta(val dx: Float, val dy: Float) : ControlCommand
    data class MoveTo(val x: Float, val y: Float) : ControlCommand
    data class CursorTint(val tint: String) : ControlCommand // normal, paused, tap, long
    data class SnapTarget(val rect: SnapRect?) : ControlCommand
    data class ClickAt(val point: CursorPoint) : ControlCommand
    data class DoubleClickAt(val point: CursorPoint) : ControlCommand
    data class LongClickAt(val point: CursorPoint) : ControlCommand
    data object Click : ControlCommand
    data object DoubleClick : ControlCommand
    data object LongClick : ControlCommand
    data object Back : ControlCommand
    data object EnterOrSend : ControlCommand
    data object CenterCursor : ControlCommand
    data object TogglePause : ControlCommand
    data class Scroll(val direction: ScrollDirection) : ControlCommand
    data object HideControls : ControlCommand
}

data class GyroConfig(
    val cursorSizeDp: Float = 24f,
    val cursorAlpha: Float = 0.92f,
    val gyroSensitivity: Float = 1.25f,
    val gyroDeadzoneDegPerSec: Float = 1.8f,
    val gyroInvertX: Boolean = false,
    val gyroInvertY: Boolean = false,
    val targetSnapEnabled: Boolean = true,
    val tapEnabled: Boolean = true,
    val tapThresholdG: Float = 0.42f, // 0.22..1.10 G linear acceleration impulse
    val tapRollbackMs: Int = 120,     // rolls click back before finger nudged phone
    val volumeKeysEnabled: Boolean = true,
    val hapticEnabled: Boolean = true,
    val minimalDotMode: Boolean = true, // Scenario 3 default: tiny corner dot only
)
