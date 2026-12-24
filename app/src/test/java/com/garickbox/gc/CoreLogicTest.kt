package com.garickbox.gc

import com.garickbox.gc.core.inject.VolumeKeyController
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.TapFeedbackType
import com.garickbox.gc.core.overlay.CursorHistory
import com.garickbox.gc.feature.gyro.GyroMouseMath
import com.garickbox.gc.feature.gyro.TapImpulseMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {

    @Test
    fun gyroMouseMathCancelsRestDriftAndRespondsSmoothly() {
        val gm = GyroMouseMath()
        var t = 1_000_000_000L
        repeat(10) {
            val d = gm.update(0.015f, -0.01f, t, sensitivity = 1.2f, deadzoneDegPerSec = 1.8f, invertX = false, invertY = false, screenWidthPx = 1080f)
            assertEquals(0f, d.first, 0.001f)
            assertEquals(0f, d.second, 0.001f)
            t += 20_000_000L
        }
        var moveX = 0f
        repeat(6) {
            moveX = gm.update(-0.6f, 0f, t, sensitivity = 1.2f, deadzoneDegPerSec = 1.8f, invertX = false, invertY = false, screenWidthPx = 1080f).first
            t += 20_000_000L
        }
        assertTrue("Expected positive X move from gyro turn, got $moveX", moveX > 5f)
    }

    @Test
    fun cursorHistoryRollsBackBeforeTapImpact() {
        val h = CursorHistory(maxSamples = 16)
        h.record(100_000_000L, 200f, 300f)
        h.record(150_000_000L, 220f, 310f)
        h.record(240_000_000L, 260f, 390f) // nudged by finger during tap!
        val before = h.pointAtOrBefore(170_000_000L, CursorPoint(260f, 390f))
        assertEquals(220f, before.x, 0.1f)
        assertEquals(310f, before.y, 0.1f)
    }

    @Test
    fun tapImpulseMathDistinguishesSingleDoubleTripleAndBlocksMotion() {
        val m = TapImpulseMath()
        // Rapid wrist turn suppresses tap
        val (_, blocked) = m.onSample(0f, 0f, 10f, nowMs = 100L, thresholdG = 0.4f, gyroRadPerSec = 2.5f)
        assertEquals(TapImpulseMath.Result.None, blocked)

        // Single tap -> flushes SINGLE after window
        val (_, r1) = m.onSample(0f, 0f, 10f, nowMs = 500L, thresholdG = 0.4f, gyroRadPerSec = 0.1f)
        assertTrue(r1 is TapImpulseMath.Result.FirstTapArmed)
        assertNull(m.pollFlush(650L))
        assertEquals(TapFeedbackType.SINGLE, m.pollFlush(820L))

        // Double tap -> flushes DOUBLE after window
        m.onSample(0f, 0f, 10f, nowMs = 1000L, thresholdG = 0.4f, gyroRadPerSec = 0.1f)
        m.onSample(0f, 0f, 10f, nowMs = 1200L, thresholdG = 0.4f, gyroRadPerSec = 0.1f)
        assertEquals(TapFeedbackType.DOUBLE, m.pollFlush(1550L))

        // Triple tap -> fires TRIPLE immediately on 3rd tap
        m.onSample(0f, 0f, 10f, nowMs = 2000L, thresholdG = 0.4f, gyroRadPerSec = 0.1f)
        m.onSample(0f, 0f, 10f, nowMs = 2190L, thresholdG = 0.4f, gyroRadPerSec = 0.1f)
        val (_, r3) = m.onSample(0f, 0f, 10f, nowMs = 2380L, thresholdG = 0.4f, gyroRadPerSec = 0.1f)
        assertEquals(TapImpulseMath.Result.Immediate(TapFeedbackType.TRIPLE), r3)
    }

    @Test
    fun volumeKeyControllerHandlesShortHoldAndChord() {
        val vc = VolumeKeyController()

        // Short Volume Up -> Back
        val d1 = vc.onKeyDown(VolumeKeyController.Key.UP, 100L, 0, true, false, true)
        assertTrue(d1.consume)
        val u1 = vc.onKeyUp(VolumeKeyController.Key.UP, true, false, true)
        assertEquals(VolumeKeyController.Action.BACK, u1.immediateAction)

        // Hold Volume Up -> Center Cursor (no short action on release)
        vc.onKeyDown(VolumeKeyController.Key.UP, 500L, 0, true, false, true)
        assertEquals(VolumeKeyController.Action.CENTER_CURSOR, vc.onHoldTimeout(VolumeKeyController.Key.UP, false))
        val uHold = vc.onKeyUp(VolumeKeyController.Key.UP, true, false, true)
        assertNull(uHold.immediateAction)

        // Short Volume Down -> Enter / Send
        vc.onKeyDown(VolumeKeyController.Key.DOWN, 1500L, 0, true, false, true)
        val uDown = vc.onKeyUp(VolumeKeyController.Key.DOWN, true, false, true)
        assertEquals(VolumeKeyController.Action.ENTER_OR_SEND, uDown.immediateAction)

        // Chord (Up + Down together) -> Toggle Pause
        vc.onKeyDown(VolumeKeyController.Key.UP, 2000L, 0, true, false, true)
        val chord = vc.onKeyDown(VolumeKeyController.Key.DOWN, 2080L, 0, true, false, true)
        assertEquals(VolumeKeyController.Action.TOGGLE_PAUSE, chord.immediateAction)
        vc.onKeyUp(VolumeKeyController.Key.UP, true, true, true)
        vc.onKeyUp(VolumeKeyController.Key.DOWN, true, true, true)

        // While paused, single Volume Down passes through to OS
        val pass = vc.onKeyDown(VolumeKeyController.Key.DOWN, 3000L, 0, true, true, true)
        assertTrue(!pass.consume)
    }
}
