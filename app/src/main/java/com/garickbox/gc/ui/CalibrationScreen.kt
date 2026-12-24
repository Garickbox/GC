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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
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
import com.garickbox.gc.core.model.FaceProfile
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.GazeSample
import com.garickbox.gc.core.model.GazeTrackerState
import com.garickbox.gc.feature.mode2.CalibrationFitReport
import com.garickbox.gc.feature.mode2.GazeCalibrator
import com.garickbox.gc.feature.mode2.MediaPipeGazeTracker
import kotlinx.coroutines.delay

private enum class CalPhase { COLLECTING, REVIEW }

private const val HOLD_TO_LOCK_MS = 2000L
private const val TICK_MS = 50L
private const val LIVE_MODEL_MIN_POINTS = 5

@Composable
fun CalibrationScreen(
    onSave: (GazeCalibrationModel, FaceProfile?) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    val tracker = remember { MediaPipeGazeTracker.shared(context) }
    val status by tracker.status.collectAsState()
    val latestSample by tracker.latestSample.collectAsState()

    val screenDims = remember(context) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width().toFloat() to b.height().toFloat()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        }
    }
    val screenW = screenDims.first.coerceAtLeast(720f)
    val screenH = screenDims.second.coerceAtLeast(1280f)

    val grid = remember { GazeCalibrator.defaultGrid20() }
    val pairs = remember { mutableStateListOf<CalibrationPair>() }
    val queue = remember { mutableStateListOf<Int>() }
    var queuePos by remember { mutableIntStateOf(0) }
    var phase by remember { mutableStateOf(CalPhase.COLLECTING) }
    var report by remember { mutableStateOf<CalibrationFitReport?>(null) }
    var liveModel by remember { mutableStateOf<GazeCalibrationModel?>(null) }
    var liveTestEnabled by remember { mutableStateOf(false) }

    var holdProgress by remember { mutableFloatStateOf(0f) }
    var lockArmed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        queue.clear()
        queue.addAll(grid.indices)
        queuePos = 0
    }

    DisposableEffect(Unit) {
        tracker.acquire("calibration_screen") { }
        onDispose { tracker.release("calibration_screen") }
    }

    val activeIdx = queue.getOrNull(queuePos)
    val activePoint = activeIdx?.let { grid[it] }

    // Stability-gated auto-capture loop: holds 2.0s once eyes are open & steady
    LaunchedEffect(phase, activeIdx, queuePos) {
        if (phase != CalPhase.COLLECTING || activeIdx == null) return@LaunchedEffect
        holdProgress = 0f
        lockArmed = false
        var lockedMs = 0L
        val buffer = ArrayList<GazeSample>(60)

        while (lockedMs < HOLD_TO_LOCK_MS) {
            val s = tracker.latestSample.value
            val st = tracker.status.value
            val eyesOpen = s != null &&
                st.state == GazeTrackerState.TRACKING &&
                s.leftBlinkScore < 0.42f &&
                s.rightBlinkScore < 0.42f
            val stableEnough = st.stability >= 0.30f || lockedMs < 500L

            if (eyesOpen && stableEnough && s != null) {
                lockArmed = true
                lockedMs += TICK_MS
                buffer.add(s)
                if (buffer.size > 48) buffer.removeAt(0)
                holdProgress = (lockedMs.toFloat() / HOLD_TO_LOCK_MS).coerceIn(0f, 1f)
            } else if (!eyesOpen) {
                lockedMs = (lockedMs - TICK_MS * 2).coerceAtLeast(0L)
                holdProgress = (lockedMs.toFloat() / HOLD_TO_LOCK_MS).coerceIn(0f, 1f)
                lockArmed = false
            }
            delay(TICK_MS)
        }

        val med = GazeCalibrator.trimmedMedianSample(buffer) ?: tracker.latestSample.value
        if (med != null) {
            val (nx, ny) = grid[activeIdx]
            val newPair = CalibrationPair(
                sample = med,
                targetX = nx * screenW,
                targetY = ny * screenH,
                normX = nx,
                normY = ny,
            )
            val existingPos = pairs.indexOfFirst { it.normX == nx && it.normY == ny }
            if (existingPos >= 0) {
                pairs[existingPos] = newPair
            } else {
                pairs.add(newPair)
            }
            runCatching { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
            // Refit live online cursor immediately after >= 5 collected points
            if (pairs.size >= LIVE_MODEL_MIN_POINTS) {
                liveModel = GazeCalibrator.fit(pairs.toList(), lambda = 0.08)
            }
        }

        if (queuePos + 1 < queue.size) {
            queuePos += 1
        } else {
            val fit = GazeCalibrator.fitAndEvaluate(pairs.toList(), lambda = 0.08, minPoints = 8)
            report = fit
            liveModel = fit?.model ?: liveModel
            liveTestEnabled = false
            phase = CalPhase.REVIEW
        }
    }

    // Distance label based on inter-ocular outer span
    val distanceInfo = remember(status.eyeSpan) {
        when {
            status.eyeSpan <= 0.01f -> "—" to Color(0xFF94A3B8)
            status.eyeSpan < 0.16f -> "Далеко" to Color(0xFFFBBF24)
            status.eyeSpan > 0.36f -> "Близко" to Color(0xFFFBBF24)
            else -> "Норма" to Color(0xFF34D399)
        }
    }

    val livePredNorm = remember(latestSample, liveModel) {
        val m = liveModel
        val s = latestSample
        if (m != null && s != null && status.state == GazeTrackerState.TRACKING) {
            val pt = m.map(s)
            Offset(
                (pt.x / screenW).coerceIn(0.02f, 0.98f),
                (pt.y / screenH).coerceIn(0.02f, 0.98f),
            )
        } else {
            null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF050A14)),
    ) {
        val viewW = view.width.toFloat().coerceAtLeast(1f)
        val viewH = view.height.toFloat().coerceAtLeast(1f)

        // Full-screen target dots, live online gaze cursor & review error arrow vectors
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            if (phase == CalPhase.COLLECTING && activePoint != null) {
                // Completed dots in muted emerald
                for (p in pairs) {
                    drawCircle(
                        color = Color(0x5534D399),
                        radius = 8.dp.toPx(),
                        center = Offset(p.normX * w, p.normY * h),
                    )
                }

                val targetCx = activePoint.first * w
                val targetCy = activePoint.second * h

                // Live online gaze prediction crosshair + dashed error line (after >= 5 points)
                if (livePredNorm != null) {
                    val gx = livePredNorm.x * w
                    val gy = livePredNorm.y * h
                    drawLine(
                        color = Color(0x9938BDF8),
                        start = Offset(targetCx, targetCy),
                        end = Offset(gx, gy),
                        strokeWidth = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                    )
                    val cr = 12.dp.toPx()
                    drawCircle(
                        color = Color(0x6638BDF8),
                        radius = cr,
                        center = Offset(gx, gy),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    drawLine(Color(0xCC7DD3FC), Offset(gx - cr - 5f, gy), Offset(gx + cr + 5f, gy), 1.5.dp.toPx())
                    drawLine(Color(0xCC7DD3FC), Offset(gx, gy - cr - 5f), Offset(gx, gy + cr + 5f), 1.5.dp.toPx())
                }

                // Active target dot + lock-on progress ring
                val dotColor = if (lockArmed) Color(0xFF34D399) else Color(0xFFFBBF24)
                val ringRadius = 30.dp.toPx()
                drawCircle(
                    color = dotColor.copy(alpha = 0.22f),
                    radius = ringRadius,
                    center = Offset(targetCx, targetCy),
                )
                drawArc(
                    color = dotColor,
                    startAngle = -90f,
                    sweepAngle = holdProgress * 360f,
                    useCenter = false,
                    topLeft = Offset(targetCx - ringRadius, targetCy - ringRadius),
                    size = Size(ringRadius * 2, ringRadius * 2),
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
                )
                drawCircle(
                    color = Color.White,
                    radius = 9.dp.toPx(),
                    center = Offset(targetCx, targetCy),
                )
                drawCircle(
                    color = dotColor,
                    radius = 4.dp.toPx(),
                    center = Offset(targetCx, targetCy),
                )
            } else if (phase == CalPhase.REVIEW) {
                val rep = report
                pairs.forEachIndexed { idx, p ->
                    val tx = p.normX * w
                    val ty = p.normY * h
                    val flagged = rep?.flaggedIndices?.contains(idx) == true
                    val color = if (flagged) Color(0xFFF43F5E) else Color(0xFF34D399)
                    // Error arrow vector from target -> predicted
                    rep?.predictedPoints?.getOrNull(idx)?.let { pred ->
                        val px = (pred.x / screenW).coerceIn(0.01f, 0.99f) * w
                        val py = (pred.y / screenH).coerceIn(0.01f, 0.99f) * h
                        drawLine(
                            color = color.copy(alpha = 0.72f),
                            start = Offset(tx, ty),
                            end = Offset(px, py),
                            strokeWidth = if (flagged) 3.dp.toPx() else 1.8.dp.toPx(),
                        )
                        drawCircle(
                            color = color.copy(alpha = 0.55f),
                            radius = 4.dp.toPx(),
                            center = Offset(px, py),
                        )
                    }
                    drawCircle(
                        color = color,
                        radius = if (flagged) 13.dp.toPx() else 8.dp.toPx(),
                        center = Offset(tx, ty),
                    )
                    if (flagged) {
                        drawCircle(
                            color = Color.White,
                            radius = 5.dp.toPx(),
                            center = Offset(tx, ty),
                        )
                    }
                }

                // Optional free-roam Live Test cursor before saving
                if (liveTestEnabled && livePredNorm != null && viewW > 0f && viewH > 0f) {
                    val lx = livePredNorm.x * w
                    val ly = livePredNorm.y * h
                    drawCircle(Color(0x5538BDF8), 22.dp.toPx(), Offset(lx, ly))
                    drawCircle(Color(0xFF38BDF8), 22.dp.toPx(), Offset(lx, ly), style = Stroke(3.dp.toPx()))
                    drawCircle(Color.White, 5.dp.toPx(), Offset(lx, ly))
                }
            }
        }

        // Top compact telemetry & live schematic diagram of BOTH eyes
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .safeDrawingPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .background(Color(0xCC0F172A), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EyeSchematicDiagram(
                    sample = latestSample,
                    isTracking = status.state == GazeTrackerState.TRACKING,
                    modifier = Modifier
                        .height(48.dp)
                        .weight(1f),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (phase == CalPhase.COLLECTING) {
                            "Точка ${queuePos + 1} / ${queue.size}"
                        } else {
                            "Проверка точности"
                        },
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                    )
                    Text(
                        text = "Дистанция: ${distanceInfo.first}",
                        color = distanceInfo.second,
                        fontSize = 11.sp,
                    )
                    Text(
                        text = "Стабильность: ${(status.stability * 100).toInt()}% · Зум: ${"%.1f".format(status.zoomFactor)}×",
                        color = if (status.stability >= 0.5f) Color(0xFF34D399) else Color(0xFFFBBF24),
                        fontSize = 11.sp,
                    )
                    Text(
                        text = "Шум: глаз ±${"%.2f".format(status.eyeNoiseNorm)} · гол. ±${"%.1f".format(status.headNoiseDeg)}°",
                        color = Color(0xFF94A3B8),
                        fontSize = 10.sp,
                    )
                }
            }

            if (phase == CalPhase.COLLECTING) {
                Text(
                    text = when {
                        status.state == GazeTrackerState.ERROR -> status.message
                        status.state != GazeTrackerState.TRACKING -> "Смотри в камеру — ищу глаза…"
                        !lockArmed -> "Зафиксируй взгляд на светящейся точке"
                        pairs.size >= LIVE_MODEL_MIN_POINTS -> "Голубой прицел — онлайн-фокус. Держи 2 сек…"
                        else -> "Отлично! Держи взгляд 2 сек…"
                    },
                    color = Color(0xFFCBD5E1),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .background(Color(0xAA0F172A), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        // Bottom review panel
        if (phase == CalPhase.REVIEW) {
            val rep = report
            val flaggedCount = rep?.flaggedIndices?.size ?: 0
            Card(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(20.dp)
                    .fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xEB0F172A)),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Калибровка (${pairs.size} точек)",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                    )
                    if (rep != null) {
                        Text(
                            text = "Ср. ошибка: ${rep.avgErrorPx.toInt()} px · Медиана: ${rep.medianErrorPx.toInt()} px",
                            color = Color(0xFF7DD3FC),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        )
                        Text(
                            text = if (flaggedCount > 0) {
                                "Стрелки показывают сдвиг (цель → прогноз). Красных спорных точек: $flaggedCount."
                            } else {
                                "Отлично! Все точки легли ровно, спорных выбросов нет."
                            },
                            color = Color(0xFFCBD5E1),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        Text(
                            text = "Недостаточно чистых данных. Попробуй при лучшем свете.",
                            color = Color(0xFFFCA5A5),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { liveTestEnabled = !liveTestEnabled },
                        ) {
                            Text(if (liveTestEnabled) "Скрыть тест" else "Живой тест")
                        }
                        if (rep != null) {
                            Button(
                                onClick = {
                                    val profile = GazeCalibrator.buildFaceProfile(pairs.toList())
                                    onSave(rep.model, profile)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                            ) {
                                Text("Сохранить", color = Color(0xFF052E16), fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (flaggedCount > 0) {
                            Button(
                                onClick = {
                                    queue.clear()
                                    queue.addAll(rep!!.flaggedIndices)
                                    queuePos = 0
                                    liveTestEnabled = false
                                    phase = CalPhase.COLLECTING
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B)),
                            ) {
                                Text(
                                    "Перекалибровать ($flaggedCount)",
                                    color = Color(0xFF0F172A),
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                pairs.clear()
                                liveModel = null
                                liveTestEnabled = false
                                queue.clear()
                                queue.addAll(grid.indices)
                                queuePos = 0
                                phase = CalPhase.COLLECTING
                            },
                        ) {
                            Text("Заново")
                        }
                    }
                }
            }
        }

        // Cancel button pinned cleanly in bottom bar
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(onClick = onCancel) {
                Text("Отмена")
            }
        }
    }
}

/**
 * Compact live schematic of BOTH eyes (outline, center crosshair, live iris dot, gaze vector)
 * plus a central head-pose vector arrow and L/R blink threshold bars.
 */
@Composable
private fun EyeSchematicDiagram(
    sample: GazeSample?,
    isTracking: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cy = h * 0.44f
        val eyeW = (w * 0.24f).coerceIn(28f, 92f)
        val eyeH = (h * 0.46f).coerceIn(14f, 44f)
        val lCx = w * 0.21f
        val rCx = w * 0.57f
        val headCx = w * 0.85f

        val baseColor = if (isTracking) Color(0xFF38BDF8) else Color(0xFF475569)
        val irisColor = if (isTracking) Color(0xFF34D399) else Color(0xFF64748B)

        fun drawEye(cx: Float, ix: Float, iy: Float, blink: Float) {
            val openScale = (1f - blink * 0.85f).coerceIn(0.16f, 1f)
            val eh = eyeH * openScale
            drawOval(
                color = baseColor.copy(alpha = 0.22f),
                topLeft = Offset(cx - eyeW * 0.5f, cy - eh * 0.5f),
                size = Size(eyeW, eh),
            )
            drawOval(
                color = if (blink > 0.55f) Color(0xFFF59E0B) else baseColor,
                topLeft = Offset(cx - eyeW * 0.5f, cy - eh * 0.5f),
                size = Size(eyeW, eh),
                style = Stroke(width = 1.6.dp.toPx()),
            )
            // Crosshair at eye center
            drawLine(Color(0x5594A3B8), Offset(cx - 4f, cy), Offset(cx + 4f, cy), 1f)
            drawLine(Color(0x5594A3B8), Offset(cx, cy - 4f), Offset(cx, cy + 4f), 1f)
            // Iris dot + gaze vector arrow
            val dx = (ix.coerceIn(-0.9f, 0.9f)) * (eyeW * 0.34f)
            val dy = (iy.coerceIn(-0.7f, 0.7f)) * (eyeH * 0.60f)
            val irisPos = Offset(cx + dx, cy + dy)
            drawLine(irisColor.copy(alpha = 0.8f), Offset(cx, cy), irisPos, 1.8.dp.toPx())
            drawCircle(irisColor, 4.dp.toPx(), irisPos)
            // Blink bar under eye with 55% threshold marker
            val barTop = h * 0.84f
            val barW = eyeW * 0.9f
            val barLeft = cx - barW * 0.5f
            drawRoundRect(
                color = Color(0xFF1E293B),
                topLeft = Offset(barLeft, barTop),
                size = Size(barW, 4.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
            val fillW = barW * blink.coerceIn(0f, 1f)
            drawRoundRect(
                color = if (blink >= 0.55f) Color(0xFFF43F5E) else Color(0xFF38BDF8),
                topLeft = Offset(barLeft, barTop),
                size = Size(fillW, 4.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
            val thX = barLeft + barW * 0.55f
            drawLine(Color.White.copy(alpha = 0.75f), Offset(thX, barTop - 2f), Offset(thX, barTop + 6.dp.toPx()), 1.2f)
        }

        val lx = sample?.leftIrisX ?: 0f
        val ly = sample?.leftIrisY ?: 0f
        val rx = sample?.rightIrisX ?: 0f
        val ry = sample?.rightIrisY ?: 0f
        drawEye(lCx, lx, ly, sample?.leftBlinkScore ?: 0f)
        drawEye(rCx, rx, ry, sample?.rightBlinkScore ?: 0f)

        // Head-pose vector dial (yaw/pitch)
        val dialR = (h * 0.34f).coerceIn(10f, 22f)
        drawCircle(Color(0xFF334155), dialR, Offset(headCx, cy), style = Stroke(1.4.dp.toPx()))
        val hy = (sample?.headYaw ?: 0f).coerceIn(-0.6f, 0.6f)
        val hp = (sample?.headPitch ?: 0f).coerceIn(-0.6f, 0.6f)
        val tip = Offset(headCx + hy * dialR * 1.4f, cy + hp * dialR * 1.4f)
        drawLine(Color(0xFFFBBF24), Offset(headCx, cy), tip, 2.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(Color(0xFFFBBF24), 2.5.dp.toPx(), tip)
    }
}
