package com.tesla.autohotspot.data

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

    var tileKeywordsRaw: String
        get() = prefs.getString(KEY_TILE_KEYWORDS, DEFAULT_TILE_KEYWORDS) ?: DEFAULT_TILE_KEYWORDS
        set(value) = prefs.edit().putString(KEY_TILE_KEYWORDS, value.ifBlank { DEFAULT_TILE_KEYWORDS }).apply()

    fun getTileKeywords(): List<String> =
        tileKeywordsRaw
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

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

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val PREFS_NAME = "tesla_auto_hotspot_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTO_OFF = "auto_off_on_disconnect"
        private const val KEY_DISCONNECT_DELAY_SEC = "disconnect_delay_sec"
        private const val KEY_PREFER_SHIZUKU = "prefer_shizuku"
        private const val KEY_TARGET_ADDR = "target_device_address"
        private const val KEY_TARGET_NAME = "target_device_name"
        private const val KEY_TILE_KEYWORDS = "tile_keywords"
        const val KEY_EVENT_LOG = "event_log"
        private const val MAX_LOG_ENTRIES = 40

        const val DEFAULT_TILE_KEYWORDS =
            "Personal hotspot,Hotspot personal,Mobile Hotspot,Wi-Fi hotspot,Hotspot,Hotspot portabil"
    }
}
