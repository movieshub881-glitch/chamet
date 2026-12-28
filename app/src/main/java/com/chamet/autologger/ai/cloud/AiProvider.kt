package com.chamet.autologger.ai.cloud

enum class AiProvider(
    val id: String,
    val badgeName: String,
    val displayTitle: String,
    val defaultModel: String
) {
    GEMINI(
        id = "GEMINI",
        badgeName = "Gemini",
        displayTitle = "Google Gemini API",
        defaultModel = "gemini-2.5-flash"
    ),
    OPENROUTER(
        id = "OPENROUTER",
        badgeName = "OpenRouter",
        displayTitle = "OpenRouter API (:free Vision)",
        defaultModel = "qwen/qwen2.5-vl-72b-instruct:free"
    ),
    GROQ(
        id = "GROQ",
        badgeName = "Groq",
        displayTitle = "Groq API (Fast Inference)",
        defaultModel = "meta-llama/llama-4-scout-17b-16e-instruct"
    ),
    LOCAL_AI(
        id = "LOCAL_AI",
        badgeName = "Local AI",
        displayTitle = "On-Device Adaptive AI Only",
        defaultModel = "local-6factor"
    );

    companion object {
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
