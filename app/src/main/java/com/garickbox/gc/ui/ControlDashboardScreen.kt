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

@Composable
fun ControlDashboardScreen(
    perms: PermissionSnapshot,
    config: ModeConfig,
    isServiceConnected: Boolean,
    isOverlayActive: Boolean,
    statusMessage: String,
    calibrationPoints: Int?,
    calibrationErrorPx: Float?,
    gazeTrackerMessage: String,
    onSelectMode: (String) -> Unit,
    onToggleOverlay: () -> Unit,
    onUpdateConfig: ((ModeConfig) -> ModeConfig) -> Unit,
    onOpenOnboarding: () -> Unit,
    onOpenCalibration: () -> Unit,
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
            "Режим 2 · Взгляд (MediaPipe)",
            "Трекинг глаз on-device: 20 точек калибровки (автозахват 2 сек), клик левым глазом, пауза правым.",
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
                    text = "GC Control",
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

        if (!isServiceConnected) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF3A1A1A)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Сервис специальных возможностей выключен", fontWeight = FontWeight.Bold, color = Color(0xFFFCA5A5))
                    Text(
                        "Без него Android не разрешит показать курсор и кликать. Нажми «Права», чтобы включить GC.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFECACA),
                    )
                    OutlinedButton(onClick = onOpenOnboarding) {
                        Text("Открыть пошаговую настройку")
                    }
                }
            }
        }

        Button(
            onClick = {
                if (config.activeModeId == "mode2_gaze" && !perms.cameraGranted && !isOverlayActive) {
                    cameraLauncher.launch(Manifest.permission.CAMERA)
                } else {
                    onToggleOverlay()
                }
            },
            enabled = isServiceConnected,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isOverlayActive) Color(0xFFEF4444) else Color(0xFF38BDF8),
                contentColor = if (isOverlayActive) Color.White else Color(0xFF04101E),
            ),
        ) {
            Text(
                text = if (isOverlayActive) "Остановить курсор" else "Запустить курсор",
                fontWeight = FontWeight.Bold,
            )
        }

        // Mode switcher
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Режим управления", fontWeight = FontWeight.Bold, color = Color.White)
                modes.forEach { (id, title, sub) ->
                    val selected = config.activeModeId == id
                    Card(
                        onClick = {
                            if (id == "mode2_gaze" && !perms.cameraGranted) {
                                cameraLauncher.launch(Manifest.permission.CAMERA)
                            }
                            onSelectMode(id)
                        },
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected) Color(0xFF0C2A44) else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = (if (selected) "● " else "○ ") + title,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) Color(0xFF7DD3FC) else Color.White,
                            )
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (config.activeModeId == "mode2_gaze") {
                    Text(
                        text = "Камера: $gazeTrackerMessage",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8),
                    )
                    Button(
                        onClick = {
                            if (!perms.cameraGranted) {
                                cameraLauncher.launch(Manifest.permission.CAMERA)
                            } else {
                                onOpenCalibration()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF34D399),
                            contentColor = Color(0xFF04101E),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (calibrationPoints != null) {
                                val err = calibrationErrorPx?.let { " · ~${it.toInt()} px" } ?: ""
                                "Перекалибровать ($calibrationPoints точек$err)"
                            } else {
                                "Калибровка взгляда (20 точек · авто 2 сек)"
                            },
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // Eye gestures card (Mode 2)
        if (config.activeModeId == "mode2_gaze") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Жесты глаз (Режим 2)", fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "Короткое закрытие левого = Клик · долгое (0.75 с) = Долгий клик · оба глаза вместе игнорируются как моргание.",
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
