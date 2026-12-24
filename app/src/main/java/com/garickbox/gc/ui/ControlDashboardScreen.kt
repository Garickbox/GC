package com.garickbox.gc.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.gc.core.model.GyroConfig
import com.garickbox.gc.core.model.TapDebugSnapshot

@Composable
fun ControlDashboardScreen(
    config: GyroConfig,
    isServiceConnected: Boolean,
    isOverlayActive: Boolean,
    isPaused: Boolean,
    statusMessage: String,
    tapTelemetry: TapDebugSnapshot,
    onToggleOverlay: () -> Unit,
    onTogglePause: () -> Unit,
    onCenterCursor: () -> Unit,
    onUpdateConfig: ((GyroConfig) -> GyroConfig) -> Unit,
    onOpenOnboarding: () -> Unit,
) {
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
                    text = "GC · Воздушная мышь",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isPaused) Color(0xFFC084FC) else Color(0xFF34D399),
                )
            }
            OutlinedButton(onClick = onOpenOnboarding) {
                Text("Права")
            }
        }

        // Main start / stop CTA
        Button(
            onClick = onToggleOverlay,
            enabled = isServiceConnected,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isOverlayActive) Color(0xFFEF4444) else Color(0xFF10B981),
            ),
        ) {
            Text(
                text = when {
                    !isServiceConnected -> "Включи сервис в разделе «Права»"
                    isOverlayActive -> "Выключить воздушную мышь"
                    else -> "Запустить воздушную мышь (100 Гц)"
                },
                fontWeight = FontWeight.Bold,
                color = if (isOverlayActive) Color.White else Color(0xFF052E16),
            )
        }

        if (isOverlayActive) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onTogglePause, modifier = Modifier.weight(1f)) {
                    Text(if (isPaused) "▶ Продолжить" else "⏸ Пауза")
                }
                OutlinedButton(onClick = onCenterCursor, modifier = Modifier.weight(1f)) {
                    Text("⌖ В центр")
                }
            }
        }

        // Scenario 3 Controls cheat-sheet
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF071F1A)),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Управление (Сценарий 3)", fontWeight = FontWeight.Bold, color = Color.White)
                CheatRow("1 стук по корпусу", "Клик (с откатом ${config.tapRollbackMs} мс)")
                CheatRow("2 стука", "Двойной клик")
                CheatRow("3 стука", "Долгий клик")
                CheatRow("Громкость + (короткое)", "Назад")
                CheatRow("Громкость + (удержание 0.5 с)", "Центровать курсор")
                CheatRow("Громкость − (короткое)", "Enter / Отправить")
                CheatRow("Громкость − (удержание 0.5 с)", "Долгий клик")
                CheatRow("Громкость + и − вместе", "Пауза / обычная громкость")
            }
        }

        // Live Body-Tap Calibration & Test Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Постукивания по корпусу", fontWeight = FontWeight.Bold, color = Color.White)
                    Switch(
                        checked = config.tapEnabled,
                        onCheckedChange = { c -> onUpdateConfig { it.copy(tapEnabled = c) } },
                    )
                }

                // Live G-force meter with threshold marker
                val maxScale = 1.2f
                val fillFrac = (tapTelemetry.peakImpulseG / maxScale).coerceIn(0f, 1f)
                val threshFrac = (config.tapThresholdG / maxScale).coerceIn(0.05f, 0.95f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xFF1E293B)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fillFrac)
                            .background(
                                if (tapTelemetry.peakImpulseG >= config.tapThresholdG) {
                                    Color(0xFFFBBF24)
                                } else {
                                    Color(0xFF38BDF8)
                                },
                            ),
                    )
                    // Threshold line overlay via fraction row
                    Row(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.weight(threshFrac))
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .background(Color.White)
                                .width(3.dp),
                        )
                        Box(modifier = Modifier.weight((1f - threshFrac).coerceAtLeast(0.01f)))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = tapTelemetry.lastTapLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFDE68A),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Пик: ${"%.2f".format(tapTelemetry.peakImpulseG)} G",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8),
                    )
                }

                LabeledSlider(
                    "Порог силы стука",
                    "${"%.2f".format(config.tapThresholdG)} G",
                    config.tapThresholdG,
                    0.20f..1.10f,
                ) { v ->
                    onUpdateConfig { it.copy(tapThresholdG = v) }
                }
                LabeledSlider(
                    "Откат курсора до удара",
                    "${config.tapRollbackMs} мс",
                    config.tapRollbackMs.toFloat(),
                    40f..220f,
                ) { v ->
                    onUpdateConfig { it.copy(tapRollbackMs = v.toInt()) }
                }
            }
        }

        // Gyroscope settings
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Гироскоп и курсор", fontWeight = FontWeight.Bold, color = Color.White)
                LabeledSlider(
                    "Чувствительность мыши",
                    "${"%.2f".format(config.gyroSensitivity)}×",
                    config.gyroSensitivity,
                    0.4f..2.6f,
                ) { v ->
                    onUpdateConfig { it.copy(gyroSensitivity = v) }
                }
                LabeledSlider(
                    "Мёртвая зона (анти-дрожь)",
                    "${"%.1f".format(config.gyroDeadzoneDegPerSec)}°/с",
                    config.gyroDeadzoneDegPerSec,
                    0.5f..5.0f,
                ) { v ->
                    onUpdateConfig { it.copy(gyroDeadzoneDegPerSec = v) }
                }
                LabeledSlider(
                    "Размер курсора",
                    "${config.cursorSizeDp.toInt()} dp",
                    config.cursorSizeDp,
                    14f..44f,
                ) { v ->
                    onUpdateConfig { it.copy(cursorSizeDp = v) }
                }
                LabeledSlider(
                    "Прозрачность курсора",
                    "${(config.cursorAlpha * 100).toInt()}%",
                    config.cursorAlpha,
                    0.35f..1f,
                ) { v ->
                    onUpdateConfig { it.copy(cursorAlpha = v) }
                }
                ToggleRow("Инверсия X (влево / вправо)", config.gyroInvertX) { c ->
                    onUpdateConfig { it.copy(gyroInvertX = c) }
                }
                ToggleRow("Инверсия Y (вверх / вниз)", config.gyroInvertY) { c ->
                    onUpdateConfig { it.copy(gyroInvertY = c) }
                }
            }
        }

        // Controls & Overlay options
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Кнопки и интерфейс", fontWeight = FontWeight.Bold, color = Color.White)
                ToggleRow("Перехват кнопок громкости", config.volumeKeysEnabled) { c ->
                    onUpdateConfig { it.copy(volumeKeysEnabled = c) }
                }
                ToggleRow("Подсветка реальных кнопок под курсором", config.targetSnapEnabled) { c ->
                    onUpdateConfig { it.copy(targetSnapEnabled = c) }
                }
                ToggleRow("Виброотклик на действия", config.hapticEnabled) { c ->
                    onUpdateConfig { it.copy(hapticEnabled = c) }
                }
                ToggleRow("Мини-режим: только крошечная точка сбоку", config.minimalDotMode) { c ->
                    onUpdateConfig { it.copy(minimalDotMode = c) }
                }
            }
        }
    }
}

@Composable
private fun CheatRow(trigger: String, action: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(trigger, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
        Text(action, style = MaterialTheme.typography.bodySmall, color = Color(0xFFE2E8F0), fontWeight = FontWeight.SemiBold)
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
