package com.chamet.autologger.data.local

import android.content.Context
import android.content.SharedPreferences

class LoggerPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore = SecureApiKeyStore(context)

    var autoCaptureEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CAPTURE, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CAPTURE, value).apply()

    var autoCaptureIntervalMs: Long
        get() = prefs.getLong(KEY_INTERVAL_MS, DEFAULT_INTERVAL_MS)
        set(value) = prefs.edit().putLong(KEY_INTERVAL_MS, value.coerceIn(1500L, 15000L)).apply()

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

    // Hybrid Vision + Text AI Settings
    var hybridCloudAiEnabled: Boolean
        get() = prefs.getBoolean(KEY_HYBRID_CLOUD_AI_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_HYBRID_CLOUD_AI_ENABLED, value).apply()

    var primaryAiProviderId: String
        get() = prefs.getString(KEY_PRIMARY_AI_PROVIDER, DEFAULT_PRIMARY_PROVIDER)
            ?: DEFAULT_PRIMARY_PROVIDER
        set(value) = prefs.edit().putString(KEY_PRIMARY_AI_PROVIDER, value).apply()

    var geminiEnabled: Boolean
        get() = prefs.getBoolean(KEY_GEMINI_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_GEMINI_ENABLED, value).apply()

    var geminiModel: String
        get() {
            val saved = prefs.getString(KEY_GEMINI_MODEL, DEFAULT_GEMINI_MODEL)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: return DEFAULT_GEMINI_MODEL
            if (saved.lowercase() in com.chamet.autologger.ai.cloud.AiProvider.DEPRECATED_GEMINI_MODELS) {
                prefs.edit().putString(KEY_GEMINI_MODEL, DEFAULT_GEMINI_MODEL).apply()
                return DEFAULT_GEMINI_MODEL
            }
            return saved
        }
        set(value) = prefs.edit().putString(KEY_GEMINI_MODEL, value.trim().ifBlank { DEFAULT_GEMINI_MODEL }).apply()

    var geminiApiKey: String
        get() = keyStore.getSecret(KEY_SECRET_GEMINI)
        set(value) = keyStore.putSecret(KEY_SECRET_GEMINI, value)

    var openRouterEnabled: Boolean
        get() = prefs.getBoolean(KEY_OPENROUTER_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_OPENROUTER_ENABLED, value).apply()

    var openRouterModel: String
        get() = prefs.getString(KEY_OPENROUTER_MODEL, DEFAULT_OPENROUTER_MODEL)?.takeIf { it.isNotBlank() }
            ?: DEFAULT_OPENROUTER_MODEL
        set(value) = prefs.edit().putString(KEY_OPENROUTER_MODEL, value.trim().ifBlank { DEFAULT_OPENROUTER_MODEL }).apply()

    var openRouterApiKey: String
        get() = keyStore.getSecret(KEY_SECRET_OPENROUTER)
        set(value) = keyStore.putSecret(KEY_SECRET_OPENROUTER, value)

    var groqEnabled: Boolean
        get() = prefs.getBoolean(KEY_GROQ_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_GROQ_ENABLED, value).apply()

    var groqModel: String
        get() = prefs.getString(KEY_GROQ_MODEL, DEFAULT_GROQ_MODEL)?.takeIf { it.isNotBlank() }
            ?: DEFAULT_GROQ_MODEL
        set(value) = prefs.edit().putString(KEY_GROQ_MODEL, value.trim().ifBlank { DEFAULT_GROQ_MODEL }).apply()

    var groqApiKey: String
        get() = keyStore.getSecret(KEY_SECRET_GROQ)
        set(value) = keyStore.putSecret(KEY_SECRET_GROQ, value)

    fun updateModelForProvider(provider: com.chamet.autologger.ai.cloud.AiProvider, modelId: String) {
        val clean = modelId.trim()
        if (clean.isEmpty()) return
        when (provider) {
            com.chamet.autologger.ai.cloud.AiProvider.GEMINI -> geminiModel = clean
            com.chamet.autologger.ai.cloud.AiProvider.OPENROUTER -> openRouterModel = clean
            com.chamet.autologger.ai.cloud.AiProvider.GROQ -> groqModel = clean
            com.chamet.autologger.ai.cloud.AiProvider.LOCAL_AI -> Unit
        }
    }

    fun hasAnyConfiguredCloudProvider(): Boolean {
        return (geminiEnabled && geminiApiKey.isNotBlank()) ||
            (openRouterEnabled && openRouterApiKey.isNotBlank()) ||
            (groqEnabled && groqApiKey.isNotBlank())
    }

    companion object {
        private const val PREFS_NAME = "chamet_logger_prefs"
        private const val KEY_AUTO_CAPTURE = "auto_capture_enabled"
        private const val KEY_INTERVAL_MS = "auto_capture_interval_ms"
        private const val KEY_DEBUG_OCR_OVERLAY = "debug_ocr_overlay_enabled"
        private const val KEY_CONTRAST_ENHANCEMENT = "contrast_enhancement_enabled"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
        private const val KEY_OVERLAY_WIDTH_PX = "overlay_width_px"
        private const val KEY_OVERLAY_HEIGHT_PX = "overlay_height_px"

        private const val KEY_HYBRID_CLOUD_AI_ENABLED = "hybrid_cloud_ai_enabled"
        private const val KEY_PRIMARY_AI_PROVIDER = "primary_ai_provider_id"
        private const val KEY_GEMINI_ENABLED = "gemini_enabled"
        private const val KEY_GEMINI_MODEL = "gemini_model"
        private const val KEY_OPENROUTER_ENABLED = "openrouter_enabled"
        private const val KEY_OPENROUTER_MODEL = "openrouter_model"
        private const val KEY_GROQ_ENABLED = "groq_enabled"
        private const val KEY_GROQ_MODEL = "groq_model"

        private const val KEY_SECRET_GEMINI = "api_key_gemini"
        private const val KEY_SECRET_OPENROUTER = "api_key_openrouter"
        private const val KEY_SECRET_GROQ = "api_key_groq"

        const val DEFAULT_INTERVAL_MS = 3000L
        const val UNSET_DIMEN = -1
        const val DEFAULT_PRIMARY_PROVIDER = "GEMINI"
        const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_OPENROUTER_MODEL = "qwen/qwen2.5-vl-72b-instruct:free"
        const val DEFAULT_GROQ_MODEL = "meta-llama/llama-4-scout-17b-16e-instruct"
    }
}
