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
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.gcDataStore: DataStore<Preferences> by preferencesDataStore(name = "gc_prefs")

class GcPreferences(private val context: Context) {
    private object Keys {
        val ACTIVE_MODE = stringPreferencesKey("active_mode_id")
        val CURSOR_SIZE = floatPreferencesKey("cursor_size_dp")
        val CURSOR_ALPHA = floatPreferencesKey("cursor_alpha")
        val CURSOR_SPEED = floatPreferencesKey("cursor_speed")
        val SMOOTHING = floatPreferencesKey("smoothing_strength")
        val DWELL_ENABLED = booleanPreferencesKey("dwell_click_enabled")
        val DWELL_MS = longPreferencesKey("dwell_click_ms")
        val LEFT_EYE_CLICK = booleanPreferencesKey("left_eye_click_enabled")
        val RIGHT_EYE_PAUSE = booleanPreferencesKey("right_eye_pause_enabled")
        val SWAP_EYES = booleanPreferencesKey("swap_eyes")
        val BLINK_THRESHOLD = floatPreferencesKey("blink_threshold")
        val EDGE_SCROLL = booleanPreferencesKey("edge_scroll_enabled")
        val CALIBRATION = stringPreferencesKey("gaze_calibration")
    }

    val configFlow: Flow<ModeConfig> = context.gcDataStore.data
        .catch { e ->
            if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences())
            else throw e
        }
        .map { prefs -> readConfig(prefs) }

    val calibrationFlow: Flow<GazeCalibrationModel?> = context.gcDataStore.data
        .catch { e ->
            if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences())
            else throw e
        }
        .map { prefs -> GazeCalibrationModel.deserialize(prefs[Keys.CALIBRATION]) }

    suspend fun updateConfig(transform: (ModeConfig) -> ModeConfig) {
        context.gcDataStore.edit { prefs ->
            val next = transform(readConfig(prefs))
            prefs[Keys.ACTIVE_MODE] = next.activeModeId
            prefs[Keys.CURSOR_SIZE] = next.cursorSizeDp
            prefs[Keys.CURSOR_ALPHA] = next.cursorAlpha
            prefs[Keys.CURSOR_SPEED] = next.cursorSpeed
            prefs[Keys.SMOOTHING] = next.smoothingStrength
            prefs[Keys.DWELL_ENABLED] = next.dwellClickEnabled
            prefs[Keys.DWELL_MS] = next.dwellClickMs
            prefs[Keys.LEFT_EYE_CLICK] = next.leftEyeClickEnabled
            prefs[Keys.RIGHT_EYE_PAUSE] = next.rightEyePauseEnabled
            prefs[Keys.SWAP_EYES] = next.swapEyes
            prefs[Keys.BLINK_THRESHOLD] = next.blinkThreshold
            prefs[Keys.EDGE_SCROLL] = next.edgeScrollEnabled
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

    private fun readConfig(prefs: Preferences): ModeConfig = ModeConfig(
        activeModeId = prefs[Keys.ACTIVE_MODE] ?: "mode1_touchpad",
        cursorSizeDp = prefs[Keys.CURSOR_SIZE] ?: 26f,
        cursorAlpha = prefs[Keys.CURSOR_ALPHA] ?: 0.92f,
        cursorSpeed = prefs[Keys.CURSOR_SPEED] ?: 1.4f,
        smoothingStrength = prefs[Keys.SMOOTHING] ?: 0.55f,
        dwellClickEnabled = prefs[Keys.DWELL_ENABLED] ?: false,
        dwellClickMs = prefs[Keys.DWELL_MS] ?: 1800L,
        leftEyeClickEnabled = prefs[Keys.LEFT_EYE_CLICK] ?: true,
        rightEyePauseEnabled = prefs[Keys.RIGHT_EYE_PAUSE] ?: true,
        swapEyes = prefs[Keys.SWAP_EYES] ?: false,
        blinkThreshold = prefs[Keys.BLINK_THRESHOLD] ?: 0.55f,
        edgeScrollEnabled = prefs[Keys.EDGE_SCROLL] ?: false,
    )
}
