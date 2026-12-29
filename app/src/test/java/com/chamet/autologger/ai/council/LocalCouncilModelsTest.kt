package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalCouncilModelsTest {

    private val aiEngine = AiScoringEngine()

    private fun buildContext(
        trackType: TrackType,
        trackSlot: Int,
        candidates: List<VehicleType>,
        history: List<RaceRound>,
        brain: AiBrainState = AiBrainState()
    ): CouncilRaceContext {
        val desc = history.sortedWith(
            compareByDescending<RaceRound> { it.timestampMillis }.thenByDescending { it.id }
        )
        val baseline = aiEngine.predict(trackType, trackSlot, candidates, desc, brain)
        return CouncilRaceContext(
            trackType = trackType,
            trackSlot = trackSlot,
            candidates = candidates,
            descendingHistory = desc,
            chronologicalHistory = desc.asReversed(),
            brainState = brain,
            adaptBaseline = baseline,
            aiEngine = aiEngine
        )
    }

    @Test
    fun `PatternBot prioritizes exact Track-Slot-Lineup history match`() {
        val t0 = 1_700_000_000_000L
        val lineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SUV)
        val history = (1..5).map { i ->
            RaceRound(
                id = i.toLong(),
                timestampMillis = t0 + i * 60_000L,
                formattedTimestamp = "2026-12-28 12:00:00",
                trackType = TrackType.EXP,
                trackSlot = 2,
                vehicle1 = VehicleType.STOCK,
                vehicle2 = VehicleType.CAR,
                vehicle3 = VehicleType.SUV,
                winner = VehicleType.STOCK
            )
        }
        val pred = PatternBotModel.evaluate(buildContext(TrackType.EXP, 2, lineup, history))
        assertEquals(VehicleType.STOCK, pred.topPick)
        assertTrue(pred.probabilities[VehicleType.STOCK]!! > 60.0)
        assertEquals("HIGH", pred.confidenceTier)
    }

    @Test
    fun `EloBot boosts undefeated chronological winner well above baseline Elo`() {
        val t0 = 1_700_000_000_000L
        val history = (1..10).map { i ->
            RaceRound(
                id = i.toLong(),
                timestampMillis = t0 + i * 60_000L,
                formattedTimestamp = "2026-12-28 13:00:00",
                trackType = TrackType.DIRT,
                trackSlot = (i % 3) + 1,
                vehicle1 = VehicleType.ORV,
                vehicle2 = VehicleType.MOTOR,
                vehicle3 = VehicleType.CAR,
                winner = VehicleType.ORV
            )
        }
        val pred = EloBotModel.evaluate(
            buildContext(TrackType.DIRT, 1, listOf(VehicleType.CAR, VehicleType.MOTOR, VehicleType.ORV), history)
        )
        assertEquals(VehicleType.ORV, pred.topPick)
        assertTrue(pred.probabilities[VehicleType.ORV]!! > 55.0)
        assertTrue(pred.reason.contains("DIRT Elo"))
    }

    @Test
    fun `TrendBot prioritizes recent 35-round hot streak over stale early wins`() {
        val t0 = 1_700_000_000_000L
        val history = mutableListOf<RaceRound>()
        // Early 30 rounds: MOTOR dominates
        repeat(30) { i ->
            history.add(
                RaceRound(
                    id = (i + 1).toLong(),
                    timestampMillis = t0 + i * 60_000L,
                    formattedTimestamp = "2026-12-20 10:00:00",
                    trackType = TrackType.HIGH,
                    trackSlot = 1,
                    vehicle1 = VehicleType.MOTOR,
                    vehicle2 = VehicleType.SUV,
                    vehicle3 = VehicleType.ATV,
                    winner = VehicleType.MOTOR
                )
            )
        }
        // Latest 18 rounds: SUV wins consistently on hot streak
        repeat(18) { i ->
            val idx = 30 + i
            history.add(
                RaceRound(
                    id = (idx + 1).toLong(),
                    timestampMillis = t0 + idx * 60_000L,
                    formattedTimestamp = "2026-12-28 19:00:00",
                    trackType = TrackType.HIGH,
                    trackSlot = 1,
                    vehicle1 = VehicleType.MOTOR,
                    vehicle2 = VehicleType.SUV,
                    vehicle3 = VehicleType.ATV,
                    winner = VehicleType.SUV
                )
            )
        }

        val pred = TrendBotModel.evaluate(
            buildContext(TrackType.HIGH, 1, listOf(VehicleType.MOTOR, VehicleType.SUV, VehicleType.ATV), history)
        )
        assertEquals(VehicleType.SUV, pred.topPick)
        assertTrue(pred.probabilities[VehicleType.SUV]!! > pred.probabilities[VehicleType.MOTOR]!!)
    }

    @Test
    fun `BayesBot applies Laplace smoothing so zero-win candidates retain non-zero probability`() {
        val t0 = 1_700_000_000_000L
        val history = (1..8).map { i ->
            RaceRound(
                id = i.toLong(),
                timestampMillis = t0 + i * 60_000L,
                formattedTimestamp = "2026-12-28 15:00:00",
                trackType = TrackType.BUMPY,
                trackSlot = 2,
                vehicle1 = VehicleType.MONSTER,
                vehicle2 = VehicleType.ATV,
                vehicle3 = VehicleType.CAR,
                winner = VehicleType.MONSTER
            )
        }
        val pred = BayesBotModel.evaluate(
            buildContext(TrackType.BUMPY, 2, listOf(VehicleType.MONSTER, VehicleType.ATV, VehicleType.CAR), history)
        )
        assertEquals(VehicleType.MONSTER, pred.topPick)
        assertTrue("Zero-win CAR should have > 2% via Laplace smoothing", pred.probabilities[VehicleType.CAR]!! > 2.0)
        assertEquals(100.0, pred.probabilities.values.sum(), 0.2)
    }

    @Test
    fun `PhysicsBot favors smooth-track aero leaders on HIGH and off-road traction rigs on POT`() {
        val highPred = PhysicsBotModel.evaluate(
            buildContext(TrackType.HIGH, 1, listOf(VehicleType.SUPER, VehicleType.MONSTER, VehicleType.ATV), emptyList())
        )
        assertEquals(VehicleType.SUPER, highPred.topPick)

        val potPred = PhysicsBotModel.evaluate(
            buildContext(TrackType.POT, 3, listOf(VehicleType.CAR, VehicleType.MONSTER, VehicleType.STOCK), emptyList())
        )
        assertEquals(VehicleType.MONSTER, potPred.topPick)
    }

    @Test
    fun `ForestBot learns multi-factor track-slot-car interactions`() {
        val t0 = 1_700_000_000_000L
        val lineup = listOf(VehicleType.ORV, VehicleType.CAR, VehicleType.SUV)
        val history = (1..18).map { i ->
            RaceRound(
                id = i.toLong(),
                timestampMillis = t0 + i * 60_000L,
                formattedTimestamp = "2026-12-28 16:00:00",
                trackType = TrackType.DIRT,
                trackSlot = 2,
                vehicle1 = VehicleType.ORV,
                vehicle2 = VehicleType.CAR,
                vehicle3 = VehicleType.SUV,
                winner = VehicleType.ORV
            )
        }
        val pred = ForestBotModel.evaluate(buildContext(TrackType.DIRT, 2, lineup, history))
        assertEquals(VehicleType.ORV, pred.topPick)
        assertEquals(100.0, pred.probabilities.values.sum(), 0.25)
        assertTrue(pred.reason.contains("/19 trees"))
    }

    @Test
    fun `BoostBot fits gradient boosted decision stumps favoring consistent winner`() {
        val t0 = 1_700_000_000_000L
        val lineup = listOf(VehicleType.STOCK, VehicleType.CAR, VehicleType.SPORT)
        val history = (1..16).map { i ->
            RaceRound(
                id = i.toLong(),
                timestampMillis = t0 + i * 60_000L,
                formattedTimestamp = "2026-12-28 17:00:00",
                trackType = TrackType.EXP,
                trackSlot = 1,
                vehicle1 = VehicleType.STOCK,
                vehicle2 = VehicleType.CAR,
                vehicle3 = VehicleType.SPORT,
                winner = if (i % 5 == 0) VehicleType.SPORT else VehicleType.STOCK
            )
        }
        val pred = BoostBotModel.evaluate(buildContext(TrackType.EXP, 1, lineup, history))
        assertEquals(VehicleType.STOCK, pred.topPick)
        assertEquals(100.0, pred.probabilities.values.sum(), 0.25)
        assertTrue(pred.reason.contains("stumps"))
    }

    @Test
    fun `ThompsonBot discounted Beta-Binomial bandit adapts to winner and stays deterministic`() {
        val t0 = 1_700_000_000_000L
        val lineup = listOf(VehicleType.ATV, VehicleType.MONSTER, VehicleType.CAR)
        val history = (1..15).map { i ->
            RaceRound(
                id = i.toLong(),
                timestampMillis = t0 + i * 60_000L,
                formattedTimestamp = "2026-12-28 18:00:00",
                trackType = TrackType.BUMPY,
                trackSlot = 3,
                vehicle1 = VehicleType.ATV,
                vehicle2 = VehicleType.MONSTER,
                vehicle3 = VehicleType.CAR,
                winner = VehicleType.MONSTER
            )
        }
        val ctx = buildContext(TrackType.BUMPY, 3, lineup, history)
        val pred1 = ThompsonBotModel.evaluate(ctx)
        val pred2 = ThompsonBotModel.evaluate(ctx)
        assertEquals(VehicleType.MONSTER, pred1.topPick)
        assertEquals(pred1.probabilities, pred2.probabilities)
        assertEquals(100.0, pred1.probabilities.values.sum(), 0.25)
    }

    @Test
    fun `PlackettBot estimates higher latent strength for dominant multi-way winner`() {
        val t0 = 1_700_000_000_000L
        val history = (1..18).map { i ->
            RaceRound(
                id = i.toLong(),
                timestampMillis = t0 + i * 60_000L,
                formattedTimestamp = "2026-12-28 19:00:00",
                trackType = TrackType.HIGH,
                trackSlot = (i % 3) + 1,
                vehicle1 = VehicleType.SUPER,
                vehicle2 = VehicleType.MOTOR,
                vehicle3 = VehicleType.CAR,
                winner = VehicleType.SUPER
            )
        }
        val pred = PlackettBotModel.evaluate(
            buildContext(TrackType.HIGH, 1, listOf(VehicleType.CAR, VehicleType.MOTOR, VehicleType.SUPER), history)
        )
        assertEquals(VehicleType.SUPER, pred.topPick)
        assertTrue(pred.probabilities[VehicleType.SUPER]!! > 50.0)
        assertEquals(100.0, pred.probabilities.values.sum(), 0.25)
    }

    @Test
    fun `MarkovBot detects alternating sequence transition patterns`() {
        val t0 = 1_700_000_000_000L
        val lineup = listOf(VehicleType.ORV, VehicleType.ATV, VehicleType.SUV)
        // Strict alternation: ORV -> ATV -> ORV -> ATV ... ending with ORV, so next should be ATV
        val history = (0 until 15).map { i ->
            RaceRound(
                id = (i + 1).toLong(),
                timestampMillis = t0 + i * 60_000L,
                formattedTimestamp = "2026-12-28 20:00:00",
                trackType = TrackType.DESS,
                trackSlot = 1,
                vehicle1 = VehicleType.ORV,
                vehicle2 = VehicleType.ATV,
                vehicle3 = VehicleType.SUV,
                winner = if (i % 2 == 0) VehicleType.ORV else VehicleType.ATV
            )
        }
        val pred = MarkovBotModel.evaluate(buildContext(TrackType.DESS, 1, lineup, history))
        assertEquals(VehicleType.ATV, pred.topPick)
        assertEquals(100.0, pred.probabilities.values.sum(), 0.25)
        assertTrue(pred.reason.contains("After ORV"))
    }
}
