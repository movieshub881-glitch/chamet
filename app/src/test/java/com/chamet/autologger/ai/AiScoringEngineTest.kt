package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiScoringEngineTest {

    private val engine = AiScoringEngine()

    @Test
    fun `default brain weights sum to 100 and predicted probabilities sum to 100`() {
        val defaultBrain = AiBrainState()
        val weightSum = defaultBrain.exactWeight + defaultBrain.slotWeight +
            defaultBrain.trackWeight + defaultBrain.h2hWeight +
            defaultBrain.formWeight + defaultBrain.posWeight
        assertEquals(100.0, weightSum, 0.001)

        val result = engine.predict(
            trackType = TrackType.HIGH,
            trackSlot = 2,
            candidates = listOf(VehicleType.SPORT, VehicleType.MONSTER, VehicleType.ATV),
            history = emptyList(),
            brainState = defaultBrain
        )

        assertEquals(3, result.predictions.size)
        assertEquals(100.0, result.predictions.sumOf { it.winProbabilityPercent }, 0.05)
        assertEquals(VehicleType.SPORT, result.topPick?.vehicle)
        assertTrue(result.topPick!!.reasonTag.isNotBlank())
    }

    @Test
    fun `updateAIBrain updates accuracy streak nudges weights and preserves floor and 100 percent sum`() {
        var brain = AiBrainState()
        val prediction = engine.predict(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            candidates = listOf(VehicleType.SUPER, VehicleType.ATV, VehicleType.MONSTER),
            history = emptyList(),
            brainState = brain
        )

        // Case 1: Top pick wins -> hit, streak = 1
        brain = engine.updateAIBrain(
            currentBrain = brain,
            prediction = prediction,
            actualWinner = prediction.topPick!!.vehicle
        )
        assertEquals(1, brain.evaluatedCount)
        assertEquals(1, brain.correctCount)
        assertEquals(1, brain.currentStreak)
        assertEquals(100.0, brain.accuracyPercent, 0.01)

        // Case 2: Underdog wins repeatedly -> streak resets, weights stay >= 2.0 and sum to 100.0
        repeat(40) {
            val pred = engine.predict(
                trackType = TrackType.HIGH,
                trackSlot = 1,
                candidates = listOf(VehicleType.SUPER, VehicleType.ATV, VehicleType.MONSTER),
                history = emptyList(),
                brainState = brain
            )
            brain = engine.updateAIBrain(
                currentBrain = brain,
                prediction = pred,
                actualWinner = VehicleType.ATV
            )
        }

        assertEquals(41, brain.evaluatedCount)
        assertEquals(0, brain.currentStreak)
        assertEquals(1, brain.bestStreak)

        val weights = listOf(
            brain.exactWeight,
            brain.slotWeight,
            brain.trackWeight,
            brain.h2hWeight,
            brain.formWeight,
            brain.posWeight
        )
        weights.forEach { w ->
            assertTrue("Weight $w violated 2.0 floor", w >= 2.0)
        }
        assertEquals(100.0, weights.sum(), 0.05)
    }

    @Test
    fun `historical exact track-slot wins boost repeated winner`() {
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
        assertTrue(withHistory.topPick!!.reasonTag.contains("Exact 100%"))
    }
}
