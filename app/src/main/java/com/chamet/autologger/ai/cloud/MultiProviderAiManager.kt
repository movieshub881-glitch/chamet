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
    val latencyMs: Long
)

sealed class HybridCloudOutcome {
    data class CloudSuccess(
        val provider: AiProvider,
        val modelUsed: String,
        val prediction: ParsedVisionPrediction,
        val latencyMs: Long,
        val attempts: List<ProviderAttemptLog>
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
    val message: String
)

class MultiProviderAiManager(
    private val transport: CloudHttpTransport = HttpUrlConnectionTransport(),
    private val nowMillisProvider: () -> Long = { System.currentTimeMillis() }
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
        val activeNonCooled = ordered.filter { cfg ->
            val until = rateLimitedUntilMillis[cfg.provider] ?: 0L
            nowMillis >= until
        }
        return activeNonCooled
    }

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
            val callResult = invokeProvider(
                config = cfg,
                systemPrompt = prompts.systemPrompt,
                userPrompt = prompts.userPrompt,
                imageBase64Jpeg = imageBase64Jpeg,
                maxTokens = 450,
                timeoutMs = DEFAULT_VISION_TIMEOUT_MS
            )
            val latency = (nowMillisProvider() - start).coerceAtLeast(1L)

            val response = callResult.response
            if (response.isRateLimited) {
                rateLimitedUntilMillis[cfg.provider] =
                    nowMillisProvider() + RATE_LIMIT_COOLDOWN_MS
                attempts.add(
                    ProviderAttemptLog(
                        provider = cfg.provider,
                        succeeded = false,
                        httpCode = 429,
                        detail = "Rate limit HTTP 429 -> cooldown 60s",
                        latencyMs = latency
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
                        latencyMs = latency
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
                        latencyMs = latency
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
                        latencyMs = latency
                    )
                )
                continue
            }

            // Clear any prior rate-limit cooldown on clean success
            rateLimitedUntilMillis.remove(cfg.provider)
            attempts.add(
                ProviderAttemptLog(
                    provider = cfg.provider,
                    succeeded = true,
                    httpCode = response.httpCode,
                    detail = "OK (${cfg.model})",
                    latencyMs = latency
                )
            )
            return HybridCloudOutcome.CloudSuccess(
                provider = cfg.provider,
                modelUsed = cfg.model,
                prediction = parsed,
                latencyMs = latency,
                attempts = attempts
            )
        }

        val lastReason = attempts.lastOrNull()?.detail ?: "All cloud providers failed"
        return HybridCloudOutcome.FallbackLocal(
            attempts = attempts,
            reason = "Fallback to Local AI ($lastReason)"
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
                message = "Enter an API key first."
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
        val res = invokeProvider(
            config = cfg,
            systemPrompt = "You are a connectivity test endpoint.",
            userPrompt = "Reply ONLY with JSON: {\"status\":\"ok\"}",
            imageBase64Jpeg = null,
            maxTokens = 32,
            timeoutMs = 10_000
        )
        val elapsed = (nowMillisProvider() - start).coerceAtLeast(1L)
        val http = res.response

        if (http.isSuccess) {
            rateLimitedUntilMillis.remove(provider)
            return ProviderTestResult(
                provider = provider,
                success = true,
                httpCode = http.httpCode,
                latencyMs = elapsed,
                message = "Connected OK (${elapsed}ms) • Model: $cleanModel"
            )
        }

        return ProviderTestResult(
            provider = provider,
            success = false,
            httpCode = http.httpCode.takeIf { it > 0 },
            latencyMs = elapsed,
            message = http.errorMessage ?: "Connection failed"
        )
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
