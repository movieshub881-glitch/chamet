package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.cloud.CloudHttpTransport
import com.chamet.autologger.ai.cloud.CloudProviderConfig
import com.chamet.autologger.ai.cloud.HttpTransportResponse
import com.chamet.autologger.ai.cloud.MiniJson
import com.chamet.autologger.ai.cloud.MultiProviderAiManager
import com.chamet.autologger.ai.cloud.VisionAiPromptBuilder
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.FrameStatus
import com.chamet.autologger.ocr.ParsedOcrFrame
import com.chamet.autologger.ocr.RaceSessionTracker
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiAICouncilManagerTest {

    private class DelayedParallelTransport(
        private val getHandler: (url: String) -> HttpTransportResponse = { HttpTransportResponse(404, "", "No GET") },
        private val postHandler: suspend (url: String, body: String) -> HttpTransportResponse
    ) : CloudHttpTransport {
        override suspend fun getJson(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int
        ): HttpTransportResponse = getHandler(url)

        override suspend fun postJson(
            url: String,
            headers: Map<String, String>,
            jsonBody: String,
            timeoutMs: Int
        ): HttpTransportResponse = postHandler(url, jsonBody)
    }

    private fun visionPayload(pick: String, pickPct: Double, reason: String): String {
        val cars = listOf("STOCK", "CAR", "SUV")
        val rem = (100.0 - pickPct) / 2.0
        val probs = cars.associateWith { if (it == pick) pickPct else rem }
        return MiniJson.stringify(
            mapOf(
                "detectedTrack" to "HIGH",
                "detectedSlot" to 1,
                "detectedCars" to cars,
                "predictedWinner" to pick,
                "probabilities" to probs,
                "confidence" to "HIGH",
                "reason" to reason
            )
        )
    }

    @Test
    fun `runs all enabled AIs in parallel, isolates 429 and timeout without blocking, and streams progressive updates`() = runBlocking {
        val transport = DelayedParallelTransport { url, _ ->
            when {
                url.contains("generativelanguage.googleapis.com") -> {
                    delay(120L)
                    val text = MiniJson.stringify(visionPayload("STOCK", 66.0, "Smooth highway suits STOCK gearing"))
                    HttpTransportResponse(200, """{"candidates":[{"content":{"parts":[{"text":$text}]}}]}""")
                }
                url.contains("openrouter.ai") -> {
                    delay(40L)
                    HttpTransportResponse(429, """{"error":{"message":"Free quota hit"}}""", "HTTP 429")
                }
                url.contains("api.groq.com") -> {
                    delay(5000L) // Exceeds perProviderTimeoutMs to test non-blocking timeout isolation
                    HttpTransportResponse(200, "{}")
                }
                else -> HttpTransportResponse(500, "", "Unknown URL")
            }
        }

        val multiProvider = MultiProviderAiManager(transport = transport)
        val councilManager = MultiAICouncilManager(multiProvider)
        val scoringEngine = AiScoringEngine()
        val lineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        val localBaseline = scoringEngine.predict(TrackType.HIGH, 1, lineup, emptyList())
        val prompts = VisionAiPromptBuilder.buildPrompts(
            ocrTrack = TrackType.HIGH,
            ocrSlot = 1,
            ocrLineup = lineup,
            rawOcrText = "HIGH 1 | STOCK CAR SUV",
            history = emptyList(),
            brainState = AiBrainState(),
            localPrediction = localBaseline
        )
        val configs = listOf(
            CloudProviderConfig(AiProvider.GEMINI, true, "gem-key", "gemini-3.5-flash-lite"),
            CloudProviderConfig(AiProvider.OPENROUTER, true, "or-key", "qwen/qwen2.5-vl-72b-instruct:free"),
            CloudProviderConfig(AiProvider.GROQ, true, "groq-key", "meta-llama/llama-4-scout-17b-16e-instruct")
        )

        val updates = mutableListOf<CouncilAnalysisSnapshot>()
        val finalSnapshot = councilManager.runCouncilParallel(
            roundSignature = "HIGH-1-STOCK,CAR,SUV",
            prompts = prompts,
            imageBase64Jpeg = "ZmFrZQ==",
            configs = configs,
            cloudEnabled = true,
            primaryMode = AiProvider.GEMINI,
            fallbackTrack = TrackType.HIGH,
            fallbackSlot = 1,
            fallbackLineup = lineup,
            history = emptyList(),
            brainState = AiBrainState(),
            localPrediction = localBaseline,
            aiEngine = scoringEngine,
            perProviderTimeoutMs = 350L,
            onSnapshotUpdate = { snap -> updates.add(snap) }
        )

        assertNotNull(finalSnapshot)
        val settled = finalSnapshot!!
        assertTrue(settled.isSettled)

        // Initial emission had cloud AIs in THINKING state
        val initialThinking = updates.first()
        assertFalse(initialThinking.isSettled)
        assertEquals(CouncilMemberStatus.ACTIVE, initialThinking.memberFor(AiProvider.LOCAL_AI)!!.status)
        assertEquals(CouncilMemberStatus.THINKING, initialThinking.memberFor(AiProvider.GEMINI)!!.status)

        // Final settled snapshot reflects Gemini ACTIVE, OpenRouter RATE_LIMITED, Groq ERROR/Timeout
        assertEquals(CouncilMemberStatus.ACTIVE, settled.memberFor(AiProvider.LOCAL_AI)!!.status)
        assertEquals(CouncilMemberStatus.ACTIVE, settled.memberFor(AiProvider.GEMINI)!!.status)
        assertEquals(CouncilMemberStatus.RATE_LIMITED, settled.memberFor(AiProvider.OPENROUTER)!!.status)
        assertEquals(CouncilMemberStatus.ERROR, settled.memberFor(AiProvider.GROQ)!!.status)
        assertTrue(settled.memberFor(AiProvider.GROQ)!!.isOfflineOrLimited)
        assertTrue(settled.memberFor(AiProvider.OPENROUTER)!!.statusDetail.contains("Offline / Limit"))

        // Settled consensus only averages active responders (Local + Gemini = 2)
        assertEquals(2, settled.consensus.activeResponderCount)
    }

    @Test
    fun `sessionTracker preserves parallel council outcomes and logs per-AI HIT MISS on race completion`() = runBlocking {
        val geminiPayload = MiniJson.stringify(visionPayload("STOCK", 68.0, "STOCK dominates flat highway"))
        val groqPayload = MiniJson.stringify(visionPayload("STOCK", 60.0, "High speed advantage"))

        val transport = DelayedParallelTransport { url, _ ->
            when {
                url.contains("generativelanguage.googleapis.com") ->
                    HttpTransportResponse(200, """{"candidates":[{"content":{"parts":[{"text":$geminiPayload}]}}]}""")
                url.contains("api.groq.com") ->
                    HttpTransportResponse(200, """{"choices":[{"message":{"content":$groqPayload}}]}""")
                else ->
                    HttpTransportResponse(429, "", "HTTP 429")
            }
        }

        val engine = AiScoringEngine()
        val councilManager = MultiAICouncilManager(MultiProviderAiManager(transport))
        val tracker = RaceSessionTracker(engine)
        val lineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)

        // Confirm pre-race via 2 OCR frames
        val pre = ParsedOcrFrame(TrackType.HIGH, 1, lineup, null, "HIGH 1")
        tracker.processFrame(pre, emptyList(), AiBrainState(), isAutoCapture = true, nowMillis = 1_000L)
        val preReady = tracker.processFrame(pre, emptyList(), AiBrainState(), isAutoCapture = true, nowMillis = 4_000L)
        assertEquals(FrameStatus.LIVE_PREDICTION_READY, preReady.status)

        val snapshot = councilManager.runCouncilParallel(
            roundSignature = "HIGH-1-STOCK,CAR,SUV",
            prompts = VisionAiPromptBuilder.buildPrompts(
                TrackType.HIGH,
                1,
                lineup,
                "HIGH 1",
                emptyList(),
                AiBrainState(),
                preReady.prediction
            ),
            imageBase64Jpeg = "ZmFrZQ==",
            configs = listOf(
                CloudProviderConfig(AiProvider.GEMINI, true, "g", "gemini-3.5-flash-lite"),
                CloudProviderConfig(AiProvider.OPENROUTER, true, "o", "qwen:free"),
                CloudProviderConfig(AiProvider.GROQ, true, "q", "llama4")
            ),
            cloudEnabled = true,
            primaryMode = AiProvider.GEMINI,
            fallbackTrack = TrackType.HIGH,
            fallbackSlot = 1,
            fallbackLineup = lineup,
            history = emptyList(),
            brainState = AiBrainState(),
            localPrediction = preReady.prediction
        )!!

        val merged = tracker.applyCouncilSnapshot(snapshot)!!
        assertEquals(VehicleType.STOCK, merged.prediction!!.topPick!!.vehicle)

        // Simulate next auto-capture 3s tick BEFORE race end: consensus prediction must remain intact!
        val midRaceTick = tracker.processFrame(pre, emptyList(), AiBrainState(), isAutoCapture = true, nowMillis = 7_000L)
        assertNotNull(midRaceTick.councilSnapshot)
        assertEquals(merged.prediction!!.agreementBadge, midRaceTick.prediction!!.agreementBadge)

        // Actual winner arrives: STOCK wins
        val winFrame = ParsedOcrFrame(null, null, emptyList(), VehicleType.STOCK, "STOCK CAR\nYOU LOSE", hasOutcomeBanner = true)
        val logged = tracker.processFrame(winFrame, emptyList(), AiBrainState(), isAutoCapture = true, nowMillis = 10_000L)
        assertEquals(FrameStatus.ROUND_LOGGED, logged.status)
        val savedRound = logged.loggedRound!!
        assertEquals("HIT", savedRound.hitMissStatus)
        assertEquals(4, savedRound.memberOutcomes.size)

        val geminiOutcome = savedRound.memberOutcomes.first { it.providerId == AiProvider.GEMINI.id }
        val groqOutcome = savedRound.memberOutcomes.first { it.providerId == AiProvider.GROQ.id }
        val orOutcome = savedRound.memberOutcomes.first { it.providerId == AiProvider.OPENROUTER.id }
        assertEquals("HIT", geminiOutcome.hitMissStatus)
        assertEquals("HIT", groqOutcome.hitMissStatus)
        assertEquals("OFFLINE", orOutcome.hitMissStatus)
    }

    @Test
    fun `auto-heals HTTP 404 model cleanly during parallel council execution`() = runBlocking {
        var healedModelReported: Pair<AiProvider, String>? = null
        val modelsJson = """
            {
              "models": [
                {
                  "name": "models/gemini-3.5-flash-lite",
                  "displayName": "Gemini 3.5 Flash-Lite",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()
        val healedPayload = MiniJson.stringify(visionPayload("STOCK", 63.0, "Auto-healed model vision"))

        val transport = DelayedParallelTransport(
            getHandler = { url ->
                if (url.contains("v1beta/models?key=")) {
                    HttpTransportResponse(200, modelsJson)
                } else {
                    HttpTransportResponse(404, "", "Not found")
                }
            },
            postHandler = { url, _ ->
                if (url.contains("gemini-2.5-flash:generateContent")) {
                    HttpTransportResponse(404, """{"error":{"message":"retired"}}""", "HTTP 404")
                } else {
                    HttpTransportResponse(200, """{"candidates":[{"content":{"parts":[{"text":$healedPayload}]}}]}""")
                }
            }
        )

        val councilManager = MultiAICouncilManager(MultiProviderAiManager(transport))
        val lineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        val local = AiScoringEngine().predict(TrackType.HIGH, 1, lineup, emptyList())

        val snapshot = councilManager.runCouncilParallel(
            roundSignature = "HIGH-1-STOCK,CAR,SUV",
            prompts = VisionAiPromptBuilder.buildPrompts(TrackType.HIGH, 1, lineup, "HIGH 1", emptyList(), AiBrainState(), local),
            imageBase64Jpeg = "ZmFrZQ==",
            configs = listOf(CloudProviderConfig(AiProvider.GEMINI, true, "gem-key", "gemini-2.5-flash")),
            cloudEnabled = true,
            primaryMode = AiProvider.GEMINI,
            fallbackTrack = TrackType.HIGH,
            fallbackSlot = 1,
            fallbackLineup = lineup,
            history = emptyList(),
            brainState = AiBrainState(),
            localPrediction = local,
            onModelAutoHealed = { p, m -> healedModelReported = p to m }
        )!!

        val gem = snapshot.memberFor(AiProvider.GEMINI)!!
        assertEquals(CouncilMemberStatus.ACTIVE, gem.status)
        assertEquals("gemini-3.5-flash-lite", gem.modelId)
        assertEquals("gemini-2.5-flash", gem.autoHealedFromModel)
        assertEquals(AiProvider.GEMINI to "gemini-3.5-flash-lite", healedModelReported)
    }
}
