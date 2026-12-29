package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.data.importdata.BackupJsonCodec
import com.chamet.autologger.data.importdata.BackupParseResult
import com.chamet.autologger.data.importdata.RaceLogImporter
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.LocalModelAccuracyState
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
    fun `evaluateCouncil executes all 11 local models with Stacking Judge 100 percent consensus`() {
        val t0 = 1_735_400_000_000L
        val lineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        val history = (1..16).map { idx ->
            RaceRound(
                id = idx.toLong(),
                timestampMillis = t0 + idx * 60_000L,
                formattedTimestamp = "2026-12-28 10:00:00",
                trackType = TrackType.HIGH,
                trackSlot = 1,
                vehicle1 = VehicleType.STOCK,
                vehicle2 = VehicleType.CAR,
                vehicle3 = VehicleType.SUV,
                winner = VehicleType.STOCK
            )
        }

        val snapshot = CouncilConsensusEngine.evaluateCouncil(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            vehicles = lineup,
            history = history,
            brainState = AiBrainState(),
            aiScoringEngine = scoringEngine
        )

        assertEquals(11, snapshot.models.size)
        assertEquals(LocalAiModelId.entries, snapshot.models.map { it.modelId })
        snapshot.models.forEach { pred ->
            assertEquals("Expected ${pred.modelId} probs to sum to 100%", 100.0, pred.probabilities.values.sum(), 0.25)
            assertTrue("Expected non-blank reason for ${pred.modelId}", pred.reason.isNotBlank())
        }
        assertEquals(VehicleType.STOCK, snapshot.consensus.finalPick)
        assertTrue("Expected strong agreement >= 9/11, got ${snapshot.consensus.agreeCount}", snapshot.consensus.agreeCount >= 9)
        assertEquals("HIGH", snapshot.consensus.confidenceTier)
        assertTrue(snapshot.consensus.consensusBadge.contains("/11 Agree • HIGH"))
        assertTrue(snapshot.consensus.stackingJudgeNote.contains("Exact boost"))
        assertEquals(100.0, snapshot.consensus.blendedProbabilities.values.sum(), 0.25)
        assertEquals(11, snapshot.consensus.modelWeightsUsed.size)
        assertTrue(snapshot.totalElapsedMs < 1_000L)
    }

    @Test
    fun `stacking judge boosts ThompsonBot and BayesBot when history is sparse`() {
        val lineup = listOf(VehicleType.SUPER, VehicleType.CAR, VehicleType.ATV)
        val sparseSnapshot = CouncilConsensusEngine.evaluateCouncil(
            trackType = TrackType.HIGH,
            trackSlot = 2,
            vehicles = lineup,
            history = emptyList(),
            brainState = AiBrainState(),
            aiScoringEngine = scoringEngine
        )

        assertEquals(11, sparseSnapshot.models.size)
        assertTrue(sparseSnapshot.consensus.stackingJudgeNote.contains("Sparse boost"))
        val thWeight = sparseSnapshot.consensus.modelWeightsUsed[LocalAiModelId.THOMPSON_BOT]!!
        val bayesWeight = sparseSnapshot.consensus.modelWeightsUsed[LocalAiModelId.BAYES_BOT]!!
        val markovWeight = sparseSnapshot.consensus.modelWeightsUsed[LocalAiModelId.MARKOV_BOT]!!
        assertTrue("Expected ThompsonBot ($thWeight) > MarkovBot ($markovWeight) when sparse", thWeight > markovWeight)
        assertTrue("Expected BayesBot ($bayesWeight) > MarkovBot ($markovWeight) when sparse", bayesWeight > markovWeight)
    }

    @Test
    fun `meta weighting gives higher voting weight to higher-accuracy model leaderboard leaders`() {
        val brain = AiBrainState(
            modelStats = mapOf(
                LocalAiModelId.FOREST_BOT.id to LocalModelAccuracyState(evaluatedCount = 20, correctCount = 18, currentStreak = 5, bestStreak = 6),
                LocalAiModelId.ELO_BOT.id to LocalModelAccuracyState(evaluatedCount = 20, correctCount = 14, currentStreak = 2, bestStreak = 4),
                LocalAiModelId.PHYSICS_BOT.id to LocalModelAccuracyState(evaluatedCount = 20, correctCount = 2, currentStreak = 0, bestStreak = 1)
            )
        )

        val stats = CouncilConsensusEngine.computePerModelAccuracy(emptyList(), brain)
        val forestWeight = stats[LocalAiModelId.FOREST_BOT]!!.metaWeight
        val eloWeight = stats[LocalAiModelId.ELO_BOT]!!.metaWeight
        val physicsWeight = stats[LocalAiModelId.PHYSICS_BOT]!!.metaWeight

        assertTrue("Expected ForestBot ($forestWeight) > EloBot ($eloWeight)", forestWeight > eloWeight)
        assertTrue("Expected EloBot ($eloWeight) > PhysicsBot ($physicsWeight)", eloWeight > physicsWeight)

        val leaderboard = CouncilConsensusEngine.computeLeaderboard(emptyList(), brain)
        assertEquals(11, leaderboard.size)
        assertEquals(LocalAiModelId.FOREST_BOT, leaderboard[0].modelId)
        assertEquals(LocalAiModelId.ELO_BOT, leaderboard[1].modelId)
        assertEquals(LocalAiModelId.PHYSICS_BOT, leaderboard[2].modelId)
    }

    @Test
    fun `importing logs chronologically back-trains all 11 models, copyable text, and JSON backup`() {
        val logText = buildString {
            for (i in 1..8) {
                val minute = 10 + i
                appendLine("#$i | 28 Dec 2026, 10:$minute PM | DIRT 2 | ORV, ATV, STOCK CAR | WINNER: ORV")
            }
        }

        val imported = RaceLogImporter.prepareAndTrainImport(
            rawText = logText,
            existingRounds = emptyList(),
            currentBrain = AiBrainState(),
            trainAi = true,
            aiEngine = scoringEngine
        )

        assertEquals(8, imported.importedCount)
        assertEquals(0, imported.failedLineCount)
        assertEquals(8, imported.updatedBrain.evaluatedCount)

        // All 11 local AI models must have updated evaluated stats in brain.modelStats
        for (modelId in LocalAiModelId.entries) {
            val st = imported.updatedBrain.modelStats[modelId.id]
            assertEquals("Expected 8 evaluated rounds for ${modelId.displayName}", 8, st?.evaluatedCount)
        }

        val lastRound = imported.roundsToInsert.last()
        assertEquals(11, lastRound.memberOutcomes.size)
        val exportedText = HistoryFragment.buildExportText(imported.roundsToInsert.reversed(), imported.updatedBrain)
        assertTrue(exportedText.contains("11-AI Accuracy:"))
        assertTrue(exportedText.contains("PatternBot:"))
        assertTrue(exportedText.contains("ForestBot:"))
        assertTrue(exportedText.contains("BoostBot:"))
        assertTrue(exportedText.contains("ThompsonBot:"))
        assertTrue(exportedText.contains("PlackettBot:"))
        assertTrue(exportedText.contains("MarkovBot:"))

        // Re-importing formatted export skips duplicates cleanly and preserves no failed lines
        val reimported = RaceLogImporter.prepareAndTrainImport(
            rawText = exportedText,
            existingRounds = imported.roundsToInsert,
            currentBrain = imported.updatedBrain,
            trainAi = false
        )
        assertEquals(0, reimported.importedCount)
        assertEquals(8, reimported.duplicateCount)
        assertEquals(0, reimported.failedLineCount)

        // JSON backup round-trip preserves schema v3 brainState.modelStats & 11 memberOutcomes
        val json = BackupJsonCodec.serializeBackup(imported.roundsToInsert, imported.updatedBrain)
        val parsed = BackupJsonCodec.parseBackup(json)
        assertTrue(parsed is BackupParseResult.Success)
        val payload = (parsed as BackupParseResult.Success).payload
        assertEquals(3, payload.schemaVersion)
        assertEquals(11, payload.brainState?.modelStats?.size)
        assertEquals(11, payload.rounds.last().memberOutcomes.size)
    }
}
