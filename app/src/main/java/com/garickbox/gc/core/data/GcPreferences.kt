package com.garickbox.gc.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.garickbox.gc.core.model.FaceProfile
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
        val DEADZONE = floatPreferencesKey("deadzone_px")
        val TARGET_SNAP = booleanPreferencesKey("target_snap_enabled")
        val SNAP_RADIUS = floatPreferencesKey("snap_radius_dp")
        val AUTO_CAL = booleanPreferencesKey("auto_cal_enabled")
        val DWELL_ENABLED = booleanPreferencesKey("dwell_click_enabled")
        val DWELL_MS = longPreferencesKey("dwell_click_ms")
        val LEFT_EYE_CLICK = booleanPreferencesKey("left_eye_click_enabled")
        val RIGHT_EYE_PAUSE = booleanPreferencesKey("right_eye_pause_enabled")
        val SWAP_EYES = booleanPreferencesKey("swap_eyes")
        val BLINK_THRESHOLD = floatPreferencesKey("blink_threshold")
        val EDGE_SCROLL = booleanPreferencesKey("edge_scroll_enabled")
        val CHEEK_PUFF_BACK = booleanPreferencesKey("cheek_puff_back")
        val MOUTH_SHIFT_SCROLL = booleanPreferencesKey("mouth_shift_scroll")
        val JAW_OPEN_CLICK = booleanPreferencesKey("jaw_open_click")
        val BROW_UP_RECENTER = booleanPreferencesKey("brow_up_recenter")
        val CALIBRATION = stringPreferencesKey("gaze_calibration")
        val FACE_PROFILE = stringPreferencesKey("face_profile")
        val AUTO_BIAS_X = floatPreferencesKey("auto_bias_x")
        val AUTO_BIAS_Y = floatPreferencesKey("auto_bias_y")
        val CURSOR_DRIVER = stringPreferencesKey("cursor_driver")
        val FACE_CROP_ZOOM = booleanPreferencesKey("face_crop_zoom")
        val NOSE_SPEED = floatPreferencesKey("nose_speed")
        val NOSE_DEADZONE = floatPreferencesKey("nose_deadzone_deg")
        val NOSE_INVERT_X = booleanPreferencesKey("nose_invert_x")
        val NOSE_INVERT_Y = booleanPreferencesKey("nose_invert_y")
        val NOSE_SPEED_Y = floatPreferencesKey("nose_speed_y")
        val NOSE_DOWN_BOOST = floatPreferencesKey("nose_down_boost")
        val NOSE_IMU_STABILIZE = booleanPreferencesKey("nose_imu_stabilize")
        val GYRO_SENSITIVITY = floatPreferencesKey("gyro_sensitivity")
        val GYRO_DEADZONE = floatPreferencesKey("gyro_deadzone_dps")
        val GYRO_INVERT_X = booleanPreferencesKey("gyro_invert_x")
        val GYRO_INVERT_Y = booleanPreferencesKey("gyro_invert_y")
        val GYRO_WINK_CLICK = booleanPreferencesKey("gyro_wink_click")
    }

    val configFlow: Flow<ModeConfig> = context.gcDataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs -> readConfig(prefs) }

    val calibrationFlow: Flow<GazeCalibrationModel?> = context.gcDataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs -> GazeCalibrationModel.deserialize(prefs[Keys.CALIBRATION]) }

    val faceProfileFlow: Flow<FaceProfile?> = context.gcDataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs -> FaceProfile.deserialize(prefs[Keys.FACE_PROFILE]) }

    val autoBiasFlow: Flow<Pair<Float, Float>> = context.gcDataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs -> (prefs[Keys.AUTO_BIAS_X] ?: 0f) to (prefs[Keys.AUTO_BIAS_Y] ?: 0f) }

    suspend fun updateConfig(transform: (ModeConfig) -> ModeConfig) {
        context.gcDataStore.edit { prefs ->
            val next = transform(readConfig(prefs))
            prefs[Keys.ACTIVE_MODE] = next.activeModeId
            prefs[Keys.CURSOR_SIZE] = next.cursorSizeDp
            prefs[Keys.CURSOR_ALPHA] = next.cursorAlpha
            prefs[Keys.CURSOR_SPEED] = next.cursorSpeed
            prefs[Keys.SMOOTHING] = next.smoothingStrength
            prefs[Keys.DEADZONE] = next.deadzonePx
            prefs[Keys.TARGET_SNAP] = next.targetSnapEnabled
            prefs[Keys.SNAP_RADIUS] = next.snapRadiusDp
            prefs[Keys.AUTO_CAL] = next.autoCalibrateEnabled
            prefs[Keys.DWELL_ENABLED] = next.dwellClickEnabled
            prefs[Keys.DWELL_MS] = next.dwellClickMs
            prefs[Keys.LEFT_EYE_CLICK] = next.leftEyeClickEnabled
            prefs[Keys.RIGHT_EYE_PAUSE] = next.rightEyePauseEnabled
            prefs[Keys.SWAP_EYES] = next.swapEyes
            prefs[Keys.BLINK_THRESHOLD] = next.blinkThreshold
            prefs[Keys.EDGE_SCROLL] = next.edgeScrollEnabled
            prefs[Keys.CHEEK_PUFF_BACK] = next.cheekPuffBackEnabled
            prefs[Keys.MOUTH_SHIFT_SCROLL] = next.mouthShiftScrollEnabled
            prefs[Keys.JAW_OPEN_CLICK] = next.jawOpenClickEnabled
            prefs[Keys.BROW_UP_RECENTER] = next.browUpRecenterEnabled
            prefs[Keys.CURSOR_DRIVER] = next.cursorDriver
            prefs[Keys.FACE_CROP_ZOOM] = next.faceCropZoomEnabled
            prefs[Keys.NOSE_SPEED] = next.noseSpeed
            prefs[Keys.NOSE_DEADZONE] = next.noseDeadzoneDeg
            prefs[Keys.NOSE_INVERT_X] = next.noseInvertX
            prefs[Keys.NOSE_INVERT_Y] = next.noseInvertY
            prefs[Keys.NOSE_SPEED_Y] = next.noseSpeedY
            prefs[Keys.NOSE_DOWN_BOOST] = next.noseDownBoost
            prefs[Keys.NOSE_IMU_STABILIZE] = next.noseImuStabilizeEnabled
            prefs[Keys.GYRO_SENSITIVITY] = next.gyroSensitivity
            prefs[Keys.GYRO_DEADZONE] = next.gyroDeadzoneDegPerSec
            prefs[Keys.GYRO_INVERT_X] = next.gyroInvertX
            prefs[Keys.GYRO_INVERT_Y] = next.gyroInvertY
            prefs[Keys.GYRO_WINK_CLICK] = next.gyroWinkClickEnabled
        }
    }

    suspend fun saveCalibration(model: GazeCalibrationModel?, profile: FaceProfile? = null) {
        context.gcDataStore.edit { prefs ->
            if (model == null) {
                prefs.remove(Keys.CALIBRATION)
            } else {
                prefs[Keys.CALIBRATION] = model.serialize()
            }
            if (profile != null) {
                prefs[Keys.FACE_PROFILE] = profile.serialize()
            }
            // Fresh calibration resets auto-calibration drift bias
            prefs[Keys.AUTO_BIAS_X] = 0f
            prefs[Keys.AUTO_BIAS_Y] = 0f
        }
    }

    suspend fun saveAutoBias(biasX: Float, biasY: Float) {
        context.gcDataStore.edit { prefs ->
            prefs[Keys.AUTO_BIAS_X] = biasX
            prefs[Keys.AUTO_BIAS_Y] = biasY
        }
    }

    private fun readConfig(prefs: Preferences): ModeConfig = ModeConfig(
        activeModeId = prefs[Keys.ACTIVE_MODE] ?: "mode1_touchpad",
        cursorSizeDp = prefs[Keys.CURSOR_SIZE] ?: 26f,
        cursorAlpha = prefs[Keys.CURSOR_ALPHA] ?: 0.92f,
        cursorSpeed = prefs[Keys.CURSOR_SPEED] ?: 1.4f,
        smoothingStrength = prefs[Keys.SMOOTHING] ?: 0.72f,
        deadzonePx = prefs[Keys.DEADZONE] ?: 22f,
        targetSnapEnabled = prefs[Keys.TARGET_SNAP] ?: true,
        snapRadiusDp = prefs[Keys.SNAP_RADIUS] ?: 42f,
        autoCalibrateEnabled = prefs[Keys.AUTO_CAL] ?: true,
        dwellClickEnabled = prefs[Keys.DWELL_ENABLED] ?: false,
        dwellClickMs = prefs[Keys.DWELL_MS] ?: 1800L,
        leftEyeClickEnabled = prefs[Keys.LEFT_EYE_CLICK] ?: true,
        rightEyePauseEnabled = prefs[Keys.RIGHT_EYE_PAUSE] ?: true,
        swapEyes = prefs[Keys.SWAP_EYES] ?: false,
        blinkThreshold = prefs[Keys.BLINK_THRESHOLD] ?: 0.55f,
        edgeScrollEnabled = prefs[Keys.EDGE_SCROLL] ?: false,
        cheekPuffBackEnabled = prefs[Keys.CHEEK_PUFF_BACK] ?: true,
        mouthShiftScrollEnabled = prefs[Keys.MOUTH_SHIFT_SCROLL] ?: true,
        jawOpenClickEnabled = prefs[Keys.JAW_OPEN_CLICK] ?: false,
        browUpRecenterEnabled = prefs[Keys.BROW_UP_RECENTER] ?: false,
        cursorDriver = prefs[Keys.CURSOR_DRIVER] ?: "gaze",
        faceCropZoomEnabled = prefs[Keys.FACE_CROP_ZOOM] ?: true,
        noseSpeed = prefs[Keys.NOSE_SPEED] ?: 1.15f,
        noseDeadzoneDeg = prefs[Keys.NOSE_DEADZONE] ?: 3.8f,
        noseInvertX = prefs[Keys.NOSE_INVERT_X] ?: true,
        noseInvertY = prefs[Keys.NOSE_INVERT_Y] ?: false,
        noseSpeedY = prefs[Keys.NOSE_SPEED_Y] ?: 1.65f,
        noseDownBoost = prefs[Keys.NOSE_DOWN_BOOST] ?: 1.65f,
        noseImuStabilizeEnabled = prefs[Keys.NOSE_IMU_STABILIZE] ?: true,
        gyroSensitivity = prefs[Keys.GYRO_SENSITIVITY] ?: 1.25f,
        gyroDeadzoneDegPerSec = prefs[Keys.GYRO_DEADZONE] ?: 1.8f,
        gyroInvertX = prefs[Keys.GYRO_INVERT_X] ?: false,
        gyroInvertY = prefs[Keys.GYRO_INVERT_Y] ?: false,
        gyroWinkClickEnabled = prefs[Keys.GYRO_WINK_CLICK] ?: false,
    )
}
