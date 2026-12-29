package com.chamet.autologger.ai.cloud

enum class AiProvider(
    val id: String,
    val badgeName: String,
    val displayTitle: String,
    val defaultModel: String,
    val shortCode: String,
    val shortLabel: String
) {
    GEMINI(
        id = "GEMINI",
        badgeName = "Gemini",
        displayTitle = "Google Gemini API",
        defaultModel = "gemini-3.5-flash-lite",
        shortCode = "G",
        shortLabel = "Gemini"
    ),
    OPENROUTER(
        id = "OPENROUTER",
        badgeName = "OpenRouter",
        displayTitle = "OpenRouter API (:free Vision)",
        defaultModel = "qwen/qwen2.5-vl-72b-instruct:free",
        shortCode = "O",
        shortLabel = "OpenRouter"
    ),
    GROQ(
        id = "GROQ",
        badgeName = "Groq",
        displayTitle = "Groq API (Fast Inference)",
        defaultModel = "meta-llama/llama-4-scout-17b-16e-instruct",
        shortCode = "Q",
        shortLabel = "Groq"
    ),
    LOCAL_AI(
        id = "LOCAL_AI",
        badgeName = "Local AI",
        displayTitle = "On-Device Adaptive AI Only",
        defaultModel = "local-6factor",
        shortCode = "L",
        shortLabel = "Local"
    );

    companion object {
        val GEMINI_RECOMMENDED_MODELS = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.6-flash",
            "gemini-3.8-flash",
            "gemini-helium"
        )

        val DEPRECATED_GEMINI_MODELS = setOf(
            "gemini-2.5-flash",
            "gemini-2.0-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.5-lite",
            "gemini-2.0-flash-lite",
            "gemini-1.5-flash",
            "gemini-1.5-pro",
            "gemini-pro",
            "gemini-pro-vision"
        )

        fun fromId(rawId: String?): AiProvider {
            return entries.firstOrNull { it.id.equals(rawId, ignoreCase = true) } ?: GEMINI
        }
    }
}

data class CloudProviderConfig(
    val provider: AiProvider,
    val enabled: Boolean,
    val apiKey: String,
    val model: String
) {
    val isReady: Boolean get() = provider != AiProvider.LOCAL_AI && enabled && apiKey.isNotBlank()
}
