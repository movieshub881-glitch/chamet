package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.data.importdata.BackupJsonCodec
import com.chamet.autologger.data.importdata.BackupParseResult
import com.chamet.autologger.data.importdata.RaceLogImporter
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.CouncilMemberRoundOutcome
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ui.HistoryFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CouncilConsensusEngineTest {

    private val scoringEngine = AiScoringEngine()

    @Test
    fun `unanimous 4 of 4 consensus produces HIGH agreement and sums probabilities to 100`() {
        val lineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        val localBaseline = scoringEngine.predict(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            candidates = lineup,
            history = emptyList(),
            brainState = AiBrainState()
        )
        val members = listOf(
            CouncilMemberResult(
                provider = AiProvider.LOCAL_AI,
                modelId = "local-6factor",
                status = CouncilMemberStatus.ACTIVE,
                topPick = VehicleType.STOCK,
                probabilities = mapOf(VehicleType.STOCK to 52.0, VehicleType.CAR to 28.0, VehicleType.SUV to 20.0),
                confidence = "MEDIUM",
                reason = "Exact 75% • Slot 67%"
            ),
            CouncilMemberResult(
                provider = AiProvider.GEMINI,
                modelId = "gemini-3.5-flash-lite",
                status = CouncilMemberStatus.ACTIVE,
                topPick = VehicleType.STOCK,
                probabilities = mapOf(VehicleType.STOCK to 66.0, VehicleType.CAR to 20.0, VehicleType.SUV to 14.0),
                confidence = "HIGH",
                reason = "Highway top speed favors STOCK"
            ),
            CouncilMemberResult(
                provider = AiProvider.OPENROUTER,
                modelId = "qwen/qwen2.5-vl-72b-instruct:free",
                status = CouncilMemberStatus.ACTIVE,
                topPick = VehicleType.STOCK,
                probabilities = mapOf(VehicleType.STOCK to 60.0, VehicleType.CAR to 25.0, VehicleType.SUV to 15.0),
                confidence = "HIGH",
                reason = "Slot 1 historical leader"
            ),
            CouncilMemberResult(
                provider = AiProvider.GROQ,
                modelId = "meta-llama/llama-4-scout-17b-16e-instruct",
                status = CouncilMemberStatus.ACTIVE,
                topPick = VehicleType.STOCK,
                probabilities = mapOf(VehicleType.STOCK to 64.0, VehicleType.CAR to 22.0, VehicleType.SUV to 14.0),
                confidence = "HIGH",
                reason = "Track momentum backs STOCK"
            )
        )

        val (consensus, enriched) = CouncilConsensusEngine.aggregateConsensus(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            lineup = lineup,
            members = members,
            accuracyStats = emptyMap(),
            localBaseline = localBaseline,
            brainState = AiBrainState()
        )

        assertEquals(VehicleType.STOCK, consensus.finalPick)
        assertEquals(4, consensus.agreeCount)
        assertEquals(4, consensus.activeResponderCount)
        assertEquals("4/4 Agree", consensus.agreementShortLabel)
        assertEquals("HIGH", consensus.confidenceTier)
        assertEquals("4/4 Agree • HIGH", consensus.consensusBadge)
        assertEquals(100.0, consensus.blendedProbabilities.values.sum(), 0.05)
        assertTrue(consensus.summaryLine.startsWith("Final: STOCK"))
        assertEquals(4, enriched.size)
    }

    @Test
    fun `split vote lowers tier to LOW while higher historical accuracy shifts trust weight`() {
        val lineup = listOf(VehicleType.ORV, VehicleType.SPORT, VehicleType.SUV)
        val localBaseline = scoringEngine.predict(
            trackType = TrackType.DIRT,
            trackSlot = 2,
            candidates = lineup,
            history = emptyList()
        )

        // Gemini has strong 18/20 track accuracy; Groq has weak 2/20 accuracy
        val accuracyStats = mapOf(
            AiProvider.GEMINI to ProviderAccuracyStat(AiProvider.GEMINI, 20, 18, 20, 18, 5, "gemini-3.5-flash-lite"),
            AiProvider.GROQ to ProviderAccuracyStat(AiProvider.GROQ, 20, 2, 20, 2, 0, "llama4-scout"),
            AiProvider.OPENROUTER to ProviderAccuracyStat(AiProvider.OPENROUTER, 10, 4, 10, 4, 0, "qwen-vl"),
            AiProvider.LOCAL_AI to ProviderAccuracyStat(AiProvider.LOCAL_AI, 10, 4, 10, 4, 0, "local")
        )

        val members = listOf(
            CouncilMemberResult(
                provider = AiProvider.LOCAL_AI,
                modelId = "local",
                status = CouncilMemberStatus.ACTIVE,
                topPick = VehicleType.SPORT,
                probabilities = mapOf(VehicleType.SPORT to 48.0, VehicleType.ORV to 32.0, VehicleType.SUV to 20.0),
                confidence = "MEDIUM"
            ),
            CouncilMemberResult(
                provider = AiProvider.GEMINI,
                modelId = "gemini-3.5-flash-lite",
                status = CouncilMemberStatus.ACTIVE,
                topPick = VehicleType.ORV,
                probabilities = mapOf(VehicleType.ORV to 78.0, VehicleType.SPORT to 12.0, VehicleType.SUV to 10.0),
                confidence = "HIGH",
                reason = "DIRT mud traction favors ORV strongly"
            ),
            CouncilMemberResult(
                provider = AiProvider.OPENROUTER,
                modelId = "qwen-vl",
                status = CouncilMemberStatus.ACTIVE,
                topPick = VehicleType.SUV,
                probabilities = mapOf(VehicleType.SUV to 42.0, VehicleType.ORV to 34.0, VehicleType.SPORT to 24.0),
                confidence = "MEDIUM"
            ),
            CouncilMemberResult(
                provider = AiProvider.GROQ,
                modelId = "llama4-scout",
                status = CouncilMemberStatus.ACTIVE,
                topPick = VehicleType.SPORT,
                probabilities = mapOf(VehicleType.SPORT to 46.0, VehicleType.SUV to 30.0, VehicleType.ORV to 24.0),
                confidence = "LOW"
            )
        )

        val (consensus, enriched) = CouncilConsensusEngine.aggregateConsensus(
            trackType = TrackType.DIRT,
            trackSlot = 2,
            lineup = lineup,
            members = members,
            accuracyStats = accuracyStats,
            localBaseline = localBaseline,
            brainState = AiBrainState()
        )

        val geminiWeight = enriched.first { it.provider == AiProvider.GEMINI }.trustWeightApplied
        val groqWeight = enriched.first { it.provider == AiProvider.GROQ }.trustWeightApplied
        assertTrue(
            "Expected Gemini ($geminiWeight) trust weight > Groq ($groqWeight) due to 90% vs 10% accuracy",
            geminiWeight > groqWeight
        )
        assertEquals(VehicleType.ORV, consensus.finalPick)
        assertEquals("LOW", consensus.confidenceTier)
        assertEquals("Split Vote", consensus.agreementShortLabel)
    }

    @Test
    fun `per-AI accuracy excludes OFFLINE outcomes and round-trips through copyable text, import, and JSON backup`() {
        val now = 1_735_500_000_000L
        val r1 = RaceRound(
            id = 1L,
            timestampMillis = now,
            formattedTimestamp = "2026-12-28 18:45:00",
            trackType = TrackType.HIGH,
            trackSlot = 1,
            vehicle1 = VehicleType.STOCK,
            vehicle2 = VehicleType.CAR,
            vehicle3 = VehicleType.SUV,
            winner = VehicleType.STOCK,
            predictedWinner = VehicleType.STOCK,
            predictedWinPercent = 62.5,
            predictionDetails = "STOCK 62.5% | CAR 22.5% | SUV 15.0%",
            hitMissStatus = "HIT",
            councilAgreement = "2/3 Agree • HIGH",
            councilSummary = "Final: STOCK (62%) — Agreed by Local & Gemini",
            memberOutcomes = listOf(
                CouncilMemberRoundOutcome("LOCAL_AI", "Local", "local", VehicleType.STOCK, 52.0, "ACTIVE", "HIT"),
                CouncilMemberRoundOutcome("GEMINI", "Gemini", "gemini-3.5-flash-lite", VehicleType.STOCK, 68.0, "ACTIVE", "HIT"),
                CouncilMemberRoundOutcome("OPENROUTER", "OpenRouter", "qwen-vl", null, 0.0, "RATE_LIMITED", "OFFLINE"),
                CouncilMemberRoundOutcome("GROQ", "Groq", "llama4-scout", VehicleType.CAR, 49.0, "ACTIVE", "MISS")
            )
        )

        val stats = CouncilConsensusEngine.computePerAiAccuracy(listOf(r1))
        assertEquals(1, stats[AiProvider.LOCAL_AI]!!.evaluatedCount)
        assertEquals(100.0, stats[AiProvider.LOCAL_AI]!!.accuracyPercent, 0.01)
        assertEquals(1, stats[AiProvider.GEMINI]!!.evaluatedCount)
        assertEquals(100.0, stats[AiProvider.GEMINI]!!.accuracyPercent, 0.01)
        assertEquals(0, stats[AiProvider.OPENROUTER]!!.evaluatedCount) // OFFLINE excluded cleanly
        assertEquals(1, stats[AiProvider.GROQ]!!.evaluatedCount)
        assertEquals(0.0, stats[AiProvider.GROQ]!!.accuracyPercent, 0.01)

        // Export text contains per-AI picks & Final Consensus and cleanly re-imports without error lines
        val exportedText = HistoryFragment.buildExportText(listOf(r1), AiBrainState(evaluatedCount = 1, correctCount = 1))
        assertTrue(exportedText.contains("Council Accuracy:"))
        assertTrue(exportedText.contains("Final Consensus: STOCK (62.5%) [2/3 Agree • HIGH]"))
        assertTrue(exportedText.contains("AI Picks: Local: STOCK (52%) HIT | Gemini: STOCK (68%) HIT | OpenRouter: Offline/Limit | Groq: CAR (49%) MISS"))

        val reimported = RaceLogImporter.prepareAndTrainImport(
            rawText = exportedText,
            existingRounds = emptyList(),
            currentBrain = AiBrainState(),
            trainAi = false
        )
        assertEquals(1, reimported.importedCount)
        assertEquals(0, reimported.failedLineCount)
        assertEquals(VehicleType.STOCK, reimported.roundsToInsert.first().winner)

        // JSON backup round-trip preserves memberOutcomes & councilSummary
        val backupJson = BackupJsonCodec.serializeBackup(listOf(r1), AiBrainState(evaluatedCount = 1, correctCount = 1))
        val parsed = BackupJsonCodec.parseBackup(backupJson)
        assertTrue(parsed is BackupParseResult.Success)
        val restoredRound = (parsed as BackupParseResult.Success).payload.rounds.first()
        assertEquals("2/3 Agree • HIGH", restoredRound.councilAgreement)
        assertEquals("Final: STOCK (62%) — Agreed by Local & Gemini", restoredRound.councilSummary)
        assertEquals(4, restoredRound.memberOutcomes.size)
        assertEquals("OFFLINE", restoredRound.memberOutcomes[2].hitMissStatus)
    }
}
