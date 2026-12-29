package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeightedSpeedEngineTest {

    private val engine = WeightedSpeedEngine()

    @Test
    fun defaultSpeedMatrix_containsAll54ExactValues() {
        val matrix = SpeedMatrix.DEFAULT
        assertEquals(54, matrix.toEntries().size)

        // Expressway
        assertEquals(390.0, matrix.getSpeed(TrackType.EXP, VehicleType.SUPER), 0.0)
        assertEquals(300.0, matrix.getSpeed(TrackType.EXP, VehicleType.SPORT), 0.0)
        assertEquals(235.0, matrix.getSpeed(TrackType.EXP, VehicleType.CAR), 0.0)
        assertEquals(180.0, matrix.getSpeed(TrackType.EXP, VehicleType.SUV), 0.0)
        assertEquals(140.0, matrix.getSpeed(TrackType.EXP, VehicleType.ORV), 0.0)
        assertEquals(110.0, matrix.getSpeed(TrackType.EXP, VehicleType.MONSTER), 0.0)
        assertEquals(100.0, matrix.getSpeed(TrackType.EXP, VehicleType.STOCK), 0.0)
        assertEquals(94.0, matrix.getSpeed(TrackType.EXP, VehicleType.MOTOR), 0.0)
        assertEquals(80.0, matrix.getSpeed(TrackType.EXP, VehicleType.ATV), 0.0)

        // Highway
        assertEquals(320.0, matrix.getSpeed(TrackType.HIGH, VehicleType.SUPER), 0.0)
        assertEquals(240.0, matrix.getSpeed(TrackType.HIGH, VehicleType.SPORT), 0.0)
        assertEquals(180.0, matrix.getSpeed(TrackType.HIGH, VehicleType.CAR), 0.0)
        assertEquals(143.0, matrix.getSpeed(TrackType.HIGH, VehicleType.SUV), 0.0)
        assertEquals(112.0, matrix.getSpeed(TrackType.HIGH, VehicleType.ORV), 0.0)
        assertEquals(100.0, matrix.getSpeed(TrackType.HIGH, VehicleType.STOCK), 0.0)
        assertEquals(99.0, matrix.getSpeed(TrackType.HIGH, VehicleType.MONSTER), 0.0)
        assertEquals(89.0, matrix.getSpeed(TrackType.HIGH, VehicleType.MOTOR), 0.0)
        assertEquals(80.0, matrix.getSpeed(TrackType.HIGH, VehicleType.ATV), 0.0)

        // Dirt
        assertEquals(134.0, matrix.getSpeed(TrackType.DIRT, VehicleType.SUV), 0.0)
        assertEquals(130.0, matrix.getSpeed(TrackType.DIRT, VehicleType.CAR), 0.0)
        assertEquals(120.0, matrix.getSpeed(TrackType.DIRT, VehicleType.SPORT), 0.0)
        assertEquals(100.0, matrix.getSpeed(TrackType.DIRT, VehicleType.SUPER), 0.0)
        assertEquals(92.0, matrix.getSpeed(TrackType.DIRT, VehicleType.ORV), 0.0)
        assertEquals(81.0, matrix.getSpeed(TrackType.DIRT, VehicleType.MOTOR), 0.0)
        assertEquals(80.0, matrix.getSpeed(TrackType.DIRT, VehicleType.STOCK), 0.0)
        assertEquals(76.0, matrix.getSpeed(TrackType.DIRT, VehicleType.ATV), 0.0)
        assertEquals(66.0, matrix.getSpeed(TrackType.DIRT, VehicleType.MONSTER), 0.0)

        // Bumpy
        assertEquals(99.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.MONSTER), 0.0)
        assertEquals(91.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.ORV), 0.0)
        assertEquals(81.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.MOTOR), 0.0)
        assertEquals(80.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.STOCK), 0.0)
        assertEquals(76.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.SUV), 0.0)
        assertEquals(75.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.CAR), 0.0)
        assertEquals(72.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.ATV), 0.0)
        assertEquals(66.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.SPORT), 0.0)
        assertEquals(60.0, matrix.getSpeed(TrackType.BUMPY, VehicleType.SUPER), 0.0)

        // Desert
        assertEquals(80.0, matrix.getSpeed(TrackType.DESS, VehicleType.STOCK), 0.0)
        assertEquals(72.0, matrix.getSpeed(TrackType.DESS, VehicleType.ATV), 0.0)
        assertEquals(70.0, matrix.getSpeed(TrackType.DESS, VehicleType.ORV), 0.0)
        assertEquals(63.0, matrix.getSpeed(TrackType.DESS, VehicleType.MOTOR), 0.0)
        assertEquals(57.0, matrix.getSpeed(TrackType.DESS, VehicleType.SUV), 0.0)
        assertEquals(55.0, matrix.getSpeed(TrackType.DESS, VehicleType.MONSTER), 0.0)
        assertEquals(50.0, matrix.getSpeed(TrackType.DESS, VehicleType.CAR), 0.0)
        assertEquals(45.0, matrix.getSpeed(TrackType.DESS, VehicleType.SPORT), 0.0)
        assertEquals(40.0, matrix.getSpeed(TrackType.DESS, VehicleType.SUPER), 0.0)

        // Potholes
        assertEquals(77.0, matrix.getSpeed(TrackType.POT, VehicleType.MONSTER), 0.0)
        assertEquals(72.0, matrix.getSpeed(TrackType.POT, VehicleType.ATV), 0.0)
        assertEquals(68.0, matrix.getSpeed(TrackType.POT, VehicleType.MOTOR), 0.0)
        assertEquals(60.0, matrix.getSpeed(TrackType.POT, VehicleType.STOCK), 0.0)
        assertEquals(49.0, matrix.getSpeed(TrackType.POT, VehicleType.ORV), 0.0)
        assertEquals(48.0, matrix.getSpeed(TrackType.POT, VehicleType.SUV), 0.0)
        assertEquals(45.0, matrix.getSpeed(TrackType.POT, VehicleType.CAR), 0.0)
        assertEquals(36.0, matrix.getSpeed(TrackType.POT, VehicleType.SPORT), 0.0)
        assertEquals(32.0, matrix.getSpeed(TrackType.POT, VehicleType.SUPER), 0.0)
    }

    @Test
    fun evaluate_computesExactWeightedExpectedEffectiveSpeedAcrossScenarios() {
        val scenarios = listOf(
            TrackScenario(
                name = "FastMix",
                probability = 0.6,
                trackMix = mapOf(TrackType.EXP to 0.6, TrackType.DIRT to 0.4)
            ),
            TrackScenario(
                name = "MixedRough",
                probability = 0.4,
                trackMix = mapOf(TrackType.HIGH to 0.5, TrackType.BUMPY to 0.5)
            )
        )

        val result = engine.evaluate(
            candidates = listOf(VehicleType.SUPER, VehicleType.SUV, VehicleType.MONSTER),
            scenarios = scenarios
        )

        val byVehicle = result.evaluations.associateBy { it.vehicle }
        // SUPER: 0.6*(0.6*390 + 0.4*100) + 0.4*(0.5*320 + 0.5*60) = 164.4 + 76.0 = 240.4
        assertEquals(240.4, byVehicle.getValue(VehicleType.SUPER).effectiveSpeed, 1e-6)
        // SUV: 0.6*(0.6*180 + 0.4*134) + 0.4*(0.5*143 + 0.5*76) = 96.96 + 43.8 = 140.76
        assertEquals(140.76, byVehicle.getValue(VehicleType.SUV).effectiveSpeed, 1e-6)
        // MONSTER: 0.6*(0.6*110 + 0.4*66) + 0.4*(0.5*99 + 0.5*99) = 55.44 + 39.6 = 95.04
        assertEquals(95.04, byVehicle.getValue(VehicleType.MONSTER).effectiveSpeed, 1e-6)

        val totalSpeed = 240.4 + 140.76 + 95.04
        assertEquals((240.4 / totalSpeed) * 100.0, byVehicle.getValue(VehicleType.SUPER).speedProbPercent, 1e-4)
        assertEquals(
            100.0,
            result.evaluations.sumOf { it.speedProbPercent },
            1e-6
        )
        assertEquals(VehicleType.SUPER, result.speedWinner)
        assertEquals(VehicleType.SUV, result.runnerUp)
        assertFalse(result.hasOddsComparison)
        assertNull(result.crowdFavorite)
        assertEquals(SpeedSignal.HIGH_CONFIDENCE, result.signal)
    }

    @Test
    fun evaluate_acceptsWholePercentageWeightsIdenticallyToFractions() {
        val fractionScenarios = listOf(
            TrackScenario("S1", 0.6, mapOf(TrackType.EXP to 0.6, TrackType.DIRT to 0.4)),
            TrackScenario("S2", 0.4, mapOf(TrackType.HIGH to 0.5, TrackType.BUMPY to 0.5))
        )
        val percentScenarios = listOf(
            TrackScenario("S1", 60.0, mapOf(TrackType.EXP to 60.0, TrackType.DIRT to 40.0)),
            TrackScenario("S2", 40.0, mapOf(TrackType.HIGH to 50.0, TrackType.BUMPY to 50.0))
        )
        val candidates = listOf(VehicleType.SUPER, VehicleType.SUV, VehicleType.MONSTER)

        val r1 = engine.evaluate(candidates, fractionScenarios)
        val r2 = engine.evaluate(candidates, percentScenarios)

        r1.evaluations.zip(r2.evaluations).forEach { (a, b) ->
            assertEquals(a.vehicle, b.vehicle)
            assertEquals(a.effectiveSpeed, b.effectiveSpeed, 1e-6)
            assertEquals(a.speedProbPercent, b.speedProbPercent, 1e-6)
        }
    }

    @Test
    fun evaluate_returnsHighConfidenceWhenSpeedWinnerMatchesLowestOdds() {
        val result = engine.evaluateSingleMix(
            candidates = listOf(VehicleType.SUPER, VehicleType.CAR, VehicleType.ATV),
            trackMix = mapOf(TrackType.EXP to 1.0),
            oddsByVehicle = mapOf(
                VehicleType.SUPER to 1.7,
                VehicleType.CAR to 3.1,
                VehicleType.ATV to 8.5
            )
        )

        assertTrue(result.hasOddsComparison)
        assertEquals(VehicleType.SUPER, result.speedWinner)
        assertEquals(VehicleType.SUPER, result.crowdFavorite)
        assertTrue(result.topTwoGapPercent > 20.0)
        assertEquals(SpeedSignal.HIGH_CONFIDENCE, result.signal)
    }

    @Test
    fun evaluate_returnsUpsetAlertWhenCrowdBacksDifferentCarThanStrongSpeedWinner() {
        // On Potholes: MONSTER=77, STOCK=60, SUPER=32 -> probs ~45.6%, 35.5%, 18.9% (gap 10.1%)
        // Crowd heavily backs SUPER (1.8x) while ignoring MONSTER (4.5x)
        val result = engine.evaluateSingleMix(
            candidates = listOf(VehicleType.MONSTER, VehicleType.STOCK, VehicleType.SUPER),
            trackMix = mapOf(TrackType.POT to 1.0),
            oddsByVehicle = mapOf(
                VehicleType.SUPER to 1.8,
                VehicleType.STOCK to 3.0,
                VehicleType.MONSTER to 4.5
            )
        )

        assertTrue(result.hasOddsComparison)
        assertEquals(VehicleType.MONSTER, result.speedWinner)
        assertEquals(VehicleType.SUPER, result.crowdFavorite)
        assertTrue(result.topTwoGapPercent >= 10.0)
        assertTrue((result.speedWinnerEdgePercent ?: 0.0) >= 8.0)
        assertEquals(SpeedSignal.UPSET_ALERT, result.signal)
    }

    @Test
    fun evaluate_returnsSkipWhenTopTwoProbabilitiesAreWithinTenPercent() {
        // On Dirt: SUV=134, CAR=130, MONSTER=66 -> probs ~40.6%, 39.4%, 20.0% (gap ~1.2% < 10%)
        val result = engine.evaluateSingleMix(
            candidates = listOf(VehicleType.SUV, VehicleType.CAR, VehicleType.MONSTER),
            trackMix = mapOf(TrackType.DIRT to 1.0),
            oddsByVehicle = mapOf(
                VehicleType.SUV to 1.9,
                VehicleType.CAR to 2.8,
                VehicleType.MONSTER to 6.5
            )
        )

        assertTrue(result.topTwoGapPercent < 10.0)
        assertEquals(SpeedSignal.SKIP, result.signal)
    }

    @Test
    fun evaluate_respectsEditedSpeedMatrixValues() {
        val edited = SpeedMatrix.DEFAULT.withSpeed(TrackType.DIRT, VehicleType.MONSTER, 260.0)
        val result = engine.evaluateSingleMix(
            candidates = listOf(VehicleType.SUV, VehicleType.CAR, VehicleType.MONSTER),
            trackMix = mapOf(TrackType.DIRT to 1.0),
            oddsByVehicle = mapOf(
                VehicleType.SUV to 1.8,
                VehicleType.CAR to 3.2,
                VehicleType.MONSTER to 6.0
            ),
            matrix = edited
        )

        assertEquals(VehicleType.MONSTER, result.speedWinner)
        assertEquals(260.0, result.topPick.effectiveSpeed, 1e-6)
        assertEquals(SpeedSignal.UPSET_ALERT, result.signal)
    }

    @Test
    fun evaluate_skipsWhenCrowdDisagreesWithoutDecisiveEdge() {
        // On Highway: SUPER=320, SPORT=240, CAR=180 -> probs ~43.2%, 32.4%, 24.3% (gap 10.8%)
        // Odds barely favor SPORT (2.0x) over SUPER (2.1x), so SUPER edge is small (< 8%)
        val result = engine.evaluateSingleMix(
            candidates = listOf(VehicleType.SUPER, VehicleType.SPORT, VehicleType.CAR),
            trackMix = mapOf(TrackType.HIGH to 1.0),
            oddsByVehicle = mapOf(
                VehicleType.SUPER to 2.1,
                VehicleType.SPORT to 2.0,
                VehicleType.CAR to 5.0
            )
        )

        assertEquals(VehicleType.SUPER, result.speedWinner)
        assertEquals(VehicleType.SPORT, result.crowdFavorite)
        assertTrue((result.speedWinnerEdgePercent ?: 0.0) < 8.0)
        assertEquals(SpeedSignal.SKIP, result.signal)
    }

    @Test
    fun evaluate_skipsWhenLowestOddsAreTied() {
        val result = engine.evaluateSingleMix(
            candidates = listOf(VehicleType.SUPER, VehicleType.CAR, VehicleType.ATV),
            trackMix = mapOf(TrackType.EXP to 1.0),
            oddsByVehicle = mapOf(
                VehicleType.SUPER to 2.2,
                VehicleType.CAR to 2.2,
                VehicleType.ATV to 8.0
            )
        )

        assertNull(result.crowdFavorite)
        assertEquals(SpeedSignal.SKIP, result.signal)
    }

    @Test(expected = IllegalArgumentException::class)
    fun evaluate_throwsWhenNoValidScenarioExists() {
        engine.evaluate(
            candidates = listOf(VehicleType.SUPER, VehicleType.CAR, VehicleType.ATV),
            scenarios = listOf(TrackScenario("Empty", 0.0, mapOf(TrackType.EXP to 1.0)))
        )
    }
}
