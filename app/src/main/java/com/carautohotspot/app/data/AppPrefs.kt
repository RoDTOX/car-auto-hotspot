package com.carautohotspot.app.data

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    var autoOffOnDisconnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_OFF, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_OFF, value).apply()

    var disconnectDelaySec: Int
        get() = prefs.getInt(KEY_DISCONNECT_DELAY_SEC, 15)
        set(value) = prefs.edit().putInt(KEY_DISCONNECT_DELAY_SEC, value).apply()

    var preferShizuku: Boolean
        get() = prefs.getBoolean(KEY_PREFER_SHIZUKU, true)
        set(value) = prefs.edit().putBoolean(KEY_PREFER_SHIZUKU, value).apply()

    var targetDeviceAddress: String?
        get() = prefs.getString(KEY_TARGET_ADDR, null)
        set(value) = prefs.edit().putString(KEY_TARGET_ADDR, value).apply()

    var targetDeviceName: String?
        get() = prefs.getString(KEY_TARGET_NAME, null)
        set(value) = prefs.edit().putString(KEY_TARGET_NAME, value).apply()

    /** Exact button label entered by user or learned via tap (e.g. "Personal hotspot"). */
    var hotspotButtonName: String
        get() {
            val saved = prefs.getString(KEY_BUTTON_NAME, DEFAULT_BUTTON_NAME)?.trim().orEmpty()
            return if (saved.isEmpty() || saved.lowercase() in INVALID_STATE_LABELS) DEFAULT_BUTTON_NAME else saved
        }
        set(value) {
            val cleaned = value.trim()
            val safe = if (cleaned.isEmpty() || cleaned.lowercase() in INVALID_STATE_LABELS) DEFAULT_BUTTON_NAME else cleaned
            val previous = prefs.getString(KEY_BUTTON_NAME, null)
            val editor = prefs.edit().putString(KEY_BUTTON_NAME, safe)
            if (previous != null && !previous.equals(safe, ignoreCase = true)) {
                // Changing button name invalidates prior calibration until re-verified
                editor.putBoolean(KEY_CALIBRATED, false)
                    .remove(KEY_CAL_ON_SIG)
                    .remove(KEY_CAL_OFF_SIG)
            }
            editor.apply()
        }

    // Calibration profile saved by Calibration Wizard
    var isCalibrated: Boolean
        get() = prefs.getBoolean(KEY_CALIBRATED, false)
        set(value) = prefs.edit().putBoolean(KEY_CALIBRATED, value).apply()

    var calibratedCenterX: Int
        get() = prefs.getInt(KEY_CAL_X, -1)
        set(value) = prefs.edit().putInt(KEY_CAL_X, value).apply()

    var calibratedCenterY: Int
        get() = prefs.getInt(KEY_CAL_Y, -1)
        set(value) = prefs.edit().putInt(KEY_CAL_Y, value).apply()

    var calibratedViewId: String?
        get() = prefs.getString(KEY_CAL_VIEW_ID, null)
        set(value) = prefs.edit().putString(KEY_CAL_VIEW_ID, value).apply()

    var calibratedOnSignature: String?
        get() = prefs.getString(KEY_CAL_ON_SIG, null)
        set(value) = prefs.edit().putString(KEY_CAL_ON_SIG, value).apply()

    var calibratedOffSignature: String?
        get() = prefs.getString(KEY_CAL_OFF_SIG, null)
        set(value) = prefs.edit().putString(KEY_CAL_OFF_SIG, value).apply()

    var calibratedUseGesture: Boolean
        get() = prefs.getBoolean(KEY_CAL_USE_GESTURE, false)
        set(value) = prefs.edit().putBoolean(KEY_CAL_USE_GESTURE, value).apply()

    fun saveCalibration(
        buttonName: String,
        centerX: Int,
        centerY: Int,
        viewId: String?,
        onSignature: String?,
        offSignature: String?,
        useGesture: Boolean
    ) {
        prefs.edit()
            .putString(KEY_BUTTON_NAME, buttonName.trim())
            .putBoolean(KEY_CALIBRATED, true)
            .putInt(KEY_CAL_X, centerX)
            .putInt(KEY_CAL_Y, centerY)
            .putString(KEY_CAL_VIEW_ID, viewId)
            .putString(KEY_CAL_ON_SIG, onSignature)
            .putString(KEY_CAL_OFF_SIG, offSignature)
            .putBoolean(KEY_CAL_USE_GESTURE, useGesture)
            .apply()
    }

    fun clearCalibration() {
        prefs.edit()
            .putBoolean(KEY_CALIBRATED, false)
            .remove(KEY_CAL_X)
            .remove(KEY_CAL_Y)
            .remove(KEY_CAL_VIEW_ID)
            .remove(KEY_CAL_ON_SIG)
            .remove(KEY_CAL_OFF_SIG)
            .putBoolean(KEY_CAL_USE_GESTURE, false)
            .apply()
    }

    fun getTileKeywords(): List<String> =
        com.carautohotspot.app.hotspot.CalibrationValidator.resolveSearchKeywords(hotspotButtonName)

    @Synchronized
    fun appendLog(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val entry = "[$timestamp] $message"
        val current = getLogs().toMutableList()
        current.add(0, entry)
        val trimmed = current.take(MAX_LOG_ENTRIES)
        prefs.edit().putString(KEY_EVENT_LOG, trimmed.joinToString("\n")).apply()
    }

    @Synchronized
    fun getLogs(): List<String> {
        val raw = prefs.getString(KEY_EVENT_LOG, "") ?: ""
        return if (raw.isBlank()) emptyList() else raw.split("\n")
    }

    @Synchronized
    fun clearLogs() {
        prefs.edit().remove(KEY_EVENT_LOG).apply()
    }

    @Synchronized
    fun resetAll() {
        prefs.edit().clear().apply()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val PREFS_NAME = "car_auto_hotspot_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTO_OFF = "auto_off_on_disconnect"
        private const val KEY_DISCONNECT_DELAY_SEC = "disconnect_delay_sec"
        private const val KEY_PREFER_SHIZUKU = "prefer_shizuku"
        private const val KEY_TARGET_ADDR = "target_device_address"
        private const val KEY_TARGET_NAME = "target_device_name"
        private const val KEY_BUTTON_NAME = "hotspot_button_name"
        private const val KEY_CALIBRATED = "is_calibrated"
        private const val KEY_CAL_X = "cal_center_x"
        private const val KEY_CAL_Y = "cal_center_y"
        private const val KEY_CAL_VIEW_ID = "cal_view_id"
        private const val KEY_CAL_ON_SIG = "cal_on_signature"
        private const val KEY_CAL_OFF_SIG = "cal_off_signature"
        private const val KEY_CAL_USE_GESTURE = "cal_use_gesture"
        const val KEY_EVENT_LOG = "event_log"
        private const val MAX_LOG_ENTRIES = 40

        const val DEFAULT_BUTTON_NAME = "Personal hotspot"
        private val INVALID_STATE_LABELS = setOf("on", "off", "activat", "dezactivat", "pornit", "oprit")
        private val FALLBACK_KEYWORDS = listOf(
            "Personal hotspot",
            "Hotspot personal",
            "Mobile Hotspot",
            "Wi-Fi hotspot",
            "Hotspot portabil",
            "Hotspot"
        )
    }
}
