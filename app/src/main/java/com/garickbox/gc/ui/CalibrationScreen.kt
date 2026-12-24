package com.garickbox.gc.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.gc.core.model.CalibrationPair
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.feature.mode2.GazeCalibrator

/**
 * 5-point calibration UI for Mode 2 (corners + center).
 * Records normalized observations and fits the least-squares model into DataStore.
 */
@Composable
fun CalibrationScreen(
    onSave: (GazeCalibrationModel) -> Unit,
    onCancel: () -> Unit,
) {
    val points = remember {
        listOf(
            0.12f to 0.14f,
            0.88f to 0.14f,
            0.50f to 0.50f,
            0.12f to 0.86f,
            0.88f to 0.86f,
        )
    }
    var index by remember { mutableIntStateOf(0) }
    val samples = remember { mutableStateListOf<CalibrationPair>() }

    val density = LocalDensity.current
    val cfg = LocalConfiguration.current
    val widthPx = with(density) { cfg.screenWidthDp.dp.toPx() }
    val heightPx = with(density) { cfg.screenHeightDp.dp.toPx() }
    val current = points[index.coerceAtMost(points.lastIndex)]

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF050811))
            .clickable {
                val tx = current.first * widthPx
                val ty = current.second * heightPx
                // Synthetic eye/head sample matching normalized point until live CV backend binds
                samples.add(
                    CalibrationPair(
                        sample = GazeSample(
                            irisX = current.first * 2f - 1f,
                            irisY = current.second * 2f - 1f,
                            headYaw = 0f,
                            headPitch = 0f,
                        ),
                        targetX = tx,
                        targetY = ty,
                    ),
                )
                if (index + 1 < points.size) {
                    index += 1
                } else {
                    val model = GazeCalibrator.fit(samples.toList())
                    if (model != null) onSave(model) else onCancel()
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(current.first * size.width, current.second * size.height)
            drawCircle(Color(0x4438BDF8), radius = 48f, center = center)
            drawCircle(Color(0xFF38BDF8), radius = 20f, center = center)
            drawCircle(Color.White, radius = 8f, center = center)
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .safeDrawingPadding()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Калибровка взгляда · Точка ${index + 1} / ${points.size}",
                color = Color.White,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Посмотри на синий круг и нажми на экран",
                color = Color(0xFF94A3B8),
                modifier = Modifier.padding(top = 6.dp, bottom = 14.dp),
            )
            OutlinedButton(onClick = onCancel) {
                Text("Отмена")
            }
        }
    }
}
