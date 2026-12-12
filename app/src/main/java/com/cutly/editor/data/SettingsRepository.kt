package com.cutly.editor.data

import android.content.Context
import android.content.SharedPreferences

/** App-level settings stored in SharedPreferences. */
class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("cutly_settings", Context.MODE_PRIVATE)

    /** "AUTO" or a PerformanceProfile name; null/blank means automatic. */
    var performanceProfile: String?
        get() = prefs.getString(KEY_PROFILE, "AUTO")
        set(value) = prefs.edit().putString(KEY_PROFILE, value ?: "AUTO").apply()

    var transcriptionUrl: String
        get() = prefs.getString(KEY_TX_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TX_URL, value).apply()

    var transcriptionKey: String
        get() = prefs.getString(KEY_TX_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TX_KEY, value).apply()

    var transcriptionModel: String
        get() = prefs.getString(KEY_TX_MODEL, "whisper-1") ?: "whisper-1"
        set(value) = prefs.edit().putString(KEY_TX_MODEL, value).apply()

    var lastExportHeight: String
        get() = prefs.getString(KEY_EXPORT_H, "H_1080") ?: "H_1080"
        set(value) = prefs.edit().putString(KEY_EXPORT_H, value).apply()

    var lastExportFps: String
        get() = prefs.getString(KEY_EXPORT_FPS, "FPS_30") ?: "FPS_30"
        set(value) = prefs.edit().putString(KEY_EXPORT_FPS, value).apply()

    var lastExportQuality: String
        get() = prefs.getString(KEY_EXPORT_Q, "STANDARD") ?: "STANDARD"
        set(value) = prefs.edit().putString(KEY_EXPORT_Q, value).apply()

    fun clearCacheHint() {
        prefs.edit().remove("cache_cleared_at").apply()
    }

    private companion object {
        const val KEY_PROFILE = "profile"
        const val KEY_TX_URL = "tx_url"
        const val KEY_TX_KEY = "tx_key"
        const val KEY_TX_MODEL = "tx_model"
        const val KEY_EXPORT_H = "export_h"
        const val KEY_EXPORT_FPS = "export_fps"
        const val KEY_EXPORT_Q = "export_q"
    }
}
