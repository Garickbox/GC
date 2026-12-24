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
import com.garickbox.gc.core.model.ModeConfig
import com.garickbox.gc.core.service.GcForegroundService
import com.garickbox.gc.feature.mode2.MediaPipeGazeTracker
import com.garickbox.gc.ui.theme.GcTheme
import kotlinx.coroutines.launch

private enum class AppRoute { ONBOARDING, DASHBOARD, CALIBRATION }

class MainActivity : ComponentActivity() {

    private lateinit var preferences: GcPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = GcPreferences(applicationContext)

        setContent {
            GcTheme {
                val scope = rememberCoroutineScope()
                val config by preferences.configFlow.collectAsState(initial = ModeConfig())
                val calibration by preferences.calibrationFlow.collectAsState(initial = null)
                val autoBias by preferences.autoBiasFlow.collectAsState(initial = 0f to 0f)
                val connected by GcAccessibilityService.isConnected.collectAsState()
                val overlayActive by GcAccessibilityService.isOverlayActive.collectAsState()
                val statusMsg by GcAccessibilityService.lastStatusMessage.collectAsState()
                val gazeStatus by remember { MediaPipeGazeTracker.shared(applicationContext) }.status.collectAsState()

                var perms by remember { mutableStateOf(readPermissions()) }
                var route by remember {
                    mutableStateOf(
                        if (isAccessibilityServiceEnabled()) AppRoute.DASHBOARD else AppRoute.ONBOARDING,
                    )
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val obs = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            perms = readPermissions()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(obs)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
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
                            perms = perms,
                            config = config,
                            isServiceConnected = connected,
                            isOverlayActive = overlayActive,
                            statusMessage = statusMsg,
                            calibrationPoints = calibration?.pointCount,
                            calibrationErrorPx = calibration?.avgErrorPx,
                            autoBiasX = autoBias.first,
                            autoBiasY = autoBias.second,
                            gazeTrackerMessage = gazeStatus.message,
                            gazeZoomFactor = gazeStatus.zoomFactor,
                            gazeIsCropped = gazeStatus.isCropped,
                            gazeEyeNoiseNorm = gazeStatus.eyeNoiseNorm,
                            gazeHeadNoiseDeg = gazeStatus.headNoiseDeg,
                            onQuickStartGyro = {
                                scope.launch {
                                    preferences.updateConfig { it.copy(activeModeId = "mode4_gyro") }
                                    val svc = GcAccessibilityService.instance
                                    if (svc != null) {
                                        val useCam = config.gyroWinkClickEnabled && perms.cameraGranted
                                        GcForegroundService.startSafe(this@MainActivity, useCam)
                                        svc.startControl("mode4_gyro")
                                    } else {
                                        route = AppRoute.ONBOARDING
                                    }
                                }
                            },
                            onQuickStartNose = {
                                scope.launch {
                                    preferences.updateConfig {
                                        it.copy(activeModeId = "mode2_gaze", cursorDriver = "nose")
                                    }
                                    val svc = GcAccessibilityService.instance
                                    if (svc != null) {
                                        if (perms.cameraGranted) {
                                            GcForegroundService.startSafe(this@MainActivity, true)
                                        }
                                        svc.startControl("mode2_gaze")
                                    } else {
                                        route = AppRoute.ONBOARDING
                                    }
                                }
                            },
                            onSelectMode = { modeId ->
                                scope.launch {
                                    preferences.updateConfig { it.copy(activeModeId = modeId) }
                                }
                            },
                            onToggleOverlay = {
                                val svc = GcAccessibilityService.instance
                                if (svc != null) {
                                    if (overlayActive) {
                                        svc.stopControl()
                                    } else {
                                        // Start FGS from FOREGROUND Activity so Android 14+ grants while-in-use camera access
                                        val useCam = config.activeModeId == "mode2_gaze" && perms.cameraGranted
                                        GcForegroundService.startSafe(this@MainActivity, useCam)
                                        svc.startControl(config.activeModeId)
                                    }
                                } else {
                                    route = AppRoute.ONBOARDING
                                }
                            },
                            onUpdateConfig = { transform ->
                                scope.launch { preferences.updateConfig(transform) }
                            },
                            onOpenOnboarding = { route = AppRoute.ONBOARDING },
                            onOpenCalibration = {
                                if (perms.cameraGranted) {
                                    GcForegroundService.startSafe(this@MainActivity, true)
                                }
                                route = AppRoute.CALIBRATION
                            },
                            onResetAutoBias = {
                                scope.launch {
                                    preferences.saveAutoBias(0f, 0f)
                                    GcAccessibilityService.instance?.resetAutoBiasIfActive()
                                }
                            },
                            onCameraGranted = { perms = readPermissions() },
                        )

                        AppRoute.CALIBRATION -> CalibrationScreen(
                            onSave = { model, profile ->
                                scope.launch {
                                    preferences.saveCalibration(model, profile)
                                    GcAccessibilityService.instance?.reloadCalibrationIfActive()
                                    route = AppRoute.DASHBOARD
                                }
                            },
                            onCancel = { route = AppRoute.DASHBOARD },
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
        val camOk = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        return PermissionSnapshot(
            accessibilityEnabled = isAccessibilityServiceEnabled(),
            notificationsGranted = notifOk,
            overlayGranted = Settings.canDrawOverlays(this),
            batteryIgnored = isBatteryOptimizationIgnored(this),
            cameraGranted = camOk,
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
