package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.Step3CalibrationState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfTrainerTest {

    private val trainer = SelfTrainer()

    @Test
    fun `evaluateLiveRace produces HIGH Speed+Odds Agree when fast favorite aligns and SKIP when top gap tiny`() {
        val highScenario = listOf(
            TrackScenario(
                name = "Scenario A: 100% High",
                probability = 1.0,
                trackMix = mapOf(TrackType.HIGH to 1.0)
            )
        )
        // SUPER (105) vs MONSTER (60) vs ORV (55) on HIGH: huge speed gap + SUPER is market favorite @1.50x
        val highResult = trainer.evaluateLiveRace(
            candidates = listOf(VehicleType.SUPER, VehicleType.MONSTER, VehicleType.ORV),
            scenarios = highScenario,
            visibleTrackHint = TrackType.HIGH,
            oddsByVehicle = mapOf(
                VehicleType.SUPER to 1.50,
                VehicleType.MONSTER to 4.20,
                VehicleType.ORV to 5.00
            ),
            speedMatrix = SpeedMatrix.DEFAULT
        )
        assertEquals(SpeedSignal.HIGH_CONFIDENCE, highResult.signal)
        assertEquals(VehicleType.SUPER, highResult.recommendedPick)
        assertEquals("HIGH • Speed+Odds Agree", highResult.shortStatusPill)

        // Custom near-equal SpeedMatrix -> tight top-2 gap triggers SKIP (recommendedPick == null)
        val flatMatrix = SpeedMatrix.DEFAULT
            .withSpeed(TrackType.HIGH, VehicleType.STOCK, 80.0)
            .withSpeed(TrackType.HIGH, VehicleType.SPORT, 79.5)
            .withSpeed(TrackType.HIGH, VehicleType.MOTOR, 70.0)
        val skipResult = trainer.evaluateLiveRace(
            candidates = listOf(VehicleType.STOCK, VehicleType.SPORT, VehicleType.MOTOR),
            scenarios = highScenario,
            visibleTrackHint = TrackType.HIGH,
            speedMatrix = flatMatrix
        )
        assertEquals(SpeedSignal.SKIP, skipResult.signal)
        assertNull(skipResult.recommendedPick)
        assertTrue(skipResult.shortStatusPill.startsWith("SKIP"))
    }

    @Test
    fun `trainOnCompletedRound updates hidden track hit rate, signal counts, and keeps weights normalized to 100`() {
        val visibleHint = mapOf(TrackType.EXP to 15.0)
        val hiddenPred = HiddenTrackPredictor.predict(
            visibleSegments = visibleHint,
            unknownPercent = 85.0,
            previousRoundTracks = listOf(TrackType.DIRT),
            history = emptyList()
        )
        val topHiddenGuess = TrackType.valueOf(
            hiddenPred.topHiddenCandidates.first().hiddenTrack.name
        )

        val calPred = trainer.evaluateLiveRace(
            candidates = listOf(VehicleType.SUPER, VehicleType.MONSTER, VehicleType.ATV),
            scenarios = hiddenPred.scenarios,
            visibleTrackHint = TrackType.EXP,
            visibleSegments = visibleHint,
            oddsByVehicle = mapOf(
                VehicleType.SUPER to 1.60,
                VehicleType.MONSTER to 3.80,
                VehicleType.ATV to 4.50
            ),
            hiddenPrediction = hiddenPred
        )

        val outcome = trainer.trainOnCompletedRound(
            calibration = Step3CalibrationState(),
            actualWinner = calPred.rawTopCar,
            actualSegments = mapOf(TrackType.EXP to 15.0, topHiddenGuess to 85.0),
            visibleHintSegments = visibleHint,
            previousRoundTracks = listOf(TrackType.DIRT),
            prediction = calPred
        )

        val updated = outcome.updatedCalibration
        assertEquals(1, updated.evaluatedRounds)
        assertEquals(true, outcome.hiddenTrackHit)
        assertEquals(1, updated.hiddenTrackEvaluated)
        assertEquals(1, updated.hiddenTrackHits)
        assertTrue(updated.transitionStateJson.isNotBlank())

        val weightSum = updated.speedWeight + updated.oddsWeight + updated.momentumWeight
        assertEquals(100.0, weightSum, 0.01)
        assertTrue(updated.speedWeight >= 8.0)
        assertTrue(updated.oddsWeight >= 8.0)
        assertTrue(updated.momentumWeight >= 8.0)
    }

    @Test
    fun `backTrainFromHistory replays chronological logs and populates calibration metrics`() {
        val rounds = listOf(
            RaceRound(
                id = 1L,
                timestampMillis = 1_000_000L,
                formattedTimestamp = "2026-12-28 10:00:00",
                trackType = TrackType.DIRT,
                trackSlot = 1,
                vehicle1 = VehicleType.ORV,
                vehicle2 = VehicleType.SPORT,
                vehicle3 = VehicleType.SUPER,
                winner = VehicleType.ORV,
                segmentPercentages = mapOf(TrackType.EXP to 15.0, TrackType.DIRT to 85.0),
                oddsMap = mapOf(VehicleType.ORV to 1.85, VehicleType.SPORT to 3.10, VehicleType.SUPER to 4.20)
            ),
            RaceRound(
                id = 2L,
                timestampMillis = 1_060_000L,
                formattedTimestamp = "2026-12-28 10:01:00",
                trackType = TrackType.HIGH,
                trackSlot = 2,
                vehicle1 = VehicleType.SUPER,
                vehicle2 = VehicleType.MONSTER,
                vehicle3 = VehicleType.ATV,
                winner = VehicleType.SUPER,
                segmentPercentages = mapOf(TrackType.HIGH to 100.0),
                oddsMap = mapOf(VehicleType.SUPER to 1.45, VehicleType.MONSTER to 4.00, VehicleType.ATV to 5.50)
            )
        )

        val trainedCal = trainer.backTrainFromHistory(rounds)
        assertEquals(2, trainedCal.evaluatedRounds)
        assertEquals(100.0, trainedCal.speedWeight + trainedCal.oddsWeight + trainedCal.momentumWeight, 0.01)
        val table = HiddenTrackTransitionTable.fromJson(trainedCal.transitionStateJson)
        assertEquals(2, table.totalRoundsObserved)

        val insights = trainer.computeInsightsSummary(
            rounds = rounds,
            brainState = AiBrainState(step3Calibration = trainedCal)
        )
        assertEquals(2, insights.evaluatedRounds)
        assertNotNull(insights.speedWeightPercent)
    }
}
