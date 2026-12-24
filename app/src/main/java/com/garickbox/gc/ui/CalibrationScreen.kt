package com.garickbox.gc.ui

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.garickbox.gc.core.model.CalibrationPair
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.core.model.GazeTrackerState
import com.garickbox.gc.feature.mode2.CalibrationFitReport
import com.garickbox.gc.feature.mode2.GazeCalibrator
import com.garickbox.gc.feature.mode2.MediaPipeGazeTracker
import kotlinx.coroutines.delay

private enum class CalPhase { COLLECTING, REVIEW }

/**
 * 20-point adaptive eye calibration with automatic 2-second lock-on per point.
 * - Waits until camera sees an open eye (no tap required!)
 * - Warm-up first 600 ms ignored, last 1400 ms median-averaged (blinks skipped)
 * - Flags outlier/disputed points after fit so the user can recalibrate only weak points
 */
@Composable
fun CalibrationScreen(
    onSave: (GazeCalibrationModel) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    val tracker = remember { MediaPipeGazeTracker.shared(context) }
    val status by tracker.status.collectAsState()

    val grid = remember { GazeCalibrator.defaultGrid20() }
    val screenSize = remember { readRealScreenSize(context) }
    val widthPx = screenSize.first.toFloat()
    val heightPx = screenSize.second.toFloat()

    // Stores the latest recorded CalibrationPair per grid index (0..19)
    val pairs = remember {
        mutableStateListOf<CalibrationPair?>().apply {
            repeat(grid.size) { add(null) }
        }
    }

    var phase by remember { mutableStateOf(CalPhase.COLLECTING) }
    var queue by remember { mutableStateOf((grid.indices).toList()) }
    var queuePos by remember { mutableIntStateOf(0) }
    var lockProgress by remember { mutableFloatStateOf(0f) }
    var isEyeLocked by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<CalibrationFitReport?>(null) }

    val frameBuffer = remember { mutableListOf<GazeSample>() }
    val recentSample = remember { mutableStateOf<GazeSample?>(null) }

    DisposableEffect(Unit) {
        val prevKeepOn = view.keepScreenOn
        view.keepScreenOn = true
        tracker.acquire("calibration_screen") { sample ->
            recentSample.value = sample
        }
        onDispose {
            tracker.release("calibration_screen")
            view.keepScreenOn = prevKeepOn
        }
    }

    // Automatic 2.0-second lock-on loop for the active calibration target
    LaunchedEffect(phase, queue, queuePos) {
        if (phase != CalPhase.COLLECTING) return@LaunchedEffect
        val targetIdx = queue.getOrNull(queuePos) ?: run {
            val valid = pairs.filterNotNull()
            report = GazeCalibrator.fitAndEvaluate(valid)
            phase = CalPhase.REVIEW
            return@LaunchedEffect
        }

        frameBuffer.clear()
        lockProgress = 0f
        isEyeLocked = false
        var accumulatedMs = 0L
        val totalMs = 2000L
        val warmUpMs = 600L
        val stepMs = 50L
        var lastSeenNs = 0L

        // Short pause between jumps so eyes arrive comfortably
        delay(220L)

        while (accumulatedMs < totalMs) {
            delay(stepMs)
            val s = recentSample.value
            val isFresh = s != null && (System.nanoTime() - s.timestampNs) < 350_000_000L
            val eyesOpen = isFresh && s != null && s.leftBlinkScore < 0.45f && s.rightBlinkScore < 0.45f
            if (isFresh && eyesOpen && s != null) {
                isEyeLocked = true
                accumulatedMs += stepMs
                if (accumulatedMs >= warmUpMs && s.timestampNs != lastSeenNs) {
                    lastSeenNs = s.timestampNs
                    frameBuffer.add(s)
                }
                lockProgress = (accumulatedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
            } else {
                isEyeLocked = false
                // Decay gently instead of resetting to zero on a quick blink
                accumulatedMs = (accumulatedMs - 25L).coerceAtLeast(0L)
                lockProgress = (accumulatedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
            }
        }

        val median = GazeCalibrator.medianSample(frameBuffer) ?: recentSample.value
        if (median != null) {
            val pt = grid[targetIdx]
            pairs[targetIdx] = CalibrationPair(
                sample = median,
                targetX = pt.first * widthPx,
                targetY = pt.second * heightPx,
                normX = pt.first,
                normY = pt.second,
            )
            runCatching { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        }

        if (queuePos + 1 < queue.size) {
            queuePos += 1
        } else {
            val valid = pairs.filterNotNull()
            report = GazeCalibrator.fitAndEvaluate(valid)
            phase = CalPhase.REVIEW
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF050811)),
    ) {
        if (phase == CalPhase.COLLECTING) {
            val activeIdx = queue.getOrNull(queuePos) ?: 0
            val currentPt = grid[activeIdx]

            Canvas(modifier = Modifier.fillMaxSize()) {
                // Draw subtle ghost dots showing progress across all 20 positions
                grid.forEachIndexed { idx, pt ->
                    val cx = pt.first * size.width
                    val cy = pt.second * size.height
                    val done = pairs[idx] != null && idx != activeIdx
                    val c = if (done) Color(0x5534D399) else Color(0x2694A3B8)
                    drawCircle(color = c, radius = if (done) 8f else 5f, center = Offset(cx, cy))
                }

                // Active target dot + 2-second lock-on progress ring
                val center = Offset(currentPt.first * size.width, currentPt.second * size.height)
                val ringRadius = 56f
                val ringColor = if (isEyeLocked) Color(0xFF34D399) else Color(0xFFFBBF24)
                drawCircle(Color(0x2238BDF8), radius = ringRadius + 10f, center = center)
                drawCircle(Color(0x33334155), radius = ringRadius, center = center, style = Stroke(width = 7f))
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = lockProgress * 360f,
                    useCenter = false,
                    topLeft = Offset(center.x - ringRadius, center.y - ringRadius),
                    size = Size(ringRadius * 2f, ringRadius * 2f),
                    style = Stroke(width = 9f, cap = StrokeCap.Round),
                )
                drawCircle(if (isEyeLocked) Color(0xFF38BDF8) else Color(0xFFFBBF24), radius = 18f, center = center)
                drawCircle(Color.White, radius = 6f, center = center)
            }

            // Compact top/center HUD card inside safe area
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .safeDrawingPadding()
                    .padding(20.dp)
                    .background(Color(0xB8090D16), RoundedCornerShape(16.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val passLabel = if (queue.size < grid.size) "Докалибровка спорных" else "Калибровка"
                Text(
                    text = "$passLabel · ${queuePos + 1} / ${queue.size}",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                )
                Spacer(modifier = Modifier.height(4.dp))
                val hintText = when {
                    status.state == GazeTrackerState.ERROR -> status.message
                    !isEyeLocked -> "Смотри на точку — жду захват глаз камерой…"
                    else -> "Держи взгляд! Фиксация: ${(lockProgress * 100).toInt()}%"
                }
                Text(
                    text = hintText,
                    color = if (status.state == GazeTrackerState.ERROR) Color(0xFFF87171)
                    else if (isEyeLocked) Color(0xFF6EE7B7)
                    else Color(0xFFFCD34D),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(onClick = onCancel) {
                    Text("Отмена")
                }
            }
        } else {
            // REVIEW & DISPUTED-POINT RECALIBRATION SCREEN
            val r = report
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (r != null) {
                    grid.forEachIndexed { idx, pt ->
                        val cx = pt.first * size.width
                        val cy = pt.second * size.height
                        val flagged = idx in r.flaggedIndices
                        val color = if (flagged) Color(0xFFF97316) else Color(0xFF34D399)
                        drawCircle(color.copy(alpha = 0.25f), radius = if (flagged) 38f else 20f, center = Offset(cx, cy))
                        drawCircle(color, radius = if (flagged) 14f else 9f, center = Offset(cx, cy))
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xEC0F172A)),
                modifier = Modifier
                    .align(Alignment.Center)
                    .safeDrawingPadding()
                    .padding(20.dp)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (r == null) {
                        Text("Недостаточно чистых данных", color = Color(0xFFF87171), fontWeight = FontWeight.Bold)
                        Text(
                            "Проверь освещение и положение лица перед фронтальной камерой.",
                            color = Color(0xFFCBD5E1),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                        )
                        Button(onClick = {
                            for (i in pairs.indices) pairs[i] = null
                            queue = (grid.indices).toList()
                            queuePos = 0
                            phase = CalPhase.COLLECTING
                        }) {
                            Text("Повторить (20 точек)")
                        }
                        OutlinedButton(onClick = onCancel) { Text("Отмена") }
                    } else {
                        val flaggedCount = r.flaggedIndices.size
                        Text(
                            text = if (flaggedCount == 0) "Отличная калибровка!" else "Найдено спорных точек: $flaggedCount",
                            color = if (flaggedCount == 0) Color(0xFF34D399) else Color(0xFFFB923C),
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp,
                        )
                        Text(
                            text = "20 точек · средняя ошибка ~${r.avgErrorPx.toInt()} px · медиана ~${r.medianErrorPx.toInt()} px\n" +
                                "Зелёные — точные, оранжевые — стоит переснять.",
                            color = Color(0xFFCBD5E1),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                        )

                        if (flaggedCount > 0) {
                            Button(
                                onClick = {
                                    queue = r.flaggedIndices
                                    queuePos = 0
                                    phase = CalPhase.COLLECTING
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFF97316),
                                    contentColor = Color(0xFF04101E),
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Перекалибровать спорные ($flaggedCount)", fontWeight = FontWeight.Bold)
                            }
                        }

                        Button(
                            onClick = { onSave(r.model) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF38BDF8),
                                contentColor = Color(0xFF04101E),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Сохранить калибровку", fontWeight = FontWeight.Bold)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    for (i in pairs.indices) pairs[i] = null
                                    queue = (grid.indices).toList()
                                    queuePos = 0
                                    phase = CalPhase.COLLECTING
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Заново (20)", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = onCancel,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Отмена", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun readRealScreenSize(context: Context): Pair<Int, Int> {
    return runCatching {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }.getOrElse {
        val dm = context.resources.displayMetrics
        dm.widthPixels.coerceAtLeast(720) to dm.heightPixels.coerceAtLeast(1280)
    }
}
