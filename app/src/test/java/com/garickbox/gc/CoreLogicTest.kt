package com.garickbox.gc

import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.control.ModeRegistry
import com.garickbox.gc.core.control.OneEuroFilter
import com.garickbox.gc.core.model.CalibrationPair
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.core.model.ModeConfig
import com.garickbox.gc.feature.mode2.GazeCalibrator
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    fun gazeCalibratorFits20PointsAndFlagsOutlier() {
        val grid = GazeCalibrator.defaultGrid20()
        assertEquals(20, grid.size)
        val pairs = grid.mapIndexed { idx, (nx, ny) ->
            val bad = if (idx == 7) 0.85f else 0f // Inject one bad reading
            CalibrationPair(
                sample = GazeSample(
                    irisX = nx * 2f - 1f + bad,
                    irisY = ny * 2f - 1f,
                    headYaw = 0f,
                    headPitch = 0f,
                ),
                targetX = nx * 1080f,
                targetY = ny * 2400f,
                normX = nx,
                normY = ny,
            )
        }
        val report = GazeCalibrator.fitAndEvaluate(pairs)
        assertNotNull(report)
        assertTrue("Outlier index 7 should be flagged: ${report!!.flaggedIndices}", 7 in report.flaggedIndices)
        val serialized = report.model.serialize()
        val restored = GazeCalibrationModel.deserialize(serialized)
        assertNotNull(restored)
        assertEquals(20, restored!!.pointCount)
    }

    @Test
    fun medianSampleRejectsBlinkSpike() {
        val samples = listOf(
            GazeSample(0.10f, 0.20f),
            GazeSample(0.11f, 0.21f),
            GazeSample(0.95f, 0.99f), // single spike
            GazeSample(0.09f, 0.19f),
            GazeSample(0.10f, 0.20f),
        )
        val m = GazeCalibrator.medianSample(samples)!!
        assertTrue(abs(m.irisX - 0.10f) < 0.02f)
        assertTrue(abs(m.irisY - 0.20f) < 0.02f)
    }
}
