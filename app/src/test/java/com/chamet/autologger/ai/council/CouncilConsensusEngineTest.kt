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
    fun `evaluateCouncil executes all 6 local models synchronously with blended 100 percent consensus`() {
        val t0 = 1_735_400_000_000L
        val lineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        val history = (1..12).map { idx ->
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

        assertEquals(6, snapshot.models.size)
        assertEquals(LocalAiModelId.entries, snapshot.models.map { it.modelId })
        snapshot.models.forEach { pred ->
            assertEquals(100.0, pred.probabilities.values.sum(), 0.2)
            assertTrue(pred.reason.isNotBlank())
        }
        assertEquals(VehicleType.STOCK, snapshot.consensus.finalPick)
        assertTrue(snapshot.consensus.agreeCount >= 5)
        assertEquals("HIGH", snapshot.consensus.confidenceTier)
        assertTrue(snapshot.consensus.consensusBadge.contains("Agree • HIGH"))
        assertEquals(100.0, snapshot.consensus.blendedProbabilities.values.sum(), 0.2)
        assertTrue(snapshot.totalElapsedMs < 500L)
    }

    @Test
    fun `meta weighting gives higher voting weight to higher-accuracy model leaderboard leaders`() {
        val brain = AiBrainState(
            modelStats = mapOf(
                LocalAiModelId.ELO_BOT.id to LocalModelAccuracyState(evaluatedCount = 20, correctCount = 18, currentStreak = 5, bestStreak = 6),
                LocalAiModelId.PATTERN_BOT.id to LocalModelAccuracyState(evaluatedCount = 20, correctCount = 14, currentStreak = 2, bestStreak = 4),
                LocalAiModelId.PHYSICS_BOT.id to LocalModelAccuracyState(evaluatedCount = 20, correctCount = 2, currentStreak = 0, bestStreak = 1)
            )
        )

        val stats = CouncilConsensusEngine.computePerModelAccuracy(emptyList(), brain)
        val eloWeight = stats[LocalAiModelId.ELO_BOT]!!.metaWeight
        val patternWeight = stats[LocalAiModelId.PATTERN_BOT]!!.metaWeight
        val physicsWeight = stats[LocalAiModelId.PHYSICS_BOT]!!.metaWeight

        assertTrue("Expected EloBot ($eloWeight) > PatternBot ($patternWeight)", eloWeight > patternWeight)
        assertTrue("Expected PatternBot ($patternWeight) > PhysicsBot ($physicsWeight)", patternWeight > physicsWeight)

        val leaderboard = CouncilConsensusEngine.computeLeaderboard(emptyList(), brain)
        assertEquals(LocalAiModelId.ELO_BOT, leaderboard[0].modelId)
        assertEquals(LocalAiModelId.PATTERN_BOT, leaderboard[1].modelId)
        assertEquals(LocalAiModelId.PHYSICS_BOT, leaderboard[2].modelId)
    }

    @Test
    fun `importing logs chronologically back-trains all 6 models, copyable text, and JSON v3 backup`() {
        val logText = buildString {
            for (i in 1..6) {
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

        assertEquals(6, imported.importedCount)
        assertEquals(0, imported.failedLineCount)
        assertEquals(6, imported.updatedBrain.evaluatedCount)

        // All 6 local AI models must have updated evaluated stats in brain.modelStats
        for (modelId in LocalAiModelId.entries) {
            val st = imported.updatedBrain.modelStats[modelId.id]
            assertEquals("Expected 6 evaluated rounds for ${modelId.displayName}", 6, st?.evaluatedCount)
        }

        val lastRound = imported.roundsToInsert.last()
        assertEquals(6, lastRound.memberOutcomes.size)
        val exportedText = HistoryFragment.buildExportText(imported.roundsToInsert.reversed(), imported.updatedBrain)
        assertTrue(exportedText.contains("6-AI Accuracy:"))
        assertTrue(exportedText.contains("PatternBot:"))
        assertTrue(exportedText.contains("EloBot:"))
        assertTrue(exportedText.contains("PhysicsBot:"))

        // Re-importing formatted export skips duplicates cleanly and preserves no failed lines
        val reimported = RaceLogImporter.prepareAndTrainImport(
            rawText = exportedText,
            existingRounds = imported.roundsToInsert,
            currentBrain = imported.updatedBrain,
            trainAi = false
        )
        assertEquals(0, reimported.importedCount)
        assertEquals(6, reimported.duplicateCount)
        assertEquals(0, reimported.failedLineCount)

        // JSON backup round-trip preserves schema v3 brainState.modelStats & memberOutcomes
        val json = BackupJsonCodec.serializeBackup(imported.roundsToInsert, imported.updatedBrain)
        val parsed = BackupJsonCodec.parseBackup(json)
        assertTrue(parsed is BackupParseResult.Success)
        val payload = (parsed as BackupParseResult.Success).payload
        assertEquals(3, payload.schemaVersion)
        assertEquals(6, payload.brainState?.modelStats?.size)
        assertEquals(6, payload.rounds.last().memberOutcomes.size)
    }
}
