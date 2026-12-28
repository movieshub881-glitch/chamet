package com.chamet.autologger.ai.cloud

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionAiResponseParserTest {

    @Test
    fun `parses markdown-fenced Vision JSON normalizing STOCK CAR vs CAR and summing to 100`() {
        val rawOutput = """
            Here is your analysis:
            ```json
            {
              "detectedTrack": "HIGHWAY",
              "detectedSlot": "2",
              "detectedCars": ["STOCK CAR", "CAR", "SPORTS CAR"],
              "predictedWinner": "STOCK CAR",
              "probabilities": {
                "STOCK CAR": 49,
                "CAR": 21,
                "SPORTS CAR": 30
              },
              "confidence": "HIGH",
              "reason": "HIGH slot 2 speed edge + STOCK 67% exact win rate"
            }
            ```
        """.trimIndent()

        val parsed = VisionAiResponseParser.parseModelJson(rawOutput)
        assertNotNull(parsed)
        val result = parsed!!

        assertEquals(TrackType.HIGH, result.detectedTrack)
        assertEquals(2, result.detectedSlot)
        assertEquals(
            listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SPORT),
            result.detectedCars
        )
        assertEquals(VehicleType.STOCK, result.predictedWinner)
        assertEquals("HIGH", result.confidence)
        assertEquals(100.0, result.probabilities.values.sum(), 0.01)
        assertEquals(49.0, result.probabilities[VehicleType.STOCK] ?: 0.0, 0.01)
        assertEquals(21.0, result.probabilities[VehicleType.CAR] ?: 0.0, 0.01)
        assertEquals(30.0, result.probabilities[VehicleType.SPORT] ?: 0.0, 0.01)
        assertTrue(result.reason.contains("HIGH"))
    }

    @Test
    fun `cross-fills missing lineup from OCR fallback and normalizes unscaled weights`() {
        val rawOutput = """
            {
              "detectedTrack": "DIRT",
              "detectedSlot": 3,
              "detectedCars": ["ORV"],
              "predictedWinner": "ORV",
              "probabilities": {"ORV": 6, "ATV": 3, "SUV": 1},
              "confidence": "MEDIUM",
              "reason": "DIRT traction edge"
            }
        """.trimIndent()

        val parsed = VisionAiResponseParser.parseModelJson(
            rawModelText = rawOutput,
            fallbackTrack = TrackType.DIRT,
            fallbackSlot = 3,
            fallbackLineup = listOf(VehicleType.ORV, VehicleType.ATV, VehicleType.SUV)
        )

        assertNotNull(parsed)
        val result = parsed!!
        assertEquals(listOf(VehicleType.ORV, VehicleType.ATV, VehicleType.SUV), result.detectedCars)
        assertEquals(60.0, result.probabilities[VehicleType.ORV] ?: 0.0, 0.01)
        assertEquals(30.0, result.probabilities[VehicleType.ATV] ?: 0.0, 0.01)
        assertEquals(10.0, result.probabilities[VehicleType.SUV] ?: 0.0, 0.01)
    }

    @Test
    fun `rejects non-json garbage cleanly`() {
        assertNull(VisionAiResponseParser.parseModelJson("Sorry, I cannot process this image."))
    }

    @Test
    fun `prompt builder includes historical DB win rates and local baseline`() {
        val history = listOf(
            RaceRound(
                id = 1,
                timestampMillis = 1_700_000_000_000L,
                formattedTimestamp = "2026-12-28 12:00:00",
                trackType = TrackType.BUMPY,
                trackSlot = 1,
                vehicle1 = VehicleType.MONSTER,
                vehicle2 = VehicleType.ORV,
                vehicle3 = VehicleType.CAR,
                winner = VehicleType.MONSTER
            )
        )
        val engine = AiScoringEngine()
        val baseline = engine.predict(
            trackType = TrackType.BUMPY,
            trackSlot = 1,
            candidates = listOf(VehicleType.MONSTER, VehicleType.ORV, VehicleType.CAR),
            history = history
        )

        val prompts = VisionAiPromptBuilder.buildPrompts(
            ocrTrack = TrackType.BUMPY,
            ocrSlot = 1,
            ocrLineup = listOf(VehicleType.MONSTER, VehicleType.ORV, VehicleType.CAR),
            rawOcrText = "BUMPY 1 | MONSTER ORV CAR",
            history = history,
            brainState = AiBrainState(),
            localPrediction = baseline
        )

        assertTrue(prompts.systemPrompt.contains("STOCK CAR"))
        assertTrue(prompts.userPrompt.contains("BUMPY"))
        assertTrue(prompts.userPrompt.contains("MONSTER: Exact 1/1"))
        assertTrue(prompts.userPrompt.contains("LOCAL BASELINE AI"))
    }
}
