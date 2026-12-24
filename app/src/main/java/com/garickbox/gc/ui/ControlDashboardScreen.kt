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
    gazeZoomFactor: Float,
    gazeIsCropped: Boolean,
    gazeEyeNoiseNorm: Float,
    gazeHeadNoiseDeg: Float,
    onSelectMode: (String) -> Unit,
    onQuickStartGyro: () -> Unit,
    onQuickStartNose: () -> Unit,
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
            "mode4_gyro",
            "Режим 4 · Гироскоп (Воздушная мышь · v0.5.0)",
            "Аппаратный датчик телефона (100 Гц): как реальная аналоговая мышь, без камеры, дрожи и калибровки.",
        ),
        Triple(
            "mode1_touchpad",
            "Режим 1 · Курсор (Тачпад)",
            "Плавающий тачпад поверх всех приложений: клик, 2×, долгий, прокрутка и перетаскивание.",
        ),
        Triple(
            "mode2_gaze",
            "Режим 2 · Камера (Нос / Взгляд v0.4.0)",
            "HD кроп-зум лица + аналоговый курсор углом головы («Нос») или взгляд по 20 точкам + жесты лица.",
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
                    text = "GC Control v0.5",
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

        // Prominent 1-tap Hardware Gyroscope Air-Mouse button (recommended!)
        Button(
            onClick = onQuickStartGyro,
            enabled = isServiceConnected,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
        ) {
            Text(
                text = if (isOverlayActive && config.activeModeId == "mode4_gyro") {
                    "📱 Гироскоп активен (плавная мышь 100 Гц)"
                } else {
                    "📱 Гироскоп — плавная воздушная мышь (без камеры)"
                },
                fontWeight = FontWeight.Bold,
                color = Color(0xFF052E16),
            )
        }

        // Prominent 1-tap analog "Нос" (Head-Pose Joystick) button
        Button(
            onClick = {
                if (!perms.cameraGranted) {
                    cameraLauncher.launch(Manifest.permission.CAMERA)
                } else {
                    onQuickStartNose()
                }
            },
            enabled = isServiceConnected || !perms.cameraGranted,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E)),
        ) {
            Text(
                text = if (!perms.cameraGranted) {
                    "👃 Нос — выдать камеру"
                } else if (isOverlayActive && config.activeModeId == "mode2_gaze" && config.cursorDriver == "nose") {
                    "👃 Нос активен (перецентрируй кнопкой ⌖)"
                } else {
                    "👃 Нос — аналоговый курсор (без калибровки)"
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

        // Hardware Gyroscope Air-Mouse card (Mode 4)
        if (config.activeModeId == "mode4_gyro") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF06231D)),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Гироскоп — воздушная мышь (100 Гц)", fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "Слегка поворачивай/наклоняй телефон в руке — курсор скользит плавно и чётко, без задержки и без камеры. Держишь спокойно — стоит как вкопанный.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFA7F3D0),
                    )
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
                    ToggleRow("Инверсия X (влево / вправо)", config.gyroInvertX) { c ->
                        onUpdateConfig { it.copy(gyroInvertX = c) }
                    }
                    ToggleRow("Инверсия Y (вверх / вниз)", config.gyroInvertY) { c ->
                        onUpdateConfig { it.copy(gyroInvertY = c) }
                    }
                    ToggleRow("Подсветка реальных кнопок", config.targetSnapEnabled) { c ->
                        onUpdateConfig { it.copy(targetSnapEnabled = c) }
                    }
                    ToggleRow("Гибрид: клик левым глазом / щёки = Назад (камера)", config.gyroWinkClickEnabled) { c ->
                        if (c && !perms.cameraGranted) {
                            cameraLauncher.launch(Manifest.permission.CAMERA)
                        } else {
                            onUpdateConfig { it.copy(gyroWinkClickEnabled = c) }
                        }
                    }
                }
            }
        }

        // Mode 2 Driver + HD Face Crop-Zoom card
        if (config.activeModeId == "mode2_gaze") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0C2229)),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Режим курсора и HD-зум лица", fontWeight = FontWeight.Bold, color = Color.White)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val isNose = config.cursorDriver == "nose"
                        Button(
                            onClick = { onUpdateConfig { it.copy(cursorDriver = "nose") } },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isNose) Color(0xFF14B8A6) else Color(0xFF1E293B),
                            ),
                        ) {
                            Text("👃 Нос", fontWeight = FontWeight.Bold, color = Color.White)
                        }
                        Button(
                            onClick = { onUpdateConfig { it.copy(cursorDriver = "gaze") } },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (!isNose) Color(0xFF0284C7) else Color(0xFF1E293B),
                            ),
                        ) {
                            Text("👁 Взгляд", fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }

                    Text(
                        text = if (gazeIsCropped) {
                            "Зум лица: ${"%.1f".format(gazeZoomFactor)}× · Шум глаз: ±${"%.2f".format(gazeEyeNoiseNorm)} · Голова: ±${"%.1f".format(gazeHeadNoiseDeg)}°"
                        } else {
                            "Зум лица: ожидание · $gazeTrackerMessage"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF7DD3FC),
                    )

                    ToggleRow("Умный кроп-зум на лицо (HD 1280×720)", config.faceCropZoomEnabled) { c ->
                        onUpdateConfig { it.copy(faceCropZoomEnabled = c) }
                    }

                    if (config.cursorDriver == "nose") {
                        Text(
                            "Наклоняй голову — курсор плавно едет как аналоговый джойстик. Нажми ⌖ на панели, чтобы обнулить центр.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8),
                        )
                        ToggleRow("Компенсация тряски рук (IMU гироскоп)", config.noseImuStabilizeEnabled) { c ->
                            onUpdateConfig { it.copy(noseImuStabilizeEnabled = c) }
                        }
                        LabeledSlider(
                            "Скорость X (влево/вправо)",
                            "${"%.2f".format(config.noseSpeed)}×",
                            config.noseSpeed,
                            0.4f..2.6f,
                        ) { v ->
                            onUpdateConfig { it.copy(noseSpeed = v) }
                        }
                        LabeledSlider(
                            "Скорость Y (вверх/вниз)",
                            "${"%.2f".format(config.noseSpeedY)}×",
                            config.noseSpeedY,
                            0.5f..3.0f,
                        ) { v ->
                            onUpdateConfig { it.copy(noseSpeedY = v) }
                        }
                        LabeledSlider(
                            "Усиление движения вниз",
                            "${"%.2f".format(config.noseDownBoost)}×",
                            config.noseDownBoost,
                            1.0f..2.6f,
                        ) { v ->
                            onUpdateConfig { it.copy(noseDownBoost = v) }
                        }
                        LabeledSlider(
                            "Мёртвая зона носа (анти-дрожь)",
                            "${"%.1f".format(config.noseDeadzoneDeg)}°",
                            config.noseDeadzoneDeg,
                            1.5f..10.0f,
                        ) { v ->
                            onUpdateConfig { it.copy(noseDeadzoneDeg = v) }
                        }
                        ToggleRow("Инверсия X (влево / вправо)", config.noseInvertX) { c ->
                            onUpdateConfig { it.copy(noseInvertX = c) }
                        }
                        ToggleRow("Инверсия Y (вверх / вниз)", config.noseInvertY) { c ->
                            onUpdateConfig { it.copy(noseInvertY = c) }
                        }
                    }
                }
            }

            // Calibration card (for absolute Gaze driver)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1E2E)),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Калибровка взгляда (для режима 👁)", fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        text = if (calibrationPoints != null) {
                            val errTxt = calibrationErrorPx?.takeIf { it > 0f }?.let { " · ср. ошибка ${it.toInt()} px" } ?: ""
                            "Сохранено: $calibrationPoints точек$errTxt"
                        } else {
                            "Для «Носа» не нужна; для «Взгляда» пройди 20 точек"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (calibrationPoints != null) Color(0xFF34D399) else Color(0xFFFBBF24),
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
                    if (config.targetSnapEnabled && config.cursorDriver == "gaze") {
                        LabeledSlider(
                            "Радиус прилипания (для взгляда)",
                            "${config.snapRadiusDp.toInt()} dp",
                            config.snapRadiusDp,
                            24f..72f,
                        ) { v ->
                            onUpdateConfig { it.copy(snapRadiusDp = v) }
                        }
                    }
                    ToggleRow("Фоновая автокалибровка по кликам (👁)", config.autoCalibrateEnabled) { c ->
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
                        "Работают и в «Носе», и во «Взгляде»: левый глаз = Клик · долгое (0.75 с) = Долгий клик · оба глаза игнорируются · кнопка ⌖ центрирует.",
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
                    ToggleRow("Автоскролл у края экрана", config.edgeScrollEnabled) { c ->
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
                LabeledSlider("Мёртвая зона (для взгляда)", "${config.deadzonePx.toInt()} px", config.deadzonePx, 0f..44f) { v ->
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
