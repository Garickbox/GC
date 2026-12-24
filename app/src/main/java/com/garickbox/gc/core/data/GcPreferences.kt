package com.garickbox.gc.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.garickbox.gc.core.model.GazeCalibrationModel
import com.garickbox.gc.core.model.ModeConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.gcDataStore: DataStore<Preferences> by preferencesDataStore(name = "gc_prefs")

class GcPreferences(private val context: Context) {

    private object Keys {
        val ACTIVE_MODE = stringPreferencesKey("active_mode_id")
        val CURSOR_SIZE = floatPreferencesKey("cursor_size_dp")
        val CURSOR_ALPHA = floatPreferencesKey("cursor_alpha")
        val CURSOR_SPEED = floatPreferencesKey("cursor_speed")
        val SMOOTHING = floatPreferencesKey("smoothing_strength")
        val DWELL_MS = longPreferencesKey("dwell_click_ms")
        val BLINK_CLICK = booleanPreferencesKey("blink_click_enabled")
        val CALIBRATION = stringPreferencesKey("gaze_calibration")
    }

    val configFlow: Flow<ModeConfig> = context.gcDataStore.data.map { prefs ->
        ModeConfig(
            activeModeId = prefs[Keys.ACTIVE_MODE] ?: "mode1_touchpad",
            cursorSizeDp = prefs[Keys.CURSOR_SIZE] ?: 26f,
            cursorAlpha = prefs[Keys.CURSOR_ALPHA] ?: 0.92f,
            cursorSpeed = prefs[Keys.CURSOR_SPEED] ?: 1.4f,
            smoothingStrength = prefs[Keys.SMOOTHING] ?: 0.5f,
            dwellClickMs = prefs[Keys.DWELL_MS] ?: 1800L,
            blinkClickEnabled = prefs[Keys.BLINK_CLICK] ?: false,
        )
    }

    val calibrationFlow: Flow<GazeCalibrationModel?> = context.gcDataStore.data.map { prefs ->
        GazeCalibrationModel.deserialize(prefs[Keys.CALIBRATION])
    }

    suspend fun updateConfig(transform: (ModeConfig) -> ModeConfig) {
        context.gcDataStore.edit { prefs ->
            val current = ModeConfig(
                activeModeId = prefs[Keys.ACTIVE_MODE] ?: "mode1_touchpad",
                cursorSizeDp = prefs[Keys.CURSOR_SIZE] ?: 26f,
                cursorAlpha = prefs[Keys.CURSOR_ALPHA] ?: 0.92f,
                cursorSpeed = prefs[Keys.CURSOR_SPEED] ?: 1.4f,
                smoothingStrength = prefs[Keys.SMOOTHING] ?: 0.5f,
                dwellClickMs = prefs[Keys.DWELL_MS] ?: 1800L,
                blinkClickEnabled = prefs[Keys.BLINK_CLICK] ?: false,
            )
            val next = transform(current)
            prefs[Keys.ACTIVE_MODE] = next.activeModeId
            prefs[Keys.CURSOR_SIZE] = next.cursorSizeDp
            prefs[Keys.CURSOR_ALPHA] = next.cursorAlpha
            prefs[Keys.CURSOR_SPEED] = next.cursorSpeed
            prefs[Keys.SMOOTHING] = next.smoothingStrength
            prefs[Keys.DWELL_MS] = next.dwellClickMs
            prefs[Keys.BLINK_CLICK] = next.blinkClickEnabled
        }
    }

    suspend fun saveCalibration(model: GazeCalibrationModel?) {
        context.gcDataStore.edit { prefs ->
            if (model == null) {
                prefs.remove(Keys.CALIBRATION)
            } else {
                prefs[Keys.CALIBRATION] = model.serialize()
            }
        }
    }
}
