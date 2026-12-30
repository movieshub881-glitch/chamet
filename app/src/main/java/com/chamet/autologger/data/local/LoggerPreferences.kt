package com.chamet.autologger.data.local

import android.content.Context
import android.content.SharedPreferences
import com.chamet.autologger.domain.model.AppGameMode

class LoggerPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var autoCaptureEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CAPTURE, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CAPTURE, value).apply()

    var autoCaptureIntervalMs: Long
        get() = prefs.getLong(KEY_INTERVAL_MS, DEFAULT_INTERVAL_MS)
        set(value) = prefs.edit().putLong(KEY_INTERVAL_MS, value.coerceIn(1000L, 15000L)).apply()

    var gameMode: AppGameMode
        get() {
            val raw = prefs.getString(KEY_GAME_MODE, AppGameMode.AUTO.name)
            return AppGameMode.entries.firstOrNull { it.name == raw } ?: AppGameMode.AUTO
        }
        set(value) = prefs.edit().putString(KEY_GAME_MODE, value.name).apply()

    var debugOcrOverlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_DEBUG_OCR_OVERLAY, false)
        set(value) = prefs.edit().putBoolean(KEY_DEBUG_OCR_OVERLAY, value).apply()

    var contrastEnhancementEnabled: Boolean
        get() = prefs.getBoolean(KEY_CONTRAST_ENHANCEMENT, true)
        set(value) = prefs.edit().putBoolean(KEY_CONTRAST_ENHANCEMENT, value).apply()

    var overlayX: Int
        get() = prefs.getInt(KEY_OVERLAY_X, 24)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_X, value).apply()

    var overlayY: Int
        get() = prefs.getInt(KEY_OVERLAY_Y, 180)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_Y, value).apply()

    var overlayWidthPx: Int
        get() = prefs.getInt(KEY_OVERLAY_WIDTH_PX, UNSET_DIMEN)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_WIDTH_PX, value).apply()

    var overlayHeightPx: Int
        get() = prefs.getInt(KEY_OVERLAY_HEIGHT_PX, UNSET_DIMEN)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_HEIGHT_PX, value).apply()

    companion object {
        private const val PREFS_NAME = "chamet_logger_prefs"
        private const val KEY_AUTO_CAPTURE = "auto_capture_enabled"
        private const val KEY_INTERVAL_MS = "auto_capture_interval_ms"
        private const val KEY_GAME_MODE = "app_game_mode"
        private const val KEY_DEBUG_OCR_OVERLAY = "debug_ocr_overlay_enabled"
        private const val KEY_CONTRAST_ENHANCEMENT = "contrast_enhancement_enabled"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
        private const val KEY_OVERLAY_WIDTH_PX = "overlay_width_px"
        private const val KEY_OVERLAY_HEIGHT_PX = "overlay_height_px"

        const val DEFAULT_INTERVAL_MS = 3000L
        const val UNSET_DIMEN = -1
    }
}
