package com.chamet.autologger.ai.cloud

import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class FetchedAiModel(
    val id: String,
    val displayName: String,
    val badges: List<String>,
    val isFree: Boolean = false,
    val isVision: Boolean = false,
    val isFast: Boolean = false,
    val isRecommended: Boolean = false
)

data class FetchModelsResult(
    val provider: AiProvider,
    val success: Boolean,
    val models: List<FetchedAiModel>,
    val message: String,
    val httpCode: Int? = null
)

class LiveModelCatalogFetcher(
    private val transport: CloudHttpTransport = HttpUrlConnectionTransport()
) {

    private val cachedModels = ConcurrentHashMap<AiProvider, List<FetchedAiModel>>()

    fun getCachedModels(provider: AiProvider): List<FetchedAiModel> =
        cachedModels[provider].orEmpty()

    fun getRecommendedFallbackModels(provider: AiProvider): List<FetchedAiModel> {
        val cached = cachedModels[provider]
        if (!cached.isNullOrEmpty()) return cached
        return when (provider) {
            AiProvider.GEMINI -> listOf(
                curatedModel("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", free = true, vision = true, fast = true, recommended = true),
                curatedModel("gemini-3.6-flash", "Gemini 3.6 Flash", free = true, vision = true, fast = true, recommended = true),
                curatedModel("gemini-3.8-flash", "Gemini 3.8 Flash", free = true, vision = true, fast = true, recommended = true),
                curatedModel("gemini-helium", "Gemini Helium", free = true, vision = true, fast = true, recommended = true)
            )
            AiProvider.OPENROUTER -> listOf(
                curatedModel("qwen/qwen2.5-vl-72b-instruct:free", "Qwen 2.5 VL 72B (:free)", free = true, vision = true, fast = false, recommended = true),
                curatedModel("meta-llama/llama-3.2-11b-vision-instruct:free", "Llama 3.2 11B Vision (:free)", free = true, vision = true, fast = true, recommended = true),
                curatedModel("google/gemma-3-27b-it:free", "Gemma 3 27B IT (:free)", free = true, vision = true, fast = true, recommended = true)
            )
            AiProvider.GROQ -> listOf(
                curatedModel("meta-llama/llama-4-scout-17b-16e-instruct", "Llama 4 Scout 17B Vision", free = true, vision = true, fast = true, recommended = true),
                curatedModel("meta-llama/llama-4-maverick-17b-128e-instruct", "Llama 4 Maverick 17B Vision", free = true, vision = true, fast = true, recommended = true),
                curatedModel("llama-3.3-70b-versatile", "Llama 3.3 70B Versatile (Text)", free = true, vision = false, fast = true, recommended = false)
            )
            AiProvider.LOCAL_AI -> emptyList()
        }
    }

    suspend fun fetchModels(
        provider: AiProvider,
        apiKey: String,
        useCache: Boolean = false
    ): FetchModelsResult {
        if (useCache) {
            val cached = cachedModels[provider]
            if (!cached.isNullOrEmpty()) {
                return FetchModelsResult(
                    provider = provider,
                    success = true,
                    models = cached,
                    message = "Loaded ${cached.size} cached ${provider.badgeName} model(s)"
                )
            }
        }

        val trimmedKey = apiKey.trim()
        return when (provider) {
            AiProvider.GEMINI -> fetchGeminiModels(trimmedKey)
            AiProvider.OPENROUTER -> fetchOpenRouterModels(trimmedKey)
            AiProvider.GROQ -> fetchGroqModels(trimmedKey)
            AiProvider.LOCAL_AI -> FetchModelsResult(
                provider = AiProvider.LOCAL_AI,
                success = true,
                models = emptyList(),
                message = "Local AI requires no model list"
            )
        }
    }

    private suspend fun fetchGeminiModels(apiKey: String): FetchModelsResult {
        if (apiKey.isEmpty()) {
            return FetchModelsResult(
                provider = AiProvider.GEMINI,
                success = false,
                models = getRecommendedFallbackModels(AiProvider.GEMINI),
                message = "Enter Gemini API key first to fetch live models."
            )
        }
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val url = "${MultiProviderAiManager.GEMINI_BASE_URL}?key=$encodedKey&pageSize=100"
        val response = transport.getJson(url = url, timeoutMs = 12_000)
        if (!response.isSuccess) {
            return FetchModelsResult(
                provider = AiProvider.GEMINI,
                success = false,
                models = getRecommendedFallbackModels(AiProvider.GEMINI),
                message = response.errorMessage ?: "Failed to fetch Gemini models",
                httpCode = response.httpCode.takeIf { it > 0 }
            )
        }

        val parsed = parseGeminiModelsJson(response.body)
        if (parsed.isEmpty()) {
            return FetchModelsResult(
                provider = AiProvider.GEMINI,
                success = false,
                models = getRecommendedFallbackModels(AiProvider.GEMINI),
                message = "No active generateContent models returned by Gemini API",
                httpCode = response.httpCode
            )
        }

        cachedModels[AiProvider.GEMINI] = parsed
        return FetchModelsResult(
            provider = AiProvider.GEMINI,
            success = true,
            models = parsed,
            message = "Fetched ${parsed.size} live Gemini model(s)",
            httpCode = response.httpCode
        )
    }

    private suspend fun fetchOpenRouterModels(apiKey: String): FetchModelsResult {
        val headers = if (apiKey.isNotEmpty()) {
            mapOf("Authorization" to "Bearer $apiKey")
        } else {
            emptyMap()
        }
        val response = transport.getJson(
            url = OPENROUTER_MODELS_ENDPOINT,
            headers = headers,
            timeoutMs = 14_000
        )
        if (!response.isSuccess) {
            return FetchModelsResult(
                provider = AiProvider.OPENROUTER,
                success = false,
                models = getRecommendedFallbackModels(AiProvider.OPENROUTER),
                message = response.errorMessage ?: "Failed to fetch OpenRouter models",
                httpCode = response.httpCode.takeIf { it > 0 }
            )
        }

        val parsed = parseOpenRouterModelsJson(response.body)
        if (parsed.isEmpty()) {
            return FetchModelsResult(
                provider = AiProvider.OPENROUTER,
                success = false,
                models = getRecommendedFallbackModels(AiProvider.OPENROUTER),
                message = "No models returned by OpenRouter",
                httpCode = response.httpCode
            )
        }

        cachedModels[AiProvider.OPENROUTER] = parsed
        val freeVisionCount = parsed.count { it.isFree && it.isVision }
        return FetchModelsResult(
            provider = AiProvider.OPENROUTER,
            success = true,
            models = parsed,
            message = "Fetched ${parsed.size} OpenRouter models ($freeVisionCount Free+Vision)",
            httpCode = response.httpCode
        )
    }

    private suspend fun fetchGroqModels(apiKey: String): FetchModelsResult {
        if (apiKey.isEmpty()) {
            return FetchModelsResult(
                provider = AiProvider.GROQ,
                success = false,
                models = getRecommendedFallbackModels(AiProvider.GROQ),
                message = "Enter Groq API key first to fetch live models."
            )
        }
        val response = transport.getJson(
            url = GROQ_MODELS_ENDPOINT,
            headers = mapOf("Authorization" to "Bearer $apiKey"),
            timeoutMs = 12_000
        )
        if (!response.isSuccess) {
            return FetchModelsResult(
                provider = AiProvider.GROQ,
                success = false,
                models = getRecommendedFallbackModels(AiProvider.GROQ),
                message = response.errorMessage ?: "Failed to fetch Groq models",
                httpCode = response.httpCode.takeIf { it > 0 }
            )
        }

        val parsed = parseGroqModelsJson(response.body)
        if (parsed.isEmpty()) {
            return FetchModelsResult(
                provider = AiProvider.GROQ,
                success = false,
                models = getRecommendedFallbackModels(AiProvider.GROQ),
                message = "No active inference models returned by Groq",
                httpCode = response.httpCode
            )
        }

        cachedModels[AiProvider.GROQ] = parsed
        val visionCount = parsed.count { it.isVision }
        return FetchModelsResult(
            provider = AiProvider.GROQ,
            success = true,
            models = parsed,
            message = "Fetched ${parsed.size} Groq models ($visionCount Vision-ready)",
            httpCode = response.httpCode
        )
    }

    internal fun parseGeminiModelsJson(rawJson: String): List<FetchedAiModel> {
        val root = MiniJson.parseObjectOrNull(rawJson) ?: return emptyList()
        val rawList = root["models"] as? List<*> ?: return emptyList()

        val collected = mutableListOf<Pair<Int, FetchedAiModel>>()
        for (entry in rawList) {
            val map = entry as? Map<*, *> ?: continue
            val fullName = map["name"]?.toString()?.trim().orEmpty()
            val id = fullName.removePrefix("models/").trim()
            if (id.isEmpty()) continue

            val methods = (map["supportedGenerationMethods"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.lowercase(Locale.US) }
                .orEmpty()
            if ("generatecontent" !in methods) continue

            val displayName = map["displayName"]?.toString()?.trim().orEmpty().ifBlank { id }
            val description = map["description"]?.toString()?.lowercase(Locale.US).orEmpty()
            val lowerId = id.lowercase(Locale.US)
            val lowerDisplay = displayName.lowercase(Locale.US)

            if (isDisqualifiedGeminiModel(lowerId, lowerDisplay, description)) continue

            val isRecommended = lowerId in GEMINI_TOP_IDS ||
                (lowerId.startsWith("gemini-3") && lowerId.contains("flash")) ||
                lowerId.contains("helium")
            val isFast = lowerId.contains("flash") || lowerId.contains("lite") || lowerId.contains("helium")
            val isVision = !lowerId.contains("gemma") || lowerDisplay.contains("gemma-3")
            val isFree = isFast || lowerId.contains("gemma")

            val badges = buildBadges(
                isFree = isFree,
                isVision = isVision,
                isFast = isFast,
                isRecommended = isRecommended
            )

            val rank = when {
                lowerId == "gemini-3.5-flash-lite" -> 100
                lowerId == "gemini-3.6-flash" -> 98
                lowerId == "gemini-3.8-flash" -> 96
                lowerId == "gemini-helium" -> 94
                lowerId.startsWith("gemini-3") && lowerId.contains("flash") -> 90
                lowerId.contains("flash-lite") -> 85
                lowerId.contains("flash") -> 80
                lowerId.contains("pro") -> 60
                else -> 40
            }

            collected.add(
                rank to FetchedAiModel(
                    id = id,
                    displayName = displayName,
                    badges = badges,
                    isFree = isFree,
                    isVision = isVision,
                    isFast = isFast,
                    isRecommended = isRecommended
                )
            )
        }

        return collected
            .distinctBy { it.second.id }
            .sortedWith(compareByDescending<Pair<Int, FetchedAiModel>> { it.first }.thenBy { it.second.id })
            .map { it.second }
    }

    internal fun parseOpenRouterModelsJson(rawJson: String): List<FetchedAiModel> {
        val root = MiniJson.parseObjectOrNull(rawJson) ?: return emptyList()
        val rawList = root["data"] as? List<*> ?: return emptyList()

        val collected = mutableListOf<Pair<Int, FetchedAiModel>>()
        for (entry in rawList) {
            val map = entry as? Map<*, *> ?: continue
            val id = map["id"]?.toString()?.trim().orEmpty()
            if (id.isEmpty()) continue
            val lowerId = id.lowercase(Locale.US)
            val displayName = map["name"]?.toString()?.trim().orEmpty().ifBlank { id }
            val lowerName = displayName.lowercase(Locale.US)

            if (isNonChatUtilityModel(lowerId, lowerName)) continue

            val pricing = map["pricing"] as? Map<*, *>
            val promptCost = pricing?.get("prompt")?.toString()?.toDoubleOrNull()
            val compCost = pricing?.get("completion")?.toString()?.toDoubleOrNull()
            val isFree = lowerId.endsWith(":free") || (promptCost == 0.0 && compCost == 0.0)

            val arch = map["architecture"] as? Map<*, *>
            val inputModalities = (arch?.get("input_modalities") as? List<*>)
                ?.mapNotNull { it?.toString()?.lowercase(Locale.US) }
                .orEmpty()
            val modality = arch?.get("modality")?.toString()?.lowercase(Locale.US).orEmpty()
            val isVision = "image" in inputModalities ||
                modality.contains("image") ||
                modality.contains("multimodal") ||
                lowerId.contains("-vl") ||
                lowerId.contains("vision") ||
                lowerId.contains("gemini") ||
                lowerId.contains("gemma-3") ||
                lowerId.contains("llama-4") ||
                lowerId.contains("pixtral")

            val isFast = lowerId.contains("flash") ||
                lowerId.contains("mini") ||
                lowerId.contains("lite") ||
                lowerId.contains("7b") ||
                lowerId.contains("8b") ||
                lowerId.contains("11b") ||
                lowerId.contains("scout")

            val isRecommended = isFree && isVision
            val badges = buildBadges(
                isFree = isFree,
                isVision = isVision,
                isFast = isFast,
                isRecommended = isRecommended
            )

            val rank = when {
                isFree && isVision && isFast -> 100
                isFree && isVision -> 92
                isFree -> 72
                isVision -> 52
                else -> 20
            }

            collected.add(
                rank to FetchedAiModel(
                    id = id,
                    displayName = displayName,
                    badges = badges,
                    isFree = isFree,
                    isVision = isVision,
                    isFast = isFast,
                    isRecommended = isRecommended
                )
            )
        }

        return collected
            .distinctBy { it.second.id }
            .sortedWith(compareByDescending<Pair<Int, FetchedAiModel>> { it.first }.thenBy { it.second.id })
            .map { it.second }
    }

    internal fun parseGroqModelsJson(rawJson: String): List<FetchedAiModel> {
        val root = MiniJson.parseObjectOrNull(rawJson) ?: return emptyList()
        val rawList = root["data"] as? List<*> ?: return emptyList()

        val collected = mutableListOf<Pair<Int, FetchedAiModel>>()
        for (entry in rawList) {
            val map = entry as? Map<*, *> ?: continue
            val active = map["active"] as? Boolean ?: true
            if (!active) continue

            val id = map["id"]?.toString()?.trim().orEmpty()
            if (id.isEmpty()) continue
            val lowerId = id.lowercase(Locale.US)
            if (isNonChatUtilityModel(lowerId, lowerId)) continue

            val ownedBy = map["owned_by"]?.toString()?.trim().orEmpty()
            val displayName = if (ownedBy.isNotBlank()) "$id ($ownedBy)" else id

            val isVision = lowerId.contains("vision") ||
                lowerId.contains("llama-4") ||
                lowerId.contains("scout") ||
                lowerId.contains("maverick") ||
                lowerId.contains("llava") ||
                lowerId.contains("-vl")
            val isFast = true // Groq hardware LPU inference is ultra-fast across active models
            val isFree = true // Groq offers a generous free tier rate limit
            val isRecommended = isVision

            val badges = buildBadges(
                isFree = isFree,
                isVision = isVision,
                isFast = isFast,
                isRecommended = isRecommended
            )

            val rank = when {
                isVision && lowerId.contains("scout") -> 100
                isVision && lowerId.contains("maverick") -> 96
                isVision -> 90
                lowerId.contains("llama-3.3-70b") -> 75
                lowerId.contains("instant") || lowerId.contains("8b") -> 70
                else -> 50
            }

            collected.add(
                rank to FetchedAiModel(
                    id = id,
                    displayName = displayName,
                    badges = badges,
                    isFree = isFree,
                    isVision = isVision,
                    isFast = isFast,
                    isRecommended = isRecommended
                )
            )
        }

        return collected
            .distinctBy { it.second.id }
            .sortedWith(compareByDescending<Pair<Int, FetchedAiModel>> { it.first }.thenBy { it.second.id })
            .map { it.second }
    }

    private fun isDisqualifiedGeminiModel(
        lowerId: String,
        lowerDisplay: String,
        description: String
    ): Boolean {
        if (lowerId in AiProvider.DEPRECATED_GEMINI_MODELS) return true
        if (lowerId.startsWith("gemini-1.") || lowerId.startsWith("gemini-2.0") || lowerId.startsWith("gemini-2.5")) {
            return true
        }
        val badTokens = listOf(
            "tts", "native-audio", "audio", "speech", "whisper", "embedding",
            "imagen", "veo", "aqa", "robotics", "computer-use", "bison", "gecko"
        )
        if (badTokens.any { lowerId.contains(it) || lowerDisplay.contains(it) }) return true
        if (description.contains("deprecated") || description.contains("discontinued") || description.contains("legacy")) {
            return true
        }
        return false
    }

    private fun isNonChatUtilityModel(lowerId: String, lowerName: String): Boolean {
        val blocked = listOf(
            "whisper", "tts", "playai-tts", "orpheus", "speech", "audio-only",
            "guard", "safeguard", "prompt-guard", "embedding", "moderation",
            "dall-e", "flux", "stable-diffusion", "midjourney"
        )
        return blocked.any { lowerId.contains(it) || lowerName.contains(it) }
    }

    private fun buildBadges(
        isFree: Boolean,
        isVision: Boolean,
        isFast: Boolean,
        isRecommended: Boolean
    ): List<String> {
        val list = mutableListOf<String>()
        if (isRecommended) list.add("Recommended")
        if (isFree) list.add("Free")
        if (isVision) list.add("Vision")
        if (isFast) list.add("Fast")
        return list
    }

    private fun curatedModel(
        id: String,
        displayName: String,
        free: Boolean,
        vision: Boolean,
        fast: Boolean,
        recommended: Boolean
    ): FetchedAiModel = FetchedAiModel(
        id = id,
        displayName = displayName,
        badges = buildBadges(free, vision, fast, recommended),
        isFree = free,
        isVision = vision,
        isFast = fast,
        isRecommended = recommended
    )

    companion object {
        const val OPENROUTER_MODELS_ENDPOINT = "https://openrouter.ai/api/v1/models"
        const val GROQ_MODELS_ENDPOINT = "https://api.groq.com/openai/v1/models"

        private val GEMINI_TOP_IDS = setOf(
            "gemini-3.5-flash-lite",
            "gemini-3.6-flash",
            "gemini-3.8-flash",
            "gemini-helium"
        )
    }
}
