package com.garickbox.gc.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

data class PermissionSnapshot(
    val accessibilityEnabled: Boolean,
    val notificationsGranted: Boolean,
    val overlayGranted: Boolean,
    val batteryIgnored: Boolean,
    val cameraGranted: Boolean,
)

@Composable
fun OnboardingScreen(
    perms: PermissionSnapshot,
    onRefresh: () -> Unit,
    onContinue: () -> Unit,
) {
    val ctx = LocalContext.current
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onRefresh() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "GC · Настройка разрешений",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
        Text(
            text = "Вся обработка идёт строго на устройстве. Без облака и отправки данных.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Critical Android 13-15+ sideloaded APK blocker!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !perms.accessibilityEnabled) {
            StepCard(
                title = "Шаг 0 · Ограниченные настройки (Android 13–15+)",
                description = "Для APK из GitHub система сначала блокирует переключатель Спец. возможностей. Открой «О приложении → ⋮ вверху → Разрешить ограниченные настройки».",
                ok = false,
                actionText = "Открыть о приложении",
                onAction = { openAppInfo(ctx) },
            )
        }

        StepCard(
            title = "1. Специальные возможности (обязательно)",
            description = "Нужны для показа курсора (TYPE_ACCESSIBILITY_OVERLAY) и кликов через dispatchGesture() с fallback ACTION_CLICK.",
            ok = perms.accessibilityEnabled,
            actionText = if (perms.accessibilityEnabled) "Включено" else "Открыть настройки",
            onAction = {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            },
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            StepCard(
                title = "2. Уведомления (Android 13+)",
                description = "Показывает статус активного управления и кнопку «Остановить».",
                ok = perms.notificationsGranted,
                actionText = if (perms.notificationsGranted) "Выдано" else "Разрешить",
                onAction = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
            )
        }

        StepCard(
            title = "3. Поверх других приложений (опционально)",
            description = "Обычно хватает TYPE_ACCESSIBILITY_OVERLAY, но на части OEM-прошивок полезен запасной доступ.",
            ok = perms.overlayGranted,
            actionText = if (perms.overlayGranted) "Выдано" else "Открыть",
            onAction = {
                runCatching {
                    ctx.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${ctx.packageName}"),
                        ),
                    )
                }
            },
        )

        StepCard(
            title = "4. Не ограничивать батарею (опционально)",
            description = "Чтобы Xiaomi/Samsung/Honor не выгружали сервис курсора в фоне.",
            ok = perms.batteryIgnored,
            actionText = if (perms.batteryIgnored) "Разрешено" else "Отключить ограничение",
            onAction = {
                runCatching {
                    ctx.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${ctx.packageName}"),
                        ),
                    )
                }
            },
        )

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onRefresh,
                modifier = Modifier.weight(1f),
            ) {
                Text("Проверить")
            }
            Button(
                onClick = onContinue,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (perms.accessibilityEnabled) "К управлению" else "Открыть панель")
            }
        }
    }
}

@Composable
private fun StepCard(
    title: String,
    description: String,
    ok: Boolean,
    actionText: String,
    onAction: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (ok) Color(0xFF0A2622) else MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = (if (ok) "✓ " else "○ ") + title,
                    fontWeight = FontWeight.Bold,
                    color = if (ok) Color(0xFF34D399) else Color.White,
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onAction) {
                Text(actionText)
            }
        }
    }
}

private fun openAppInfo(ctx: Context) {
    runCatching {
        ctx.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${ctx.packageName}"),
            ),
        )
    }
}

fun isBatteryOptimizationIgnored(ctx: Context): Boolean {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
}
