package com.chamet.autologger.data.importdata

import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupJsonCodecTest {

    @Test
    fun `round-trip serialize and parse full backup preserves rounds and AI brain weights`() {
        val brain = AiBrainState(
            exactWeight = 42.3,
            slotWeight = 22.7,
            trackWeight = 15.0,
            h2hWeight = 8.5,
            formWeight = 6.5,
            posWeight = 5.0,
            evaluatedCount = 30,
            correctCount = 21,
            currentStreak = 4,
            bestStreak = 7
        )
        val rounds = listOf(
            RaceRound(
                id = 1L,
                timestampMillis = 1_735_400_000_000L,
                formattedTimestamp = "2026-12-28 15:33:20",
                trackType = TrackType.HIGH,
                trackSlot = 1,
                vehicle1 = VehicleType.STOCK,
                vehicle2 = VehicleType.CAR,
                vehicle3 = VehicleType.SUV,
                winner = VehicleType.STOCK,
                predictedWinner = VehicleType.STOCK,
                predictedWinPercent = 54.8,
                predictionDetails = "STOCK 54.8% | CAR 25.2% | SUV 20.0%",
                hitMissStatus = "HIT"
            ),
            RaceRound(
                id = 2L,
                timestampMillis = 1_735_400_180_000L,
                formattedTimestamp = "2026-12-28 15:36:20",
                trackType = TrackType.DIRT,
                trackSlot = 2,
                vehicle1 = VehicleType.MOTOR,
                vehicle2 = VehicleType.ORV,
                vehicle3 = VehicleType.ATV,
                winner = VehicleType.ORV,
                predictedWinner = VehicleType.ATV,
                predictedWinPercent = 39.0,
                predictionDetails = "ATV 39.0% | ORV 36.0% | MOTOR 25.0%",
                hitMissStatus = "MISS"
            )
        )

        val json = BackupJsonCodec.serializeBackup(rounds, brain, exportedAtMillis = 1_735_401_000_000L)
        val parsed = BackupJsonCodec.parseBackup(json)
        assertTrue(parsed is BackupParseResult.Success)
        val payload = (parsed as BackupParseResult.Success).payload

        assertNotNull(payload.brainState)
        assertEquals(brain.exactWeight, payload.brainState!!.exactWeight, 0.001)
        assertEquals(brain.evaluatedCount, payload.brainState!!.evaluatedCount)
        assertEquals(brain.correctCount, payload.brainState!!.correctCount)
        assertEquals(brain.bestStreak, payload.brainState!!.bestStreak)

        assertEquals(2, payload.rounds.size)
        assertEquals(TrackType.HIGH, payload.rounds[0].trackType)
        assertEquals(VehicleType.STOCK, payload.rounds[0].winner)
        assertEquals("HIT", payload.rounds[0].hitMissStatus)
        assertEquals(TrackType.DIRT, payload.rounds[1].trackType)
        assertEquals(VehicleType.ORV, payload.rounds[1].winner)
        assertEquals("MISS", payload.rounds[1].hitMissStatus)
    }

    @Test
    fun `parseBackup reports Failure gracefully on malformed json`() {
        val bad = BackupJsonCodec.parseBackup("{ invalid json")
        assertTrue(bad is BackupParseResult.Failure)
    }
}
