package com.chamet.autologger.ai.cloud

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.RaceSessionTracker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiProviderAiManagerTest {

    private class FakeTransport(
        private val getHandler: (url: String, headers: Map<String, String>) -> HttpTransportResponse = { _, _ ->
            HttpTransportResponse(404, "", "No GET mock")
        },
        private val handler: (url: String, headers: Map<String, String>, body: String) -> HttpTransportResponse
    ) : CloudHttpTransport {
        val requestedUrls = mutableListOf<String>()
        val requestedBodies = mutableListOf<String>()

        override suspend fun getJson(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int
        ): HttpTransportResponse {
            requestedUrls.add("GET:$url")
            return getHandler(url, headers)
        }

        override suspend fun postJson(
            url: String,
            headers: Map<String, String>,
            jsonBody: String,
            timeoutMs: Int
        ): HttpTransportResponse {
            requestedUrls.add(url)
            requestedBodies.add(jsonBody)
            return handler(url, headers, jsonBody)
        }
    }

    private fun validVisionJson(winner: String = "STOCK", probStock: Double = 55.0): String {
        return """
            {
              "detectedTrack": "HIGH",
              "detectedSlot": 1,
              "detectedCars": ["STOCK CAR", "CAR", "SUV"],
              "predictedWinner": "$winner",
              "probabilities": {"STOCK": $probStock, "CAR": 25.0, "SUV": ${100.0 - 25.0 - probStock}},
              "confidence": "HIGH",
              "reason": "Highway top-end speed + exact slot rate"
            }
        """.trimIndent()
    }

    @Test
    fun `falls back automatically from Gemini 429 and OpenRouter timeout to Groq and caches 429 cooldown`() = runBlocking {
        var nowMillis = 1_000_000L
        val transport = FakeTransport { url, _, _ ->
            when {
                url.contains("generativelanguage.googleapis.com") -> {
                    HttpTransportResponse(429, """{"error":{"message":"Quota exceeded"}}""", "HTTP 429")
                }
                url.contains("openrouter.ai") -> {
                    HttpTransportResponse(408, "", "Request timeout", isTimeout = true)
                }
                url.contains("api.groq.com") -> {
                    val escaped = MiniJson.stringify(validVisionJson("STOCK", 58.0))
                    HttpTransportResponse(
                        200,
                        """{"choices":[{"message":{"content":$escaped}}]}"""
                    )
                }
                else -> HttpTransportResponse(500, "", "Unknown URL")
            }
        }

        val manager = MultiProviderAiManager(
            transport = transport,
            nowMillisProvider = { nowMillis }
        )
        val configs = listOf(
            CloudProviderConfig(AiProvider.GEMINI, true, "gem-key", "gemini-3.5-flash-lite"),
            CloudProviderConfig(AiProvider.OPENROUTER, true, "or-key", "qwen/qwen2.5-vl-72b-instruct:free"),
            CloudProviderConfig(AiProvider.GROQ, true, "groq-key", "meta-llama/llama-4-scout-17b-16e-instruct")
        )
        val prompts = VisionAiPromptBuilder.buildPrompts(
            ocrTrack = TrackType.HIGH,
            ocrSlot = 1,
            ocrLineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV),
            rawOcrText = "HIGH 1 | STOCK CAR SUV",
            history = emptyList(),
            brainState = AiBrainState(),
            localPrediction = null
        )

        val outcome = manager.analyzeRaceWithFallback(
            prompts = prompts,
            imageBase64Jpeg = "ZmFrZS1qcGVn",
            configs = configs,
            primaryProvider = AiProvider.GEMINI,
            fallbackTrack = TrackType.HIGH,
            fallbackSlot = 1,
            fallbackLineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        )

        assertTrue(outcome is HybridCloudOutcome.CloudSuccess)
        val success = outcome as HybridCloudOutcome.CloudSuccess
        assertEquals(AiProvider.GROQ, success.provider)
        assertEquals(VehicleType.STOCK, success.prediction.predictedWinner)
        assertEquals(3, success.attempts.size)
        assertEquals(429, success.attempts[0].httpCode)

        // Within 60s cooldown, Gemini must be skipped cleanly
        nowMillis += 10_000L
        val nextChain = manager.resolveOrderedCloudChain(configs, AiProvider.GEMINI, nowMillis)
        assertFalse(nextChain.any { it.provider == AiProvider.GEMINI })
        assertEquals(AiProvider.OPENROUTER, nextChain.first().provider)

        // After 60s cooldown expires, Gemini re-enters as primary
        nowMillis += 60_000L
        val recoveredChain = manager.resolveOrderedCloudChain(configs, AiProvider.GEMINI, nowMillis)
        assertEquals(AiProvider.GEMINI, recoveredChain.first().provider)
    }

    @Test
    fun `falls back gracefully to Local AI when all cloud providers fail`() = runBlocking {
        val transport = FakeTransport { _, _, _ ->
            HttpTransportResponse(0, "", "No internet connection", isNetworkError = true)
        }
        val manager = MultiProviderAiManager(transport)
        val configs = listOf(
            CloudProviderConfig(AiProvider.GEMINI, true, "gem-key", "gemini-3.5-flash-lite"),
            CloudProviderConfig(AiProvider.GROQ, true, "groq-key", "meta-llama/llama-4-scout-17b-16e-instruct")
        )
        val prompts = HybridVisionPromptPayload("sys", "usr")

        val outcome = manager.analyzeRaceWithFallback(
            prompts = prompts,
            imageBase64Jpeg = "ZmFrZQ==",
            configs = configs,
            primaryProvider = AiProvider.GEMINI,
            fallbackTrack = TrackType.DIRT,
            fallbackSlot = 2,
            fallbackLineup = listOf(VehicleType.ORV, VehicleType.ATV, VehicleType.MOTOR)
        )

        assertTrue(outcome is HybridCloudOutcome.FallbackLocal)
        val fallback = outcome as HybridCloudOutcome.FallbackLocal
        assertEquals(2, fallback.attempts.size)
        assertTrue(fallback.reason.contains("Local AI"))
    }

    @Test
    fun `groq retries text-only OCR plus stats automatically when vision HTTP 400 is returned`() = runBlocking {
        var groqCallCount = 0
        val transport = FakeTransport { url, _, body ->
            if (url.contains("api.groq.com")) {
                groqCallCount++
                if (groqCallCount == 1) {
                    assertTrue(body.contains("image_url"))
                    HttpTransportResponse(400, """{"error":{"message":"Model does not support image input"}}""", "HTTP 400")
                } else {
                    assertFalse(body.contains("image_url"))
                    val escaped = MiniJson.stringify(validVisionJson("STOCK", 52.0))
                    HttpTransportResponse(200, """{"choices":[{"message":{"content":$escaped}}]}""")
                }
            } else {
                HttpTransportResponse(500, "", "Unexpected")
            }
        }
        val manager = MultiProviderAiManager(transport)
        val configs = listOf(
            CloudProviderConfig(AiProvider.GROQ, true, "groq-key", "llama-3.3-70b-versatile")
        )

        val outcome = manager.analyzeRaceWithFallback(
            prompts = HybridVisionPromptPayload("sys", "usr"),
            imageBase64Jpeg = "ZmFrZS1pbWFnZQ==",
            configs = configs,
            primaryProvider = AiProvider.GROQ,
            fallbackTrack = TrackType.HIGH,
            fallbackSlot = 1,
            fallbackLineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        )

        assertTrue(outcome is HybridCloudOutcome.CloudSuccess)
        assertEquals(2, groqCallCount)
    }

    @Test
    fun `testProviderConnection reports success and HTTP error details accurately`() = runBlocking {
        val transport = FakeTransport { url, _, _ ->
            if (url.contains("bad-key")) {
                HttpTransportResponse(401, """{"error":{"message":"Invalid API key"}}""", "HTTP 401: Invalid API key")
            } else {
                HttpTransportResponse(200, """{"candidates":[{"content":{"parts":[{"text":"{\"status\":\"ok\"}"}]}}]}""")
            }
        }
        val manager = MultiProviderAiManager(transport)

        val bad = manager.testProviderConnection(AiProvider.GEMINI, "bad-key", "gemini-3.5-flash-lite")
        assertFalse(bad.success)
        assertEquals(401, bad.httpCode)
        assertTrue(bad.message.contains("401"))

        val ok = manager.testProviderConnection(AiProvider.GEMINI, "good-key", "gemini-3.5-flash-lite")
        assertTrue(ok.success)
        assertEquals(200, ok.httpCode)
        assertTrue(ok.message.contains("Connected"))
        assertTrue(ok.message.contains("gemini-3.5-flash-lite"))
    }

    @Test
    fun `auto-heals retired HTTP 404 model during live race analysis and testProviderConnection`() = runBlocking {
        val geminiModelsListJson = """
            {
              "models": [
                {
                  "name": "models/gemini-3.5-flash-lite",
                  "displayName": "Gemini 3.5 Flash-Lite",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.6-flash",
                  "displayName": "Gemini 3.6 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()

        val transport = FakeTransport(
            getHandler = { url, _ ->
                if (url.contains("generativelanguage.googleapis.com/v1beta/models?key=")) {
                    HttpTransportResponse(200, geminiModelsListJson)
                } else {
                    HttpTransportResponse(404, "", "Not mocked")
                }
            },
            handler = { url, _, _ ->
                when {
                    url.contains("gemini-2.5-flash:generateContent") -> {
                        HttpTransportResponse(404, """{"error":{"message":"models/gemini-2.5-flash is not found"}}""", "HTTP 404")
                    }
                    url.contains("gemini-3.5-flash-lite:generateContent") -> {
                        val escaped = MiniJson.stringify(validVisionJson("STOCK", 61.0))
                        HttpTransportResponse(200, """{"candidates":[{"content":{"parts":[{"text":$escaped}]}}]}""")
                    }
                    else -> HttpTransportResponse(500, "", "Unexpected model")
                }
            }
        )

        val manager = MultiProviderAiManager(transport)
        val testHeal = manager.testProviderConnection(AiProvider.GEMINI, "gem-key", "gemini-2.5-flash")
        assertTrue(testHeal.success)
        assertEquals("gemini-3.5-flash-lite", testHeal.finalModel)
        assertEquals("gemini-2.5-flash", testHeal.autoSwitchedFromModel)
        assertTrue(testHeal.message.contains("auto-switched to gemini-3.5-flash-lite"))

        val outcome = manager.analyzeRaceWithFallback(
            prompts = HybridVisionPromptPayload("sys", "usr"),
            imageBase64Jpeg = "ZmFrZQ==",
            configs = listOf(CloudProviderConfig(AiProvider.GEMINI, true, "gem-key", "gemini-2.5-flash")),
            primaryProvider = AiProvider.GEMINI,
            fallbackTrack = TrackType.HIGH,
            fallbackSlot = 1,
            fallbackLineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        )

        assertTrue(outcome is HybridCloudOutcome.CloudSuccess)
        val healed = outcome as HybridCloudOutcome.CloudSuccess
        assertEquals(AiProvider.GEMINI, healed.provider)
        assertEquals("gemini-3.5-flash-lite", healed.modelUsed)
        assertEquals("gemini-2.5-flash", healed.autoHealedFromModel)
        assertTrue(healed.statusNote!!.contains("gemini-2.5-flash retired"))
    }

    @Test
    fun `sessionTracker applyCloudVisionPrediction updates HUD state and supports AI brain learning on win`() {
        val engine = AiScoringEngine()
        val tracker = RaceSessionTracker(engine)
        val cloudPred = ParsedVisionPrediction(
            detectedTrack = TrackType.HIGH,
            detectedSlot = 2,
            detectedCars = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV),
            predictedWinner = VehicleType.STOCK,
            probabilities = mapOf(
                VehicleType.STOCK to 56.0,
                VehicleType.CAR to 24.0,
                VehicleType.SUV to 20.0
            ),
            confidence = "HIGH",
            reason = "Smooth highway straightaway + STOCK 65% slot rate"
        )

        val merged = tracker.applyCloudVisionPrediction(
            cloudPrediction = cloudPred,
            providerBadgeName = AiProvider.GEMINI.badgeName,
            history = emptyList(),
            brainState = AiBrainState(),
            providerModel = "gemini-3.5-flash-lite"
        )
        assertNotNull(merged)
        assertEquals("Gemini", merged!!.prediction!!.providerName)
        assertEquals("gemini-3.5-flash-lite", merged.prediction!!.providerModel)
        assertEquals("HIGH", merged.prediction!!.confidenceLabel)
        assertEquals(VehicleType.STOCK, merged.prediction!!.topPick!!.vehicle)

        val logged = tracker.logManualWinner(
            winner = VehicleType.STOCK,
            history = emptyList(),
            brainState = AiBrainState()
        )
        assertNotNull(logged)
        assertEquals("HIT", logged!!.loggedRound!!.hitMissStatus)
        assertEquals(1, logged.updatedBrainState!!.evaluatedCount)
        assertEquals(1, logged.updatedBrainState!!.correctCount)
    }
}
