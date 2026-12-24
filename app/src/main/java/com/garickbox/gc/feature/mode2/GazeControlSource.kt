package com.garickbox.gc.feature.mode2

import android.content.Context
import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.data.GcPreferences
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.core.model.ModeConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * Pluggable on-device CV backend for Mode 2.
 * To connect MediaPipe Face Landmarker:
 *  1. Uncomment `com.google.mediapipe:tasks-vision` in app/build.gradle.kts
 *  2. Place `face_landmarker.task` into app/src/main/assets/
 *  3. Implement this interface using CameraX ImageAnalysis + FaceLandmarker (LIVE_STREAM mode)
 *     computing iris offset (landmarks 468/473) + head pose (yaw/pitch from nose/eyes/ears).
 */
interface GazeTrackerBackend {
    fun start(onSample: (GazeSample) -> Unit)
    fun stop()
}

/**
 * Mode 2 (Gaze / Head-tracking) controller.
 * Releases camera immediately on stop() so Mode 1 never keeps camera open.
 */
class GazeControlSource(
    private val context: Context,
    private val preferences: GcPreferences,
    private val backend: GazeTrackerBackend? = null,
) : ControlSource {

    override val id: String = "mode2_gaze"
    override val title: String = "Режим 2 · Взгляд (Gaze)"
    override val description: String = "On-device трекинг взгляда и позы головы, dwell-клик и калибровка 5–9 точек."
    override val requiresCamera: Boolean = true

    private var job: Job? = null
    private var config = ModeConfig()
    private var calibration: GazeCalibrationModel? = null
    private var sink: ((ControlCommand) -> Unit)? = null

    private var dwellAnchor: CursorPoint? = null
    private var dwellStartMs: Long = 0L
    private var dwellFired = false
    private var blinkStartedMs: Long = 0L

    override fun start(scope: CoroutineScope, config: ModeConfig, sink: (ControlCommand) -> Unit) {
        this.config = config
        this.sink = sink
        job?.cancel()
        job = scope.launch {
            calibration = preferences.calibrationFlow.firstOrNull()
            val tracker = backend
            if (tracker != null) {
                tracker.start { sample -> processSample(sample) }
            } else {
                // Safe heartbeat preview loop until MediaPipe Face Landmarker backend is attached
                while (isActive) {
                    delay(1000L)
                }
            }
        }
    }

    override fun updateConfig(config: ModeConfig) {
        this.config = config
    }

    override fun stop() {
        backend?.stop()
        job?.cancel()
        job = null
        sink?.invoke(ControlCommand.DwellProgress(0f))
        sink = null
        dwellAnchor = null
        dwellFired = false
        blinkStartedMs = 0L
    }

    private fun processSample(sample: GazeSample) {
        val dm = context.resources.displayMetrics
        val point = calibration?.map(sample) ?: CursorPoint(
            x = ((sample.irisX + 1f) * 0.5f) * dm.widthPixels,
            y = ((sample.irisY + 1f) * 0.5f) * dm.heightPixels,
        )
        sink?.invoke(ControlCommand.MoveTo(point.x, point.y))

        val now = System.currentTimeMillis()
        // Optional blink trigger (requires both eyes closed 220..900ms)
        if (config.blinkClickEnabled) {
            if (sample.leftEyeClosed && sample.rightEyeClosed) {
                if (blinkStartedMs == 0L) blinkStartedMs = now
            } else if (blinkStartedMs != 0L) {
                val dur = now - blinkStartedMs
                blinkStartedMs = 0L
                if (dur in 220L..900L) {
                    sink?.invoke(ControlCommand.Click)
                    return
                }
            }
        }

        // Dwell-click logic with radial progress feedback
        val radiusPx = 42f * dm.density
        val anchor = dwellAnchor
        if (anchor == null || hypot(point.x - anchor.x, point.y - anchor.y) > radiusPx) {
            dwellAnchor = point
            dwellStartMs = now
            dwellFired = false
            sink?.invoke(ControlCommand.DwellProgress(0f))
            return
        }

        if (!dwellFired) {
            val progress = ((now - dwellStartMs).toFloat() / config.dwellClickMs.coerceAtLeast(600L)).coerceIn(0f, 1f)
            sink?.invoke(ControlCommand.DwellProgress(progress))
            if (progress >= 1f) {
                dwellFired = true
                sink?.invoke(ControlCommand.Click)
                sink?.invoke(ControlCommand.DwellProgress(0f))
            }
        }
    }
}
