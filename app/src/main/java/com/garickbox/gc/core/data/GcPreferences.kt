package com.garickbox.gc.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.garickbox.gc.core.model.GyroConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.gcDataStore: DataStore<Preferences> by preferencesDataStore(name = "gc_gyro_prefs")

class GcPreferences(private val context: Context) {

    private object Keys {
        val CURSOR_SIZE = floatPreferencesKey("cursor_size_dp")
        val CURSOR_ALPHA = floatPreferencesKey("cursor_alpha")
        val GYRO_SENSITIVITY = floatPreferencesKey("gyro_sensitivity")
        val GYRO_DEADZONE = floatPreferencesKey("gyro_deadzone_dps")
        val GYRO_INVERT_X = booleanPreferencesKey("gyro_invert_x")
        val GYRO_INVERT_Y = booleanPreferencesKey("gyro_invert_y")
        val TARGET_SNAP = booleanPreferencesKey("target_snap_enabled")
        val TAP_ENABLED = booleanPreferencesKey("tap_enabled")
        val TAP_THRESHOLD = floatPreferencesKey("tap_threshold_g")
        val TAP_ROLLBACK_MS = intPreferencesKey("tap_rollback_ms")
        val VOLUME_KEYS = booleanPreferencesKey("volume_keys_enabled")
        val HAPTIC = booleanPreferencesKey("haptic_enabled")
        val MINIMAL_DOT = booleanPreferencesKey("minimal_dot_mode")
    }

    val configFlow: Flow<GyroConfig> = context.gcDataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs -> readConfig(prefs) }

    suspend fun updateConfig(transform: (GyroConfig) -> GyroConfig) {
        context.gcDataStore.edit { prefs ->
            val next = transform(readConfig(prefs))
            prefs[Keys.CURSOR_SIZE] = next.cursorSizeDp
            prefs[Keys.CURSOR_ALPHA] = next.cursorAlpha
            prefs[Keys.GYRO_SENSITIVITY] = next.gyroSensitivity
            prefs[Keys.GYRO_DEADZONE] = next.gyroDeadzoneDegPerSec
            prefs[Keys.GYRO_INVERT_X] = next.gyroInvertX
            prefs[Keys.GYRO_INVERT_Y] = next.gyroInvertY
            prefs[Keys.TARGET_SNAP] = next.targetSnapEnabled
            prefs[Keys.TAP_ENABLED] = next.tapEnabled
            prefs[Keys.TAP_THRESHOLD] = next.tapThresholdG
            prefs[Keys.TAP_ROLLBACK_MS] = next.tapRollbackMs
            prefs[Keys.VOLUME_KEYS] = next.volumeKeysEnabled
            prefs[Keys.HAPTIC] = next.hapticEnabled
            prefs[Keys.MINIMAL_DOT] = next.minimalDotMode
        }
    }

    private fun readConfig(prefs: Preferences): GyroConfig = GyroConfig(
        cursorSizeDp = prefs[Keys.CURSOR_SIZE] ?: 24f,
        cursorAlpha = prefs[Keys.CURSOR_ALPHA] ?: 0.92f,
        gyroSensitivity = prefs[Keys.GYRO_SENSITIVITY] ?: 1.25f,
        gyroDeadzoneDegPerSec = prefs[Keys.GYRO_DEADZONE] ?: 1.8f,
        gyroInvertX = prefs[Keys.GYRO_INVERT_X] ?: false,
        gyroInvertY = prefs[Keys.GYRO_INVERT_Y] ?: false,
        targetSnapEnabled = prefs[Keys.TARGET_SNAP] ?: true,
        tapEnabled = prefs[Keys.TAP_ENABLED] ?: true,
        tapThresholdG = prefs[Keys.TAP_THRESHOLD] ?: 0.42f,
        tapRollbackMs = prefs[Keys.TAP_ROLLBACK_MS] ?: 120,
        volumeKeysEnabled = prefs[Keys.VOLUME_KEYS] ?: true,
        hapticEnabled = prefs[Keys.HAPTIC] ?: true,
        minimalDotMode = prefs[Keys.MINIMAL_DOT] ?: true,
    )
}
