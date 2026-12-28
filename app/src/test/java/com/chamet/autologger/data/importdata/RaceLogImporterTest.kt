package com.chamet.autologger.data.importdata

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ui.HistoryFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RaceLogImporterTest {

    private val aiEngine = AiScoringEngine()

    @Test
    fun `parses pipe-delimited logs with mixed formats and STOCK vs CAR longest-match rule`() {
        val raw = """
            #12 | 28 Dec 2026, 10:15 PM | HIGH 1 | STOCK CAR SUV | WINNER: STOCK
            Track: DIRT 2 | Lineup: MOTOR, ORV, ATV | Winner: ORV
            #14 | 28 Dec 2026, 10:25 PM | EXP 3 | STOCK CAR, CAR, SUPER CAR | WINNER: STOCK CAR
            2026-12-28 22:30:00, BUMPY 1, MONSTER, ORV, SUV, MONSTER
        """.trimIndent()

        // Anchor untimestamped line chronologically after 28 Dec 2026 22:15 PM and before 22:25 PM
        val dec28_2220 = RaceLogImporter.parseTimestampToMillis("28 Dec 2026, 10:20 PM")!!.millis
        val result = RaceLogImporter.prepareAndTrainImport(
            rawText = raw,
            existingRounds = emptyList(),
            currentBrain = AiBrainState(),
            trainAi = true,
            aiEngine = aiEngine,
            fallbackAnchorMillis = dec28_2220 - 1000L
        )

        assertEquals(4, result.importedCount)
        assertEquals(0, result.duplicateCount)
        assertEquals(0, result.failedLineCount)

        val r1 = result.roundsToInsert[0]
        assertEquals(TrackType.HIGH, r1.trackType)
        assertEquals(1, r1.trackSlot)
        assertEquals(listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV), r1.lineup)
        assertEquals(VehicleType.STOCK, r1.winner)

        val r2 = result.roundsToInsert[1]
        assertEquals(TrackType.DIRT, r2.trackType)
        assertEquals(2, r2.trackSlot)
        assertEquals(listOf(VehicleType.MOTOR, VehicleType.ORV, VehicleType.ATV), r2.lineup)
        assertEquals(VehicleType.ORV, r2.winner)

        // Ensure "STOCK CAR" in lineup AND winner always maps to STOCK (not CAR), alongside real CAR
        val r3 = result.roundsToInsert[2]
        assertEquals(TrackType.EXP, r3.trackType)
        assertEquals(3, r3.trackSlot)
        assertEquals(listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUPER), r3.lineup)
        assertEquals(VehicleType.STOCK, r3.winner)

        val r4 = result.roundsToInsert[3]
        assertEquals(TrackType.BUMPY, r4.trackType)
        assertEquals(1, r4.trackSlot)
        assertEquals(listOf(VehicleType.MONSTER, VehicleType.ORV, VehicleType.SUV), r4.lineup)
        assertEquals(VehicleType.MONSTER, r4.winner)

        // AI back-training should evaluate all 4 rounds chronologically
        assertEquals(4, result.updatedBrain.evaluatedCount)
        val sumWeights = result.updatedBrain.exactWeight +
            result.updatedBrain.slotWeight +
            result.updatedBrain.trackWeight +
            result.updatedBrain.h2hWeight +
            result.updatedBrain.formWeight +
            result.updatedBrain.posWeight
        assertEquals(100.0, sumWeights, 0.05)
    }

    @Test
    fun `re-importing exact same logs prevents duplicates both timestamped and untimestamped`() {
        val raw = """
            #12 | 28 Dec 2026, 10:15 PM | HIGH 1 | STOCK CAR SUV | WINNER: STOCK
            Track: DIRT 2 | Lineup: MOTOR, ORV, ATV | Winner: ORV
        """.trimIndent()

        val firstPass = RaceLogImporter.prepareAndTrainImport(
            rawText = raw,
            existingRounds = emptyList(),
            currentBrain = AiBrainState(),
            trainAi = true,
            aiEngine = aiEngine
        )
        assertEquals(2, firstPass.importedCount)
        assertEquals(0, firstPass.duplicateCount)

        val secondPass = RaceLogImporter.prepareAndTrainImport(
            rawText = raw,
            existingRounds = firstPass.roundsToInsert,
            currentBrain = firstPass.updatedBrain,
            trainAi = true,
            aiEngine = aiEngine
        )
        assertEquals(0, secondPass.importedCount)
        assertEquals(2, secondPass.duplicateCount)
        assertEquals(2, secondPass.updatedBrain.evaluatedCount)
    }

    @Test
    fun `round-trip HistoryFragment plain text export parses cleanly`() {
        val initial = RaceLogImporter.prepareAndTrainImport(
            rawText = """
                #1 | 2026-12-27 12:00:00 | POT 2 | MONSTER, ORV, SUV | WINNER: MONSTER
                #2 | 2026-12-27 12:03:00 | DESS 1 | ORV, ATV, STOCK CAR | WINNER: STOCK CAR
            """.trimIndent(),
            existingRounds = emptyList(),
            currentBrain = AiBrainState(),
            trainAi = true,
            aiEngine = aiEngine
        ).roundsToInsert

        val exportedText = HistoryFragment.buildExportText(initial.reversed(), AiBrainState())
        val reimported = RaceLogImporter.prepareAndTrainImport(
            rawText = exportedText,
            existingRounds = emptyList(),
            currentBrain = AiBrainState(),
            trainAi = false
        )

        assertEquals(2, reimported.importedCount)
        assertEquals(0, reimported.failedLineCount)
        assertTrue(reimported.roundsToInsert.any { it.trackType == TrackType.POT && it.winner == VehicleType.MONSTER })
        assertTrue(reimported.roundsToInsert.any { it.trackType == TrackType.DESS && it.winner == VehicleType.STOCK })
    }
}
