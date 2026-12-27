package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiScoringEngineTest {

    private val engine = AiScoringEngine()

    @Test
    fun `predicted probabilities always sum to 100 percent`() {
        val result = engine.predict(
            trackType = TrackType.HIGH,
            trackSlot = 2,
            candidates = listOf(VehicleType.SPORT, VehicleType.MONSTER, VehicleType.ATV),
            history = emptyList()
        )

        assertEquals(3, result.predictions.size)
        val total = result.predictions.sumOf { it.winProbabilityPercent }
        assertEquals(100.0, total, 0.05)
        assertEquals(VehicleType.SPORT, result.topPick?.vehicle)
    }

    @Test
    fun `track affinity ranks off-road monster higher on bumpy track than supercar`() {
        val result = engine.predict(
            trackType = TrackType.BUMPY,
            trackSlot = 1,
            candidates = listOf(VehicleType.SUPER, VehicleType.MONSTER, VehicleType.SPORT),
            history = emptyList()
        )

        assertEquals(VehicleType.MONSTER, result.topPick?.vehicle)
        assertTrue(result.topPick!!.winProbabilityPercent > result.predictions.last().winProbabilityPercent)
    }

    @Test
    fun `historical empirical win rate boosts repeated track-slot winner`() {
        val now = 1_700_000_000_000L
        val history = (1..12).map { i ->
            RaceRound(
                id = i.toLong(),
                timestampMillis = now + i * 60_000L,
                formattedTimestamp = "2026-12-27 12:00:00",
                trackType = TrackType.DIRT,
                trackSlot = 3,
                vehicle1 = VehicleType.CAR,
                vehicle2 = VehicleType.SUV,
                vehicle3 = VehicleType.ATV,
                winner = VehicleType.CAR
            )
        }

        val withoutHistory = engine.predict(
            trackType = TrackType.DIRT,
            trackSlot = 3,
            candidates = listOf(VehicleType.CAR, VehicleType.SUV, VehicleType.ATV),
            history = emptyList()
        )
        val withHistory = engine.predict(
            trackType = TrackType.DIRT,
            trackSlot = 3,
            candidates = listOf(VehicleType.CAR, VehicleType.SUV, VehicleType.ATV),
            history = history
        )

        val carBefore = withoutHistory.predictions.first { it.vehicle == VehicleType.CAR }.winProbabilityPercent
        val carAfter = withHistory.predictions.first { it.vehicle == VehicleType.CAR }.winProbabilityPercent

        assertTrue("Expected CAR probability to rise with 12/12 wins", carAfter > carBefore)
        assertEquals(VehicleType.CAR, withHistory.topPick?.vehicle)
        assertEquals("HIGH", withHistory.confidenceLabel)
    }
}
