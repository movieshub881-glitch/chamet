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

    @Test
    fun `calibrated confidence returns LOW SKIP when history is sparse or probabilities are nearly tied`() {
        val sparse = engine.predict(
            trackType = TrackType.EXP,
            trackSlot = 1,
            candidates = listOf(VehicleType.SPORT, VehicleType.SUPER, VehicleType.STOCK),
            history = emptyList()
        )
        assertEquals(AiScoringEngine.CONFIDENCE_LOW_SKIP, sparse.confidenceLabel)

        val tightMargin = engine.calibrateConfidenceTier(
            totalHistorySize = 40,
            trackHistorySize = 15,
            exactHistorySize = 8,
            topPickExactApps = 5,
            probabilityMargin = 2.4
        )
        assertEquals(AiScoringEngine.CONFIDENCE_LOW_SKIP, tightMargin)
    }

    @Test
    fun `recency decay favors recent meta shift over older historical wins`() {
        val baseTime = 1_700_000_000_000L
        val rounds = mutableListOf<RaceRound>()
        // 40 older rounds where STOCK won on HIGH Slot 1
        repeat(40) { i ->
            rounds.add(
                RaceRound(
                    id = (i + 1).toLong(),
                    timestampMillis = baseTime + i * 60_000L,
                    formattedTimestamp = "2026-12-20 10:00:00",
                    trackType = TrackType.HIGH,
                    trackSlot = 1,
                    vehicle1 = VehicleType.STOCK,
                    vehicle2 = VehicleType.SUV,
                    vehicle3 = VehicleType.ORV,
                    winner = VehicleType.STOCK
                )
            )
        }
        // 25 most recent rounds where SUV dominated the exact same matchup
        repeat(25) { i ->
            val idx = 40 + i
            rounds.add(
                RaceRound(
                    id = (idx + 1).toLong(),
                    timestampMillis = baseTime + idx * 60_000L,
                    formattedTimestamp = "2026-12-28 10:00:00",
                    trackType = TrackType.HIGH,
                    trackSlot = 1,
                    vehicle1 = VehicleType.STOCK,
                    vehicle2 = VehicleType.SUV,
                    vehicle3 = VehicleType.ORV,
                    winner = VehicleType.SUV
                )
            )
        }

        val prediction = engine.predict(
            trackType = TrackType.HIGH,
            trackSlot = 1,
            candidates = listOf(VehicleType.STOCK, VehicleType.SUV, VehicleType.ORV),
            history = rounds
        )

        val suvProb = prediction.predictions.first { it.vehicle == VehicleType.SUV }.winProbabilityPercent
        val stockProb = prediction.predictions.first { it.vehicle == VehicleType.STOCK }.winProbabilityPercent
        assertTrue(
            "Recency decay should push recent winner SUV ($suvProb%) ahead of stale leader STOCK ($stockProb%)",
            suvProb > stockProb
        )
    }

    @Test
    fun `computeInsights reports per-track best vehicle win rate and loss streak accurately`() {
        val t0 = 1_700_000_000_000L
        val rounds = listOf(
            RaceRound(
                id = 1,
                timestampMillis = t0,
                formattedTimestamp = "2026-12-28 12:00:00",
                trackType = TrackType.DIRT,
                trackSlot = 1,
                vehicle1 = VehicleType.ORV,
                vehicle2 = VehicleType.ATV,
                vehicle3 = VehicleType.SUV,
                winner = VehicleType.ORV,
                predictedWinner = VehicleType.ORV,
                hitMissStatus = "HIT"
            ),
            RaceRound(
                id = 2,
                timestampMillis = t0 + 60_000,
                formattedTimestamp = "2026-12-28 12:01:00",
                trackType = TrackType.DIRT,
                trackSlot = 2,
                vehicle1 = VehicleType.ORV,
                vehicle2 = VehicleType.ATV,
                vehicle3 = VehicleType.MOTOR,
                winner = VehicleType.ORV,
                predictedWinner = VehicleType.ATV,
                hitMissStatus = "MISS"
            ),
            RaceRound(
                id = 3,
                timestampMillis = t0 + 120_000,
                formattedTimestamp = "2026-12-28 12:02:00",
                trackType = TrackType.POT,
                trackSlot = 3,
                vehicle1 = VehicleType.MONSTER,
                vehicle2 = VehicleType.CAR,
                vehicle3 = VehicleType.SUV,
                winner = VehicleType.MONSTER,
                predictedWinner = VehicleType.CAR,
                hitMissStatus = "MISS"
            )
        )
        val brain = AiBrainState(
            exactWeight = 35.0,
            slotWeight = 37.0,
            trackWeight = 12.0,
            h2hWeight = 6.0,
            formWeight = 5.0,
            posWeight = 5.0,
            evaluatedCount = 3,
            correctCount = 1,
            currentStreak = 0,
            bestStreak = 1
        )

        val summary = engine.computeInsights(rounds, brain)
        assertEquals(0, summary.currentWinStreak)
        assertEquals(2, summary.currentLossStreak)
        assertEquals(1, summary.bestWinStreak)
        assertEquals(2, summary.worstLossStreak)
        assertEquals("SLOT", summary.bestPerformingFactor.label)

        val dirtInsight = summary.trackInsights.first { it.trackType == TrackType.DIRT }
        assertEquals(VehicleType.ORV, dirtInsight.bestVehicle)
        assertEquals(100.0, dirtInsight.winRatePercent, 0.01)
    }
}
