package com.garickbox.gc.ui

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.garickbox.gc.core.data.GcPreferences
import com.garickbox.gc.core.inject.GcAccessibilityService
import com.garickbox.gc.core.model.GyroConfig
import com.garickbox.gc.core.service.GcForegroundService
import com.garickbox.gc.feature.gyro.TapDetector
import com.garickbox.gc.ui.theme.GcTheme
import kotlinx.coroutines.launch

private enum class AppRoute { ONBOARDING, DASHBOARD }

class MainActivity : ComponentActivity() {

    private lateinit var preferences: GcPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = GcPreferences(applicationContext)

        setContent {
            GcTheme {
                val scope = rememberCoroutineScope()
                val config by preferences.configFlow.collectAsState(initial = GyroConfig())
                val connected by GcAccessibilityService.isConnected.collectAsState()
                val overlayActive by GcAccessibilityService.isOverlayActive.collectAsState()
                val paused by GcAccessibilityService.isPaused.collectAsState()
                val statusMsg by GcAccessibilityService.lastStatusMessage.collectAsState()
                val tapTelemetry by TapDetector.telemetry.collectAsState()

                var perms by remember { mutableStateOf(readPermissions()) }
                var route by remember {
                    mutableStateOf(
                        if (isAccessibilityServiceEnabled()) AppRoute.DASHBOARD else AppRoute.ONBOARDING,
                    )
                }

                // Live tap test sensor preview ONLY while Dashboard is visible & overlay is not running
                val previewTapDetector = remember {
                    TapDetector(
                        context = applicationContext,
                        gyroSpeedProvider = { 0f },
                        onFirstTapArmed = {},
                        onTapSequence = {},
                    )
                }
                SideEffect { previewTapDetector.thresholdG = config.tapThresholdG }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner, route, overlayActive) {
                    val obs = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_RESUME -> {
                                perms = readPermissions()
                                if (route == AppRoute.DASHBOARD && !overlayActive) {
                                    previewTapDetector.start()
                                }
                            }
                            Lifecycle.Event.ON_PAUSE -> previewTapDetector.stop()
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(obs)
                    if (route == AppRoute.DASHBOARD && !overlayActive) {
                        previewTapDetector.start()
                    } else {
                        previewTapDetector.stop()
                    }
                    onDispose {
                        previewTapDetector.stop()
                        lifecycleOwner.lifecycle.removeObserver(obs)
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    when (route) {
                        AppRoute.ONBOARDING -> OnboardingScreen(
                            perms = perms,
                            onRefresh = { perms = readPermissions() },
                            onContinue = {
                                perms = readPermissions()
                                route = AppRoute.DASHBOARD
                            },
                        )

                        AppRoute.DASHBOARD -> ControlDashboardScreen(
                            config = config,
                            isServiceConnected = connected,
                            isOverlayActive = overlayActive,
                            isPaused = paused,
                            statusMessage = statusMsg,
                            tapTelemetry = tapTelemetry,
                            onToggleOverlay = {
                                val svc = GcAccessibilityService.instance
                                if (svc != null) {
                                    if (overlayActive) {
                                        svc.stopControl()
                                    } else {
                                        GcForegroundService.startSafe(this@MainActivity)
                                        svc.startControl()
                                    }
                                } else {
                                    route = AppRoute.ONBOARDING
                                }
                            },
                            onTogglePause = { GcAccessibilityService.instance?.togglePauseNow() },
                            onCenterCursor = { GcAccessibilityService.instance?.centerCursorNow() },
                            onUpdateConfig = { transform ->
                                scope.launch { preferences.updateConfig(transform) }
                            },
                            onOpenOnboarding = { route = AppRoute.ONBOARDING },
                        )
                    }
                }
            }
        }
    }

    private fun readPermissions(): PermissionSnapshot {
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return PermissionSnapshot(
            accessibilityEnabled = isAccessibilityServiceEnabled(),
            notificationsGranted = notifOk,
            overlayGranted = Settings.canDrawOverlays(this),
            batteryIgnored = isBatteryOptimizationIgnored(this),
        )
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(this, GcAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            val cn = ComponentName.unflattenFromString(splitter.next())
            if (cn == expected) return true
        }
        return false
    }
}
