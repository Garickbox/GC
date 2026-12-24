package com.garickbox.gc.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.gc.core.model.ModeConfig
import kotlin.math.abs

@Composable
fun ControlDashboardScreen(
    perms: PermissionSnapshot,
    config: ModeConfig,
    isServiceConnected: Boolean,
    isOverlayActive: Boolean,
    statusMessage: String,
    calibrationPoints: Int?,
    calibrationErrorPx: Float?,
    autoBiasX: Float,
    autoBiasY: Float,
    gazeTrackerMessage: String,
    onSelectMode: (String) -> Unit,
    onToggleOverlay: () -> Unit,
    onUpdateConfig: ((ModeConfig) -> ModeConfig) -> Unit,
    onOpenOnboarding: () -> Unit,
    onOpenCalibration: () -> Unit,
    onResetAutoBias: () -> Unit,
    onCameraGranted: () -> Unit,
) {
    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) onCameraGranted()
    }

    val modes = listOf(
        Triple(
            "mode1_touchpad",
            "Режим 1 · Курсор (Тачпад)",
            "Плавающий тачпад поверх всех приложений: клик, 2×, долгий, прокрутка и перетаскивание.",
        ),
        Triple(
            "mode2_gaze",
            "Режим 2 · Взгляд + Жесты (v0.3.0)",
            "Стабилизированный трекинг глаз MediaPipe, прилипание к кнопкам, автокалибровка и жесты лица.",
        ),
        Triple(
            "mode3_external",
            "Режим 3 · Голос / Пульт (шаблон)",
            "Заготовка расширения в ModeRegistry без переписывания ядра.",
        ),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "GC Control v0.3",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            OutlinedButton(onClick = onOpenOnboarding) {
                Text("Права")
            }
        }

        // Main start/stop button
        Button(
            onClick = onToggleOverlay,
            enabled = isServiceConnected,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isOverlayActive) Color(0xFFEF4444) else Color(0xFF0EA5E9),
            ),
        ) {
            Text(
                text = when {
                    !isServiceConnected -> "Включи сервис в разделе «Права»"
                    isOverlayActive -> "Выключить управление"
                    else -> "Включить управление"
                },
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }

        // Mode cards
        for ((id, title, desc) in modes) {
            val selected = config.activeModeId == id
            Card(
                onClick = { onSelectMode(id) },
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) Color(0xFF16324A) else Color(0xFF111827),
                ),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(title, fontWeight = FontWeight.Bold, color = Color.White)
                        if (selected) {
                            Text("Активен", color = Color(0xFF34D399), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Text(desc, style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
                }
            }
        }

        // Calibration & camera status (Mode 2)
        if (config.activeModeId == "mode2_gaze") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1E2E)),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Калибровка взгляда (20 точек)", fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        text = if (calibrationPoints != null) {
                            val errTxt = calibrationErrorPx?.takeIf { it > 0f }?.let { " · ср. ошибка ${it.toInt()} px" } ?: ""
                            "Сохранено: $calibrationPoints точек$errTxt"
                        } else {
                            "Ещё не откалибровано — рекомендуется пройти 20 точек"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (calibrationPoints != null) Color(0xFF34D399) else Color(0xFFFBBF24),
                    )
                    Text(
                        text = "Статус трекера: $gazeTrackerMessage",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8),
                    )
                    if (!perms.cameraGranted) {
                        Button(
                            onClick = { cameraLauncher.launch(Manifest.permission.CAMERA) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Выдать разрешение на камеру")
                        }
                    } else {
                        Button(
                            onClick = onOpenCalibration,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                        ) {
                            Text(
                                text = if (calibrationPoints != null) {
                                    "Перекалибровать взгляд (20 точек + схема)"
                                } else {
                                    "Калибровка взгляда (20 точек · авто 2 сек)"
                                },
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }

            // Target snapping + Auto-calibration card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Прилипание к кнопкам и автокалибровка", fontWeight = FontWeight.Bold, color = Color.White)
                    ToggleRow("Магнит к реальным кнопкам и ссылкам", config.targetSnapEnabled) { c ->
                        onUpdateConfig { it.copy(targetSnapEnabled = c) }
                    }
                    if (config.targetSnapEnabled) {
                        LabeledSlider(
                            "Радиус прилипания",
                            "${config.snapRadiusDp.toInt()} dp",
                            config.snapRadiusDp,
                            24f..72f,
                        ) { v ->
                            onUpdateConfig { it.copy(snapRadiusDp = v) }
                        }
                    }
                    ToggleRow("Фоновая автокалибровка по кликам", config.autoCalibrateEnabled) { c ->
                        onUpdateConfig { it.copy(autoCalibrateEnabled = c) }
                    }
                    val hasBias = abs(autoBiasX) >= 1f || abs(autoBiasY) >= 1f
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (hasBias) {
                                "Автопоправка: ΔX=${autoBiasX.toInt()} px, ΔY=${autoBiasY.toInt()} px"
                            } else {
                                "Автопоправка: 0 px"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8),
                        )
                        OutlinedButton(onClick = onResetAutoBias, enabled = hasBias) {
                            Text("Сбросить")
                        }
                    }
                }
            }

            // Eye & native Face Blendshape gestures card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Жесты глаз и лица (MediaPipe)", fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "Короткое закрытие левого = Клик · долгое (0.75 с) = Долгий клик · оба глаза игнорируются · кнопка ⌖ на мини-панели центрирует курсор.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8),
                    )
                    ToggleRow("Клик закрытием левого глаза", config.leftEyeClickEnabled) { c ->
                        onUpdateConfig { it.copy(leftEyeClickEnabled = c) }
                    }
                    ToggleRow("Пауза курсора правым глазом (0.5 с)", config.rightEyePauseEnabled) { c ->
                        onUpdateConfig { it.copy(rightEyePauseEnabled = c) }
                    }
                    ToggleRow("Поменять левый / правый глаз", config.swapEyes) { c ->
                        onUpdateConfig { it.copy(swapEyes = c) }
                    }
                    ToggleRow("Надуть щёки → Назад", config.cheekPuffBackEnabled) { c ->
                        onUpdateConfig { it.copy(cheekPuffBackEnabled = c) }
                    }
                    ToggleRow("Рот влево/вправо → Скролл вниз/вверх", config.mouthShiftScrollEnabled) { c ->
                        onUpdateConfig { it.copy(mouthShiftScrollEnabled = c) }
                    }
                    ToggleRow("Открыть рот → Клик (резерв)", config.jawOpenClickEnabled) { c ->
                        onUpdateConfig { it.copy(jawOpenClickEnabled = c) }
                    }
                    ToggleRow("Поднять брови → Центрировать курсор", config.browUpRecenterEnabled) { c ->
                        onUpdateConfig { it.copy(browUpRecenterEnabled = c) }
                    }
                    ToggleRow("Автоскролл взглядом у края экрана", config.edgeScrollEnabled) { c ->
                        onUpdateConfig { it.copy(edgeScrollEnabled = c) }
                    }
                    ToggleRow("Dwell-клик (дополнительно)", config.dwellClickEnabled) { c ->
                        onUpdateConfig { it.copy(dwellClickEnabled = c) }
                    }
                    LabeledSlider(
                        "Чувствительность закрытия глаза",
                        "${(config.blinkThreshold * 100).toInt()}%",
                        config.blinkThreshold,
                        0.35f..0.78f,
                    ) { v ->
                        onUpdateConfig { it.copy(blinkThreshold = v) }
                    }
                }
            }
        }

        // Cursor tuning card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Параметры курсора", fontWeight = FontWeight.Bold, color = Color.White)
                LabeledSlider("Размер курсора", "${config.cursorSizeDp.toInt()} dp", config.cursorSizeDp, 14f..48f) { v ->
                    onUpdateConfig { it.copy(cursorSizeDp = v) }
                }
                LabeledSlider("Прозрачность", "${(config.cursorAlpha * 100).toInt()}%", config.cursorAlpha, 0.3f..1f) { v ->
                    onUpdateConfig { it.copy(cursorAlpha = v) }
                }
                LabeledSlider("Скорость (Режим 1)", "${"%.1f".format(config.cursorSpeed)}×", config.cursorSpeed, 0.6f..3.0f) { v ->
                    onUpdateConfig { it.copy(cursorSpeed = v) }
                }
                LabeledSlider("Сглаживание (One Euro)", "${(config.smoothingStrength * 100).toInt()}%", config.smoothingStrength, 0f..1f) { v ->
                    onUpdateConfig { it.copy(smoothingStrength = v) }
                }
                LabeledSlider("Мёртвая зона (анти-дрожь)", "${config.deadzonePx.toInt()} px", config.deadzonePx, 0f..44f) { v ->
                    onUpdateConfig { it.copy(deadzonePx = v) }
                }
                if (config.dwellClickEnabled) {
                    LabeledSlider("Время dwell-клика", "${config.dwellClickMs} мс", config.dwellClickMs.toFloat(), 800f..3000f) { v ->
                        onUpdateConfig { it.copy(dwellClickMs = v.toLong()) }
                    }
                }
            }
        }

        Text(
            text = "Ограничения Android: системная шторка, диалоги разрешений и экраны с FLAG_SECURE могут блокировать dispatchGesture().",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF94A3B8),
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Color(0xFFE2E8F0), modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
            Text(valueText, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = Color(0xFF7DD3FC))
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
