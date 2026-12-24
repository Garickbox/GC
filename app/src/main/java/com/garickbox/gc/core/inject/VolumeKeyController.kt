package com.garickbox.gc.core.inject

/**
 * Pure Kotlin state machine for Scenario 3 Volume Key controls:
 *  - Active + Unpaused:
 *      * Volume Up   short       -> Back
 *      * Volume Up   hold >=480ms -> Center Cursor
 *      * Volume Down short       -> Enter / Send
 *      * Volume Down hold >=480ms -> Long Click
 *      * Both pressed together   -> Toggle Pause (hands volume back to OS)
 *  - Paused:
 *      * Single key passes through as normal OS volume
 *      * Both pressed together   -> Resume Air-Mouse
 */
class VolumeKeyController {

    enum class Key { UP, DOWN }

    enum class Action {
        BACK,
        CENTER_CURSOR,
        ENTER_OR_SEND,
        LONG_CLICK,
        TOGGLE_PAUSE,
    }

    data class KeyDecision(
        val consume: Boolean,
        val immediateAction: Action? = null,
        val scheduleHoldKey: Key? = null,
        val cancelHold: Boolean = false,
    )

    private var upDown = false
    private var downDown = false
    private var upDownAtMs = 0L
    private var downDownAtMs = 0L
    private var chordFired = false
    private var holdFiredKey: Key? = null

    fun reset() {
        upDown = false
        downDown = false
        upDownAtMs = 0L
        downDownAtMs = 0L
        chordFired = false
        holdFiredKey = null
    }

    fun onKeyDown(
        key: Key,
        nowMs: Long,
        repeatCount: Int,
        isOverlayActive: Boolean,
        isPaused: Boolean,
        interceptEnabled: Boolean,
    ): KeyDecision {
        if (!isOverlayActive || !interceptEnabled) {
            return KeyDecision(consume = false)
        }
        if (repeatCount > 0) {
            return KeyDecision(consume = !isPaused)
        }

        if (key == Key.UP) {
            upDown = true
            upDownAtMs = nowMs
        } else {
            downDown = true
            downDownAtMs = nowMs
        }

        // Both Volume Up + Down pressed together -> Pause / Resume chord!
        if (upDown && downDown && !chordFired) {
            val diff = kotlin.math.abs(upDownAtMs - downDownAtMs)
            if (diff <= CHORD_WINDOW_MS) {
                chordFired = true
                holdFiredKey = null
                return KeyDecision(
                    consume = true,
                    immediateAction = Action.TOGGLE_PAUSE,
                    cancelHold = true,
                )
            }
        }

        // While paused, allow normal OS volume changes!
        if (isPaused) {
            return KeyDecision(consume = false)
        }

        holdFiredKey = null
        return KeyDecision(consume = true, scheduleHoldKey = key)
    }

    fun onHoldTimeout(key: Key, isPaused: Boolean): Action? {
        if (isPaused || chordFired) return null
        val stillDown = if (key == Key.UP) upDown else downDown
        if (!stillDown) return null
        holdFiredKey = key
        return if (key == Key.UP) Action.CENTER_CURSOR else Action.LONG_CLICK
    }

    fun onKeyUp(
        key: Key,
        isOverlayActive: Boolean,
        isPaused: Boolean,
        interceptEnabled: Boolean,
    ): KeyDecision {
        if (!isOverlayActive || !interceptEnabled) {
            if (key == Key.UP) upDown = false else downDown = false
            if (!upDown && !downDown) chordFired = false
            return KeyDecision(consume = false)
        }

        val wasChord = chordFired
        val wasHold = holdFiredKey == key
        if (key == Key.UP) upDown = false else downDown = false
        if (!upDown && !downDown) {
            chordFired = false
            holdFiredKey = null
        }

        if (wasChord) {
            return KeyDecision(consume = true, cancelHold = true)
        }
        if (isPaused) {
            return KeyDecision(consume = false)
        }
        if (wasHold) {
            return KeyDecision(consume = true, cancelHold = true)
        }

        val shortAction = if (key == Key.UP) Action.BACK else Action.ENTER_OR_SEND
        return KeyDecision(
            consume = true,
            immediateAction = shortAction,
            cancelHold = true,
        )
    }

    companion object {
        const val HOLD_MS = 480L
        const val CHORD_WINDOW_MS = 220L
    }
}
