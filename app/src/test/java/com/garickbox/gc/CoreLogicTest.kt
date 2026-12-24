package com.garickbox.gc

import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.control.ModeRegistry
import com.garickbox.gc.core.control.OneEuroFilter
import com.garickbox.gc.core.model.CalibrationPair
import com.garickbox.gc.core.model.ControlCommand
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
    fun gazeCalibratorFitsFivePointsAccurately() {
        val pairs = listOf(
            CalibrationPair(GazeSample(-1f, -1f), 100f, 200f),
            CalibrationPair(GazeSample(1f, -1f), 900f, 200f),
            CalibrationPair(GazeSample(0f, 0f), 500f, 600f),
            CalibrationPair(GazeSample(-1f, 1f), 100f, 1000f),
            CalibrationPair(GazeSample(1f, 1f), 900f, 1000f),
        )
        val model = GazeCalibrator.fit(pairs)
        assertNotNull(model)
        val pred = model!!.map(GazeSample(0f, 0f))
        assertTrue("Center X error too high: ${pred.x}", abs(pred.x - 500f) < 5f)
        assertTrue("Center Y error too high: ${pred.y}", abs(pred.y - 600f) < 5f)
    }
}
