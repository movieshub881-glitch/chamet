package com.chamet.autologger.ai.cloud

import com.chamet.autologger.data.local.LoggerPreferences
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class ProviderAttemptLog(
    val provider: AiProvider,
    val succeeded: Boolean,
    val httpCode: Int?,
    val detail: String,
    val latencyMs: Long,
    val modelAttempted: String = ""
)

sealed class HybridCloudOutcome {
    data class CloudSuccess(
        val provider: AiProvider,
        val modelUsed: String,
        val prediction: ParsedVisionPrediction,
        val latencyMs: Long,
        val attempts: List<ProviderAttemptLog>,
        val autoHealedFromModel: String? = null,
        val statusNote: String? = null
    ) : HybridCloudOutcome()

    data class FallbackLocal(
        val attempts: List<ProviderAttemptLog>,
        val reason: String
    ) : HybridCloudOutcome()
}

data class ProviderTestResult(
    val provider: AiProvider,
    val success: Boolean,
    val httpCode: Int?,
    val latencyMs: Long,
    val message: String,
    val finalModel: String = "",
    val autoSwitchedFromModel: String? = null
)

class MultiProviderAiManager(
    private val transport: CloudHttpTransport = HttpUrlConnectionTransport(),
    private val nowMillisProvider: () -> Long = { System.currentTimeMillis() },
    val modelFetcher: LiveModelCatalogFetcher = LiveModelCatalogFetcher(transport)
) {

    private val rateLimitedUntilMillis = ConcurrentHashMap<AiProvider, Long>()

    fun buildConfigsFromPreferences(prefs: LoggerPreferences): List<CloudProviderConfig> = listOf(
        CloudProviderConfig(
            provider = AiProvider.GEMINI,
            enabled = prefs.geminiEnabled,
            apiKey = prefs.geminiApiKey,
            model = prefs.geminiModel
        ),
        CloudProviderConfig(
            provider = AiProvider.OPENROUTER,
            enabled = prefs.openRouterEnabled,
            apiKey = prefs.openRouterApiKey,
            model = prefs.openRouterModel
        ),
        CloudProviderConfig(
            provider = AiProvider.GROQ,
            enabled = prefs.groqEnabled,
            apiKey = prefs.groqApiKey,
            model = prefs.groqModel
        )
    )

    fun resolveOrderedCloudChain(
        configs: List<CloudProviderConfig>,
        primaryProvider: AiProvider,
        nowMillis: Long = nowMillisProvider()
    ): List<CloudProviderConfig> {
        if (primaryProvider == AiProvider.LOCAL_AI) return emptyList()
        val ready = configs.filter { it.isReady }
        if (ready.isEmpty()) return emptyList()

        val ordered = mutableListOf<CloudProviderConfig>()
        ready.firstOrNull { it.provider == primaryProvider }?.let { ordered.add(it) }
        val defaultPriority = listOf(AiProvider.GEMINI, AiProvider.OPENROUTER, AiProvider.GROQ)
        defaultPriority.forEach { p ->
            ready.firstOrNull { it.provider == p && it !in ordered }?.let { ordered.add(it) }
        }

        // Skip providers temporarily in 429 cooldown unless none remain outside cooldown
        return ordered.filter { cfg ->
            val until = rateLimitedUntilMillis[cfg.provider] ?: 0L
            nowMillis >= until
        }
    }

    suspend fun fetchAvailableModels(
        provider: AiProvider,
        apiKey: String,
        useCache: Boolean = false
    ): FetchModelsResult = modelFetcher.fetchModels(provider, apiKey, useCache)

    suspend fun analyzeRaceWithFallback(
        prompts: HybridVisionPromptPayload,
        imageBase64Jpeg: String?,
        configs: List<CloudProviderConfig>,
        primaryProvider: AiProvider,
        fallbackTrack: TrackType?,
        fallbackSlot: Int?,
        fallbackLineup: List<VehicleType>
    ): HybridCloudOutcome {
        if (primaryProvider == AiProvider.LOCAL_AI) {
            return HybridCloudOutcome.FallbackLocal(
                attempts = emptyList(),
                reason = "Offline Local AI selected"
            )
        }

        val chain = resolveOrderedCloudChain(configs, primaryProvider)
        if (chain.isEmpty()) {
            val anyReady = configs.any { it.isReady }
            val msg = if (anyReady) {
                "Cloud providers cooling down after HTTP 429 — using Local AI"
            } else {
                "No Cloud API keys configured — using Local AI"
            }
            return HybridCloudOutcome.FallbackLocal(emptyList(), msg)
        }

        val attempts = mutableListOf<ProviderAttemptLog>()

        for (cfg in chain) {
            val start = nowMillisProvider()
            var activeModel = cfg.model.trim().ifBlank { cfg.provider.defaultModel }
            var callResult = invokeProvider(
                config = cfg.copy(model = activeModel),
                systemPrompt = prompts.systemPrompt,
                userPrompt = prompts.userPrompt,
                imageBase64Jpeg = imageBase64Jpeg,
                maxTokens = 450,
                timeoutMs = DEFAULT_VISION_TIMEOUT_MS
            )
            var latency = (nowMillisProvider() - start).coerceAtLeast(1L)
            var autoHealedFrom: String? = null
            var healNote: String? = null

            // Auto-Heal: if model returned 404 / deprecated / retired, refresh live models & retry best candidate
            if (isModelRetiredOrNotFound(callResult.response)) {
                val healedAttempt = attemptAutoHealModelForPrediction(
                    config = cfg.copy(model = activeModel),
                    failedResponse = callResult.response,
                    prompts = prompts,
                    imageBase64Jpeg = imageBase64Jpeg
                )
                if (healedAttempt != null) {
                    autoHealedFrom = activeModel
                    activeModel = healedAttempt.modelUsed
                    callResult = healedAttempt.invokeResult
                    latency = (nowMillisProvider() - start).coerceAtLeast(1L)
                    healNote = "$autoHealedFrom retired — auto-switched to $activeModel"
                }
            }

            val response = callResult.response
            if (response.isRateLimited) {
                rateLimitedUntilMillis[cfg.provider] =
                    nowMillisProvider() + RATE_LIMIT_COOLDOWN_MS
                attempts.add(
                    ProviderAttemptLog(
                        provider = cfg.provider,
                        succeeded = false,
                        httpCode = 429,
                        detail = "Rate limit HTTP 429 -> fallback chain",
                        latencyMs = latency,
                        modelAttempted = activeModel
                    )
                )
                continue
            }

            if (!response.isSuccess) {
                attempts.add(
                    ProviderAttemptLog(
                        provider = cfg.provider,
                        succeeded = false,
                        httpCode = response.httpCode.takeIf { it > 0 },
                        detail = response.errorMessage ?: "HTTP ${response.httpCode}",
                        latencyMs = latency,
                        modelAttempted = activeModel
                    )
                )
                continue
            }

            val modelText = callResult.extractedText
            if (modelText.isNullOrBlank()) {
                attempts.add(
                    ProviderAttemptLog(
                        provider = cfg.provider,
                        succeeded = false,
                        httpCode = response.httpCode,
                        detail = "Empty text content in provider JSON",
                        latencyMs = latency,
                        modelAttempted = activeModel
                    )
                )
                continue
            }

            val parsed = VisionAiResponseParser.parseModelJson(
                rawModelText = modelText,
                fallbackTrack = fallbackTrack,
                fallbackSlot = fallbackSlot,
                fallbackLineup = fallbackLineup
            )
            if (parsed == null) {
                attempts.add(
                    ProviderAttemptLog(
                        provider = cfg.provider,
                        succeeded = false,
                        httpCode = response.httpCode,
                        detail = "Model output did not match strict prediction schema",
                        latencyMs = latency,
                        modelAttempted = activeModel
                    )
                )
                continue
            }

            rateLimitedUntilMillis.remove(cfg.provider)
            attempts.add(
                ProviderAttemptLog(
                    provider = cfg.provider,
                    succeeded = true,
                    httpCode = response.httpCode,
                    detail = healNote ?: "OK ($activeModel)",
                    latencyMs = latency,
                    modelAttempted = activeModel
                )
            )
            return HybridCloudOutcome.CloudSuccess(
                provider = cfg.provider,
                modelUsed = activeModel,
                prediction = parsed,
                latencyMs = latency,
                attempts = attempts,
                autoHealedFromModel = autoHealedFrom,
                statusNote = healNote
            )
        }

        val lastReason = attempts.lastOrNull()?.detail ?: "All cloud providers failed"
        return HybridCloudOutcome.FallbackLocal(
            attempts = attempts,
            reason = "Fallback to Local AI ($lastReason)"
        )
    }

    sealed class SingleProviderCallOutcome {
        data class Success(
            val provider: AiProvider,
            val modelUsed: String,
            val prediction: ParsedVisionPrediction,
            val latencyMs: Long,
            val autoHealedFromModel: String? = null,
            val statusNote: String? = null
        ) : SingleProviderCallOutcome()

        data class RateLimited(
            val provider: AiProvider,
            val modelAttempted: String,
            val latencyMs: Long,
            val detail: String
        ) : SingleProviderCallOutcome()

        data class Failed(
            val provider: AiProvider,
            val modelAttempted: String,
            val latencyMs: Long,
            val httpCode: Int?,
            val isTimeout: Boolean,
            val isNetworkError: Boolean,
            val detail: String
        ) : SingleProviderCallOutcome()
    }

    fun isProviderInCooldown(
        provider: AiProvider,
        nowMillis: Long = nowMillisProvider()
    ): Boolean {
        val until = rateLimitedUntilMillis[provider] ?: 0L
        return nowMillis < until
    }

    suspend fun invokeSingleProviderForCouncil(
        config: CloudProviderConfig,
        prompts: HybridVisionPromptPayload,
        imageBase64Jpeg: String?,
        fallbackTrack: TrackType?,
        fallbackSlot: Int?,
        fallbackLineup: List<VehicleType>,
        timeoutMs: Int = DEFAULT_VISION_TIMEOUT_MS
    ): SingleProviderCallOutcome {
        val nowStart = nowMillisProvider()
        var activeModel = config.model.trim().ifBlank { config.provider.defaultModel }
        if (isProviderInCooldown(config.provider, nowStart)) {
            return SingleProviderCallOutcome.RateLimited(
                provider = config.provider,
                modelAttempted = activeModel,
                latencyMs = 0L,
                detail = "Offline / Limit (429 Cooldown)"
            )
        }

        var callResult = invokeProvider(
            config = config.copy(model = activeModel),
            systemPrompt = prompts.systemPrompt,
            userPrompt = prompts.userPrompt,
            imageBase64Jpeg = imageBase64Jpeg,
            maxTokens = 450,
            timeoutMs = timeoutMs
        )
        var latency = (nowMillisProvider() - nowStart).coerceAtLeast(1L)
        var autoHealedFrom: String? = null
        var healNote: String? = null

        if (isModelRetiredOrNotFound(callResult.response)) {
            val healedAttempt = attemptAutoHealModelForPrediction(
                config = config.copy(model = activeModel),
                failedResponse = callResult.response,
                prompts = prompts,
                imageBase64Jpeg = imageBase64Jpeg
            )
            if (healedAttempt != null) {
                autoHealedFrom = activeModel
                activeModel = healedAttempt.modelUsed
                callResult = healedAttempt.invokeResult
                latency = (nowMillisProvider() - nowStart).coerceAtLeast(1L)
                healNote = "$autoHealedFrom retired — auto-switched to $activeModel"
            }
        }

        val response = callResult.response
        if (response.isRateLimited) {
            rateLimitedUntilMillis[config.provider] = nowMillisProvider() + RATE_LIMIT_COOLDOWN_MS
            return SingleProviderCallOutcome.RateLimited(
                provider = config.provider,
                modelAttempted = activeModel,
                latencyMs = latency,
                detail = "Offline / Limit (HTTP 429)"
            )
        }

        if (!response.isSuccess) {
            val detail = when {
                response.isTimeout -> "Offline / Limit (Timeout)"
                response.isNetworkError -> "Offline / Limit (Network error)"
                !response.errorMessage.isNullOrBlank() -> "Offline / Limit (${response.errorMessage})"
                else -> "Offline / Limit (HTTP ${response.httpCode})"
            }
            return SingleProviderCallOutcome.Failed(
                provider = config.provider,
                modelAttempted = activeModel,
                latencyMs = latency,
                httpCode = response.httpCode.takeIf { it > 0 },
                isTimeout = response.isTimeout,
                isNetworkError = response.isNetworkError,
                detail = detail
            )
        }

        val modelText = callResult.extractedText
        if (modelText.isNullOrBlank()) {
            return SingleProviderCallOutcome.Failed(
                provider = config.provider,
                modelAttempted = activeModel,
                latencyMs = latency,
                httpCode = response.httpCode,
                isTimeout = false,
                isNetworkError = false,
                detail = "Offline / Limit (Empty response)"
            )
        }

        val parsed = VisionAiResponseParser.parseModelJson(
            rawModelText = modelText,
            fallbackTrack = fallbackTrack,
            fallbackSlot = fallbackSlot,
            fallbackLineup = fallbackLineup
        ) ?: return SingleProviderCallOutcome.Failed(
            provider = config.provider,
            modelAttempted = activeModel,
            latencyMs = latency,
            httpCode = response.httpCode,
            isTimeout = false,
            isNetworkError = false,
            detail = "Offline / Limit (Invalid JSON schema)"
        )

        rateLimitedUntilMillis.remove(config.provider)
        return SingleProviderCallOutcome.Success(
            provider = config.provider,
            modelUsed = activeModel,
            prediction = parsed,
            latencyMs = latency,
            autoHealedFromModel = autoHealedFrom,
            statusNote = healNote
        )
    }

    suspend fun testProviderConnection(
        provider: AiProvider,
        apiKey: String,
        model: String
    ): ProviderTestResult {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return ProviderTestResult(
                provider = provider,
                success = false,
                httpCode = null,
                latencyMs = 0L,
                message = "Enter an API key first.",
                finalModel = model.trim().ifBlank { provider.defaultModel }
            )
        }
        val cleanModel = model.trim().ifBlank { provider.defaultModel }
        val cfg = CloudProviderConfig(
            provider = provider,
            enabled = true,
            apiKey = trimmedKey,
            model = cleanModel
        )

        val start = nowMillisProvider()
        val initialRes = sendConnectivityPing(cfg)
        val initialElapsed = (nowMillisProvider() - start).coerceAtLeast(1L)
        val http = initialRes.response

        if (http.isSuccess) {
            rateLimitedUntilMillis.remove(provider)
            return ProviderTestResult(
                provider = provider,
                success = true,
                httpCode = http.httpCode,
                latencyMs = initialElapsed,
                message = "Connected • $cleanModel • ${initialElapsed}ms",
                finalModel = cleanModel
            )
        }

        // Auto-Heal on HTTP 404 (deprecated/retired) OR HTTP 429 (rate limited):
        // Refresh live model list and test the best working candidate automatically
        if (isModelRetiredOrNotFound(http) || http.isRateLimited) {
            val isRateLimit = http.isRateLimited
            val fetchRes = modelFetcher.fetchModels(provider, trimmedKey, useCache = false)
            val candidates = pickReplacementCandidates(
                provider = provider,
                failedModel = cleanModel,
                fetchedModels = fetchRes.models
            )
            for (candidateId in candidates.take(2)) {
                val candStart = nowMillisProvider()
                val candRes = sendConnectivityPing(cfg.copy(model = candidateId))
                val totalElapsed = (nowMillisProvider() - start).coerceAtLeast(1L)
                if (candRes.response.isSuccess) {
                    rateLimitedUntilMillis.remove(provider)
                    val reasonWord = if (isRateLimit) "rate-limited (429)" else "retired"
                    return ProviderTestResult(
                        provider = provider,
                        success = true,
                        httpCode = candRes.response.httpCode,
                        latencyMs = (nowMillisProvider() - candStart).coerceAtLeast(1L),
                        message = "$cleanModel $reasonWord — auto-switched to $candidateId • ${totalElapsed}ms",
                        finalModel = candidateId,
                        autoSwitchedFromModel = cleanModel
                    )
                }
            }
        }

        return ProviderTestResult(
            provider = provider,
            success = false,
            httpCode = http.httpCode.takeIf { it > 0 },
            latencyMs = initialElapsed,
            message = http.errorMessage ?: "Connection failed",
            finalModel = cleanModel
        )
    }

    private suspend fun sendConnectivityPing(cfg: CloudProviderConfig): ProviderInvokeResult {
        return invokeProvider(
            config = cfg,
            systemPrompt = "You are a connectivity test endpoint.",
            userPrompt = "Reply ONLY with JSON: {\"status\":\"ok\"}",
            imageBase64Jpeg = null,
            maxTokens = 32,
            timeoutMs = 10_000
        )
    }

    private data class HealedPredictionAttempt(
        val modelUsed: String,
        val invokeResult: ProviderInvokeResult
    )

    private suspend fun attemptAutoHealModelForPrediction(
        config: CloudProviderConfig,
        failedResponse: HttpTransportResponse,
        prompts: HybridVisionPromptPayload,
        imageBase64Jpeg: String?
    ): HealedPredictionAttempt? {
        if (!isModelRetiredOrNotFound(failedResponse)) return null
        val fetchRes = modelFetcher.fetchModels(config.provider, config.apiKey, useCache = false)
        val candidates = pickReplacementCandidates(
            provider = config.provider,
            failedModel = config.model,
            fetchedModels = fetchRes.models
        )
        for (candidateId in candidates.take(2)) {
            val res = invokeProvider(
                config = config.copy(model = candidateId),
                systemPrompt = prompts.systemPrompt,
                userPrompt = prompts.userPrompt,
                imageBase64Jpeg = imageBase64Jpeg,
                maxTokens = 450,
                timeoutMs = DEFAULT_VISION_TIMEOUT_MS
            )
            if (res.response.isSuccess && !res.extractedText.isNullOrBlank()) {
                return HealedPredictionAttempt(candidateId, res)
            }
        }
        return null
    }

    private fun pickReplacementCandidates(
        provider: AiProvider,
        failedModel: String,
        fetchedModels: List<FetchedAiModel>
    ): List<String> {
        val ordered = mutableListOf<String>()
        // Prioritize vision-capable / free / recommended live models first
        fetchedModels
            .filter { it.isVision && !it.id.equals(failedModel, ignoreCase = true) }
            .forEach { ordered.add(it.id) }
        fetchedModels
            .filter { !it.id.equals(failedModel, ignoreCase = true) && it.id !in ordered }
            .forEach { ordered.add(it.id) }

        modelFetcher.getRecommendedFallbackModels(provider)
            .filter { !it.id.equals(failedModel, ignoreCase = true) && it.id !in ordered }
            .forEach { ordered.add(it.id) }
        return ordered
    }

    internal fun isModelRetiredOrNotFound(response: HttpTransportResponse): Boolean {
        if (response.httpCode == 404) return true
        if (response.httpCode != 400) return false
        val combined = "${response.errorMessage.orEmpty()} ${response.body}".lowercase()
        val signals = listOf(
            "not found",
            "not supported for generatecontent",
            "deprecated",
            "retired",
            "decommissioned",
            "does not exist",
            "model_not_found",
            "unknown model",
            "invalid model",
            "no endpoints found"
        )
        return signals.any { combined.contains(it) }
    }

    fun clearCooldowns() {
        rateLimitedUntilMillis.clear()
    }

    private data class ProviderInvokeResult(
        val response: HttpTransportResponse,
        val extractedText: String?
    )

    private suspend fun invokeProvider(
        config: CloudProviderConfig,
        systemPrompt: String,
        userPrompt: String,
        imageBase64Jpeg: String?,
        maxTokens: Int,
        timeoutMs: Int
    ): ProviderInvokeResult {
        return when (config.provider) {
            AiProvider.GEMINI -> invokeGemini(config, systemPrompt, userPrompt, imageBase64Jpeg, maxTokens, timeoutMs)
            AiProvider.OPENROUTER -> invokeOpenAiCompatible(
                url = OPENROUTER_ENDPOINT,
                extraHeaders = mapOf(
                    "HTTP-Referer" to "https://github.com/movieshub881-glitch/chamet",
                    "X-Title" to "ChametAutoLogger"
                ),
                config = config,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                imageBase64Jpeg = imageBase64Jpeg,
                maxTokens = maxTokens,
                timeoutMs = timeoutMs,
                allowTextRetryOnImageRejection = false
            )
            AiProvider.GROQ -> invokeOpenAiCompatible(
                url = GROQ_ENDPOINT,
                extraHeaders = emptyMap(),
                config = config,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                imageBase64Jpeg = imageBase64Jpeg,
                maxTokens = maxTokens,
                timeoutMs = timeoutMs,
                allowTextRetryOnImageRejection = true
            )
            AiProvider.LOCAL_AI -> ProviderInvokeResult(
                HttpTransportResponse(0, "", "Local mode"),
                null
            )
        }
    }

    private suspend fun invokeGemini(
        config: CloudProviderConfig,
        systemPrompt: String,
        userPrompt: String,
        imageBase64Jpeg: String?,
        maxTokens: Int,
        timeoutMs: Int
    ): ProviderInvokeResult {
        val modelSlug = URLEncoder.encode(config.model, "UTF-8").replace("+", "%20")
        val encodedKey = URLEncoder.encode(config.apiKey, "UTF-8")
        val url = "$GEMINI_BASE_URL/$modelSlug:generateContent?key=$encodedKey"

        val userParts = mutableListOf<Map<String, Any?>>(
            mapOf("text" to userPrompt)
        )
        if (!imageBase64Jpeg.isNullOrBlank()) {
            userParts.add(
                mapOf(
                    "inlineData" to mapOf(
                        "mimeType" to "image/jpeg",
                        "data" to imageBase64Jpeg
                    )
                )
            )
        }

        val payloadMap = linkedMapOf<String, Any?>(
            "systemInstruction" to mapOf(
                "parts" to listOf(mapOf("text" to systemPrompt))
            ),
            "contents" to listOf(
                mapOf(
                    "role" to "user",
                    "parts" to userParts
                )
            ),
            "generationConfig" to mapOf(
                "temperature" to 0.2,
                "maxOutputTokens" to maxTokens,
                "responseMimeType" to "application/json"
            )
        )

        val response = transport.postJson(
            url = url,
            headers = emptyMap(),
            jsonBody = MiniJson.stringify(payloadMap),
            timeoutMs = timeoutMs
        )
        val extracted = if (response.isSuccess) extractGeminiText(response.body) else null
        return ProviderInvokeResult(response, extracted)
    }

    private suspend fun invokeOpenAiCompatible(
        url: String,
        extraHeaders: Map<String, String>,
        config: CloudProviderConfig,
        systemPrompt: String,
        userPrompt: String,
        imageBase64Jpeg: String?,
        maxTokens: Int,
        timeoutMs: Int,
        allowTextRetryOnImageRejection: Boolean
    ): ProviderInvokeResult {
        val headers = LinkedHashMap<String, String>().apply {
            put("Authorization", "Bearer ${config.apiKey}")
            putAll(extraHeaders)
        }

        val response = sendOpenAiRequest(
            url = url,
            headers = headers,
            model = config.model,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            imageBase64Jpeg = imageBase64Jpeg,
            maxTokens = maxTokens,
            timeoutMs = timeoutMs
        )

        // If user entered a text-only Groq model and API rejects image_url with HTTP 400, retry OCR+stats text-only
        if (allowTextRetryOnImageRejection &&
            !imageBase64Jpeg.isNullOrBlank() &&
            response.httpCode == 400
        ) {
            val textOnlyResponse = sendOpenAiRequest(
                url = url,
                headers = headers,
                model = config.model,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                imageBase64Jpeg = null,
                maxTokens = maxTokens,
                timeoutMs = timeoutMs
            )
            val text = if (textOnlyResponse.isSuccess) extractOpenAiText(textOnlyResponse.body) else null
            return ProviderInvokeResult(textOnlyResponse, text)
        }

        val extracted = if (response.isSuccess) extractOpenAiText(response.body) else null
        return ProviderInvokeResult(response, extracted)
    }

    private suspend fun sendOpenAiRequest(
        url: String,
        headers: Map<String, String>,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        imageBase64Jpeg: String?,
        maxTokens: Int,
        timeoutMs: Int
    ): HttpTransportResponse {
        val userContent: Any = if (!imageBase64Jpeg.isNullOrBlank()) {
            listOf(
                mapOf("type" to "text", "text" to userPrompt),
                mapOf(
                    "type" to "image_url",
                    "image_url" to mapOf("url" to "data:image/jpeg;base64,$imageBase64Jpeg")
                )
            )
        } else {
            userPrompt
        }

        val payloadMap = linkedMapOf<String, Any?>(
            "model" to model,
            "temperature" to 0.2,
            "max_tokens" to maxTokens,
            "messages" to listOf(
                mapOf("role" to "system", "content" to systemPrompt),
                mapOf("role" to "user", "content" to userContent)
            )
        )

        return transport.postJson(
            url = url,
            headers = headers,
            jsonBody = MiniJson.stringify(payloadMap),
            timeoutMs = timeoutMs
        )
    }

    companion object {
        const val GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        const val OPENROUTER_ENDPOINT = "https://openrouter.ai/api/v1/chat/completions"
        const val GROQ_ENDPOINT = "https://api.groq.com/openai/v1/chat/completions"

        const val RATE_LIMIT_COOLDOWN_MS = 60_000L
        private const val DEFAULT_VISION_TIMEOUT_MS = 14_000

        internal fun extractGeminiText(rawBody: String): String? {
            val root = MiniJson.parseObjectOrNull(rawBody) ?: return null
            val candidates = root["candidates"] as? List<*> ?: return null
            val first = candidates.firstOrNull() as? Map<*, *> ?: return null
            val content = first["content"] as? Map<*, *> ?: return null
            val parts = content["parts"] as? List<*> ?: return null
            val sb = StringBuilder()
            for (part in parts) {
                val partMap = part as? Map<*, *> ?: continue
                val text = partMap["text"]?.toString()
                if (!text.isNullOrBlank()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(text)
                }
            }
            return sb.toString().takeIf { it.isNotBlank() }
        }

        internal fun extractOpenAiText(rawBody: String): String? {
            val root = MiniJson.parseObjectOrNull(rawBody) ?: return null
            val choices = root["choices"] as? List<*> ?: return null
            val first = choices.firstOrNull() as? Map<*, *> ?: return null
            val message = first["message"] as? Map<*, *> ?: return null
            return when (val content = message["content"]) {
                is String -> content.takeIf { it.isNotBlank() }
                is List<*> -> {
                    content.mapNotNull { part ->
                        when (part) {
                            is Map<*, *> -> part["text"]?.toString()
                            is String -> part
                            else -> null
                        }
                    }.joinToString("\n").takeIf { it.isNotBlank() }
                }
                else -> null
            }
        }
    }
}
