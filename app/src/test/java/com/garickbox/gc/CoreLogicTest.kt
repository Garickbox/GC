package com.garickbox.gc

import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.control.ModeRegistry
import com.garickbox.gc.core.control.OneEuroFilter
import com.garickbox.gc.core.model.CalibrationPair
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.FaceProfile
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.core.model.ModeConfig
import com.garickbox.gc.core.model.SnapRect
import com.garickbox.gc.feature.mode2.GazeCalibrator
import com.garickbox.gc.feature.mode2.ImplicitCalibrator
import com.garickbox.gc.feature.mode2.NoseJoystick
import com.garickbox.gc.feature.mode4.GyroMouseMath
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CoreLogicTest {

    @Test
    fun oneEuroFilterSmoothsJitterAndTracksStep() {
        val f = OneEuroFilter(minCutoff = 1.2, beta = 0.04)
        val baseT = 1_000_000_000L
        val a = f.filter(100.0, baseT)
        val b = f.filter(110.0, baseT + 16_000_000L)
        assertEquals(100.0, a, 0.001)
        assertTrue("Filtered step should move smoothly toward target: $b", b > 100.0 && b < 110.0)
    }

    @Test
    fun modeRegistryRegistersAndResolvesSources() {
        val reg = ModeRegistry()
        val dummy = object : ControlSource {
            override val id = "test_mode"
            override val title = "Test"
            override val description = "Desc"
            override fun start(scope: CoroutineScope, config: ModeConfig, sink: (ControlCommand) -> Unit) = Unit
            override fun stop() = Unit
        }
        reg.register(dummy)
        assertEquals(1, reg.all().size)
        assertEquals(dummy, reg.get("test_mode"))
        assertEquals(dummy, reg.default())
    }

    @Test
    fun gazeCalibratorFitsLinearModelFlagsOutlierAndBuildsFaceProfile() {
        val grid = GazeCalibrator.defaultGrid20()
        assertEquals(20, grid.size)
        val pairs = grid.mapIndexed { idx, (nx, ny) ->
            val bad = if (idx == 7) 0.90f else 0f
            CalibrationPair(
                sample = GazeSample(
                    irisX = nx * 2f - 1f + bad,
                    irisY = ny * 2f - 1f,
                    headYaw = 0f,
                    headPitch = 0f,
                    eyeSpan = 0.25f,
                ),
                targetX = nx * 1080f,
                targetY = ny * 2400f,
                normX = nx,
                normY = ny,
            )
        }
        val report = GazeCalibrator.fitAndEvaluate(pairs)
        assertNotNull(report)
        assertEquals(5, report!!.model.weightsX.size)
        assertTrue("Outlier index 7 should be flagged: ${report.flaggedIndices}", 7 in report.flaggedIndices)
        val restored = GazeCalibrationModel.deserialize(report.model.serialize())
        assertNotNull(restored)
        assertEquals(20, restored!!.pointCount)

        val profile = GazeCalibrator.buildFaceProfile(pairs)
        assertNotNull(profile)
        val pRestored = FaceProfile.deserialize(profile!!.serialize())
        assertNotNull(pRestored)
        assertEquals(0.25f, pRestored!!.baseEyeSpan, 0.001f)
    }

    @Test
    fun backwardCompatibilityDeserializesLegacy8WeightModel() {
        val legacy = "12;42.5;500,100,0,0,0,0,0,0;900,0,100,0,0,0,0,0"
        val m = GazeCalibrationModel.deserialize(legacy)
        assertNotNull(m)
        assertEquals(8, m!!.weightsX.size)
        val pt = m.map(GazeSample(1f, 2f))
        assertEquals(600f, pt.x, 0.1f)
        assertEquals(1100f, pt.y, 0.1f)
    }

    @Test
    fun trimmedMedianRejectsBlinkSpikes() {
        val samples = listOf(
            GazeSample(0.10f, 0.20f),
            GazeSample(0.11f, 0.21f),
            GazeSample(0.95f, 0.99f),
            GazeSample(-0.80f, 0.90f),
            GazeSample(0.09f, 0.19f),
            GazeSample(0.10f, 0.20f),
            GazeSample(0.10f, 0.20f),
            GazeSample(0.11f, 0.20f),
        )
        val m = GazeCalibrator.trimmedMedianSample(samples)!!
        assertTrue(abs(m.irisX - 0.10f) < 0.02f)
        assertTrue(abs(m.irisY - 0.20f) < 0.02f)
    }

    @Test
    fun implicitCalibratorNudgesDriftGentlyAndClamps() {
        val ic = ImplicitCalibrator()
        val target = SnapRect(400, 900, 600, 1000) // center (500, 950)
        // First 5 hits should not nudge yet
        repeat(5) {
            assertNull(ic.recordSnappedClick(com.garickbox.gc.core.model.CursorPoint(450f, 950f), target))
        }
        // 6th consistent hit (+50 px drift right) should nudge biasX by +10 px (20%)
        val updated = ic.recordSnappedClick(com.garickbox.gc.core.model.CursorPoint(450f, 950f), target)
        assertNotNull(updated)
        assertEquals(10f, updated!!.first, 0.5f)
        assertEquals(0f, updated.second, 0.5f)
        ic.reset()
        assertEquals(0f, ic.biasX, 0.001f)
    }

    @Test
    fun noseJoystickDeadzoneHoldsStillAndTiltMovesSmoothly() {
        val nj = NoseJoystick()
        val t0 = 1_000_000_000L
        // First call auto-zeros neutral angle -> 0 movement
        val init = nj.update(0f, 0f, t0, deadzoneDeg = 4f, speedMultiplierX = 1f, speedMultiplierY = 1.5f, downBoost = 1.65f, invertX = true, invertY = false, screenWidthPx = 1080f)
        assertEquals(0f, init.first, 0.001f)
        assertEquals(0f, init.second, 0.001f)

        // Small jitter inside deadzone (1.5 degrees) -> still 0 movement!
        val tiny = nj.update(0.025f, 0.01f, t0 + 40_000_000L, deadzoneDeg = 4f, speedMultiplierX = 1f, speedMultiplierY = 1.5f, downBoost = 1.65f, invertX = true, invertY = false, screenWidthPx = 1080f)
        assertEquals(0f, tiny.first, 0.001f)
        assertEquals(0f, tiny.second, 0.001f)

        // Hand-shake canceled by matching phoneDeltaYaw/Pitch -> 0 movement!
        val shaken = nj.update(0.18f, -0.15f, t0 + 80_000_000L, deadzoneDeg = 4f, speedMultiplierX = 1f, speedMultiplierY = 1.5f, downBoost = 1.65f, invertX = true, invertY = false, screenWidthPx = 1080f, phoneDeltaYawRad = 0.18f, phoneDeltaPitchRad = -0.15f)
        assertEquals(0f, shaken.first, 0.001f)
        assertEquals(0f, shaken.second, 0.001f)

        // Downward tilt should move faster than equal upward tilt due to downBoost
        nj.recenter(0f, 0f)
        var t = t0 + 120_000_000L
        var downMove = 0f
        repeat(6) {
            downMove = nj.update(0f, 0.16f, t, deadzoneDeg = 3.5f, speedMultiplierX = 1f, speedMultiplierY = 1.5f, downBoost = 1.8f, invertX = true, invertY = false, screenWidthPx = 1080f).second
            t += 40_000_000L
        }
        nj.recenter(0f, 0f)
        var upMove = 0f
        repeat(6) {
            upMove = nj.update(0f, -0.16f, t, deadzoneDeg = 3.5f, speedMultiplierX = 1f, speedMultiplierY = 1.5f, downBoost = 1.8f, invertX = true, invertY = false, screenWidthPx = 1080f).second
            t += 40_000_000L
        }
        assertTrue("Downward boost should exceed upward magnitude: down=$downMove up=$upMove", downMove > abs(upMove) * 1.4f)
    }

    @Test
    fun gyroMouseMathCancelsRestDriftAndRespondsSmoothly() {
        val gm = GyroMouseMath()
        var t = 1_000_000_000L
        // Resting sensor noise below deadzone produces zero movement
        repeat(10) {
            val d = gm.update(0.015f, -0.01f, t, sensitivity = 1.2f, deadzoneDegPerSec = 1.8f, invertX = false, invertY = false, screenWidthPx = 1080f)
            assertEquals(0f, d.first, 0.001f)
            assertEquals(0f, d.second, 0.001f)
            t += 20_000_000L
        }
        // Smooth right turn (negative Y rate) -> cursor glides right (+X)
        var moveX = 0f
        repeat(6) {
            moveX = gm.update(-0.6f, 0f, t, sensitivity = 1.2f, deadzoneDegPerSec = 1.8f, invertX = false, invertY = false, screenWidthPx = 1080f).first
            t += 20_000_000L
        }
        assertTrue("Expected positive X move from gyro turn, got $moveX", moveX > 5f)
    }
}
