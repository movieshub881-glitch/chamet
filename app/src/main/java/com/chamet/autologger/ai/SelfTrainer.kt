package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.Step3CalibrationState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.util.Locale
import kotlin.math.exp

data class CalibratedCarEvaluation(
    val vehicle: VehicleType,
    val lineupPosition: Int,
    val effectiveSpeed: Double,
    val speedProbPercent: Double,
    val ocrOdds: Double?,
    val impliedProbPercent: Double?,
    val edgePercent: Double?,
    val momentumProbPercent: Double,
    val calibratedProbPercent: Double
)

data class CalibratedPredictionResult(
    val candidates: List<VehicleType>,
    val speedResult: WeightedSpeedResult,
    val carEvaluations: List<CalibratedCarEvaluation>,
    val recommendedPick: VehicleType?, // null when Signal == SKIP
    val rawTopCar: VehicleType,
    val signal: SpeedSignal,
    val shortStatusPill: String,
    val confidenceLabel: String,
    val reason: String,
    val predictedHiddenTracks: List<String>,
    val speedPick: VehicleType,
    val oddsPick: VehicleType?,
    val momentumPick: VehicleType
) {
    fun probabilityFor(car: VehicleType): Double =
        carEvaluations.firstOrNull { it.vehicle == car }?.calibratedProbPercent ?: 0.0

    fun toDetailsSummary(): String =
        carEvaluations.joinToString(" | ") { eval ->
            val oddsTag = eval.ocrOdds?.let { String.format(Locale.US, " @%.2fx", it) }.orEmpty()
            String.format(
                Locale.US,
                "%s %.1f%% (Spd %.0f%s)",
                eval.vehicle.name,
                eval.calibratedProbPercent,
                eval.effectiveSpeed,
                oddsTag
            )
        }
}

data class SelfTrainerOutcomeResult(
    val updatedCalibration: Step3CalibrationState,
    val hiddenTrackHit: Boolean?,
    val speedSignal: SpeedSignal,
    val effectiveSpeedDetails: String
)

data class Step3InsightsSummary(
    val evaluatedRounds: Int,
    val highConfidenceEvaluated: Int,
    val highConfidenceHitRatePercent: Double,
    val skipCount: Int,
    val skipRatePercent: Double,
    val upsetAlertCount: Int,
    val upsetHitRatePercent: Double,
    val hiddenTrackEvaluated: Int,
    val hiddenTrackAccuracyPercent: Double,
    val speedWeightPercent: Double,
    val oddsWeightPercent: Double,
    val momentumWeightPercent: Double
)

/**
 * Coordinates the Step 3 physics + market + recency prediction pipeline and performs online
 * calibration updates after each completed round (both live captures and historical imports).
 */
class SelfTrainer(
    private val speedEngine: WeightedSpeedEngine = WeightedSpeedEngine()
) {

    fun evaluateLiveRace(
        candidates: List<VehicleType>,
        scenarios: List<TrackScenario>,
        visibleTrackHint: TrackType? = null,
        visibleSegments: Map<TrackType, Double> = emptyMap(),
        oddsByVehicle: Map<VehicleType, Double> = emptyMap(),
        history: List<RaceRound> = emptyList(),
        speedMatrix: SpeedMatrix = SpeedMatrix.DEFAULT,
        calibration: Step3CalibrationState = Step3CalibrationState(),
        hiddenPrediction: HiddenTrackPredictionResult? = null
    ): CalibratedPredictionResult {
        require(candidates.isNotEmpty()) { "candidates must not be empty" }

        val effectiveScenarios = if (scenarios.isNotEmpty()) {
            scenarios
        } else {
            val fallbackTrack = visibleTrackHint ?: TrackType.HIGH
            listOf(
                TrackScenario(
                    name = HiddenTrackPredictor.formatMixScenarioName("Scenario A", mapOf(fallbackTrack to 1.0)),
                    probability = 1.0,
                    trackMix = mapOf(fallbackTrack to 1.0)
                )
            )
        }

        val speedResult = speedEngine.evaluate(
            candidates = candidates,
            scenarios = effectiveScenarios,
            oddsByVehicle = oddsByVehicle,
            matrix = speedMatrix
        )

        val momentumProbs = computeRecentMomentumProbabilities(candidates, history)
        val hasValidOdds = speedResult.hasOddsComparison &&
            speedResult.evaluations.all { it.impliedProbPercent != null }

        // Normalize weights across available pillars (if OCR odds unavailable, redistribute oddsWeight proportionally)
        val rawSpeedW = calibration.normalizedSpeedWeight
        val rawOddsW = if (hasValidOdds) calibration.normalizedOddsWeight else 0.0
        val rawMomW = calibration.normalizedMomentumWeight
        val activeSum = (rawSpeedW + rawOddsW + rawMomW).coerceAtLeast(1e-6)
        val wSpeed = rawSpeedW / activeSum
        val wOdds = rawOddsW / activeSum
        val wMom = rawMomW / activeSum

        val speedEvalByCar = speedResult.evaluations.associateBy { it.vehicle }

        val rawCombined = linkedMapOf<VehicleType, Double>()
        for (car in candidates) {
            val spdEval = speedEvalByCar[car]
            val spdProb = spdEval?.speedProbPercent ?: (100.0 / candidates.size)
            val impliedProb = spdEval?.impliedProbPercent ?: spdProb
            val momProb = momentumProbs[car] ?: (100.0 / candidates.size)

            val combined = (wSpeed * spdProb) + (wOdds * impliedProb) + (wMom * momProb)
            rawCombined[car] = combined.coerceAtLeast(0.01)
        }

        val totalCombined = rawCombined.values.sum().coerceAtLeast(1e-6)
        val unsortedEvals = candidates.mapIndexed { idx, car ->
            val spdEval = speedEvalByCar[car]
            val spdProb = spdEval?.speedProbPercent ?: (100.0 / candidates.size)
            val calibratedPct = (rawCombined.getValue(car) / totalCombined) * 100.0
            CalibratedCarEvaluation(
                vehicle = car,
                lineupPosition = idx,
                effectiveSpeed = spdEval?.effectiveSpeed ?: 0.0,
                speedProbPercent = spdProb,
                ocrOdds = spdEval?.ocrOdds,
                impliedProbPercent = spdEval?.impliedProbPercent,
                edgePercent = spdEval?.edgePercent,
                momentumProbPercent = momentumProbs[car] ?: (100.0 / candidates.size),
                calibratedProbPercent = calibratedPct
            )
        }

        val sortedEvals = unsortedEvals.sortedWith(
            compareByDescending<CalibratedCarEvaluation> { it.effectiveSpeed }
                .thenByDescending { it.calibratedProbPercent }
        )

        val rawTopCar = sortedEvals.first().vehicle
        val oddsPick = if (hasValidOdds) {
            speedResult.evaluations
                .filter { it.ocrOdds != null }
                .minByOrNull { it.ocrOdds!! }
                ?.vehicle
        } else {
            null
        }
        val momentumPick = momentumProbs.maxByOrNull { it.value }?.key ?: rawTopCar

        val recommendedPick = if (speedResult.signal == SpeedSignal.SKIP) {
            null
        } else {
            rawTopCar
        }

        val shortStatusPill = buildShortStatusPill(
            speedResult = speedResult,
            speedWinner = speedResult.speedWinner,
            oddsPick = oddsPick
        )

        val confidenceLabel = when (speedResult.signal) {
            SpeedSignal.HIGH_CONFIDENCE -> "HIGH"
            SpeedSignal.UPSET_ALERT -> "UPSET"
            SpeedSignal.SKIP -> "SKIP"
        }

        val hiddenCandidates = hiddenPrediction?.topHiddenCandidates
            ?.filter { it.hiddenTrack !in visibleSegments.keys }
            ?.take(2)
            ?.map { it.hiddenTrack.name }
            ?: emptyList()

        return CalibratedPredictionResult(
            candidates = candidates,
            speedResult = speedResult,
            carEvaluations = sortedEvals,
            recommendedPick = recommendedPick,
            rawTopCar = rawTopCar,
            signal = speedResult.signal,
            shortStatusPill = shortStatusPill,
            confidenceLabel = confidenceLabel,
            reason = speedResult.reason,
            predictedHiddenTracks = hiddenCandidates,
            speedPick = speedResult.speedWinner,
            oddsPick = oddsPick,
            momentumPick = momentumPick
        )
    }

    fun trainOnCompletedRound(
        calibration: Step3CalibrationState,
        actualWinner: VehicleType,
        actualSegments: Map<TrackType, Double>,
        visibleHintSegments: Map<TrackType, Double> = emptyMap(),
        previousRoundTracks: List<TrackType> = emptyList(),
        prediction: CalibratedPredictionResult? = null
    ): SelfTrainerOutcomeResult {
        val currentTable = HiddenTrackTransitionTable.fromJson(calibration.transitionStateJson)
        val anchorHint: Pair<TrackType, Double>? = visibleHintSegments.entries.minByOrNull { it.value }
            ?.let { it.key to it.value }
            ?: if (actualSegments.size > 1) {
                actualSegments.entries.minByOrNull { it.value }?.let { it.key to it.value }
            } else {
                null
            }

        val updatedTable = HiddenTrackPredictor.recordObservation(
            table = currentTable,
            revealedMixPercent = actualSegments,
            previousRoundTracks = previousRoundTracks,
            visibleHint = anchorHint,
            observationWeight = 1.0
        )

        // Check Hidden Track hit when betting phase had unknown ??? segments
        var hiddenEvaluated = calibration.hiddenTrackEvaluated
        var hiddenHits = calibration.hiddenTrackHits
        var hiddenTrackHit: Boolean? = null

        val predictedHiddenNames = prediction?.predictedHiddenTracks.orEmpty()
        if (predictedHiddenNames.isNotEmpty() && actualSegments.isNotEmpty()) {
            val hiddenActual = if (visibleHintSegments.isNotEmpty()) {
                actualSegments.filterKeys { it !in visibleHintSegments.keys }
            } else {
                // Compare against top predicted tracks vs revealed non-primary or primary tracks
                actualSegments
            }
            val actualHiddenTop = hiddenActual.maxByOrNull { it.value }?.key
            if (actualHiddenTop != null && actualSegments.size > visibleHintSegments.size) {
                hiddenEvaluated++
                val isHit = predictedHiddenNames.any { it.equals(actualHiddenTop.name, ignoreCase = true) }
                if (isHit) hiddenHits++
                hiddenTrackHit = isHit
            }
        }

        // Update signal performance stats & online calibration weights
        var evaluatedRounds = calibration.evaluatedRounds
        var highConfEval = calibration.highConfidenceEvaluated
        var highConfHits = calibration.highConfidenceHits
        var upsetCount = calibration.upsetAlertCount
        var upsetHits = calibration.upsetHits
        var skipCount = calibration.skipCount

        var newSpeedW = calibration.speedWeight
        var newOddsW = calibration.oddsWeight
        var newMomW = calibration.momentumWeight

        val activeSignal = prediction?.signal ?: SpeedSignal.HIGH_CONFIDENCE
        val effectiveSpeedDetails = prediction?.toDetailsSummary().orEmpty()

        if (prediction != null) {
            evaluatedRounds++
            val winnerCorrect = prediction.rawTopCar == actualWinner
            when (prediction.signal) {
                SpeedSignal.HIGH_CONFIDENCE -> {
                    highConfEval++
                    if (winnerCorrect) highConfHits++
                }
                SpeedSignal.UPSET_ALERT -> {
                    upsetCount++
                    if (winnerCorrect) upsetHits++
                }
                SpeedSignal.SKIP -> {
                    skipCount++
                }
            }

            // Online weight calibration update (lr = 1.6, floor = 8.0, ceiling = 80.0)
            val winnerEval = prediction.carEvaluations.firstOrNull { it.vehicle == actualWinner }
            if (winnerEval != null) {
                val baseline = 100.0 / prediction.candidates.size.coerceAtLeast(1)
                val speedSignalDelta = (winnerEval.speedProbPercent - baseline) / 100.0
                val momSignalDelta = (winnerEval.momentumProbPercent - baseline) / 100.0
                val hasOdds = winnerEval.impliedProbPercent != null
                val oddsSignalDelta = if (hasOdds) {
                    ((winnerEval.impliedProbPercent ?: baseline) - baseline) / 100.0
                } else {
                    0.0
                }

                val lr = 1.6
                newSpeedW = nudgeWeight(newSpeedW, speedSignalDelta, lr)
                newMomW = nudgeWeight(newMomW, momSignalDelta, lr)
                if (hasOdds) {
                    newOddsW = nudgeWeight(newOddsW, oddsSignalDelta, lr)
                }

                val normSum = (newSpeedW + newOddsW + newMomW).coerceAtLeast(1e-6)
                newSpeedW = (newSpeedW / normSum) * 100.0
                newOddsW = (newOddsW / normSum) * 100.0
                newMomW = (newMomW / normSum) * 100.0
            }
        }

        val updatedCalibration = Step3CalibrationState(
            speedWeight = newSpeedW,
            oddsWeight = newOddsW,
            momentumWeight = newMomW,
            evaluatedRounds = evaluatedRounds,
            highConfidenceEvaluated = highConfEval,
            highConfidenceHits = highConfHits,
            upsetAlertCount = upsetCount,
            upsetHits = upsetHits,
            skipCount = skipCount,
            hiddenTrackEvaluated = hiddenEvaluated,
            hiddenTrackHits = hiddenHits,
            transitionStateJson = updatedTable.toJson()
        )

        return SelfTrainerOutcomeResult(
            updatedCalibration = updatedCalibration,
            hiddenTrackHit = hiddenTrackHit,
            speedSignal = activeSignal,
            effectiveSpeedDetails = effectiveSpeedDetails
        )
    }

    /**
     * Chronologically replays imported Text or JSON historical rounds through [HiddenTrackPredictor]
     * and [SelfTrainer] so Markov transitions, calibration weights, and Step 3 accuracy metrics
     * calibrate immediately after import.
     */
    fun backTrainFromHistory(
        rounds: List<RaceRound>,
        startingCalibration: Step3CalibrationState = Step3CalibrationState(),
        speedMatrix: SpeedMatrix = SpeedMatrix.DEFAULT
    ): Step3CalibrationState {
        if (rounds.isEmpty()) return startingCalibration
        val sorted = rounds.sortedWith(compareBy({ it.timestampMillis }, { it.id }))
        var calibration = startingCalibration
        val accumulatedHistory = mutableListOf<RaceRound>()
        var previousTracks = emptyList<TrackType>()

        for (round in sorted) {
            val revealedMix = if (round.segmentPercentages.isNotEmpty()) {
                round.segmentPercentages
            } else {
                mapOf(round.trackType to 100.0)
            }

            // Simulate betting-time clue on multi-segment rounds so hidden-track accuracy back-trains
            val visibleHint: Map<TrackType, Double> = if (revealedMix.size > 1) {
                val anchor = revealedMix.entries.minByOrNull { it.value }!!
                mapOf(anchor.key to anchor.value)
            } else {
                mapOf(round.trackType to 100.0)
            }
            val unknownPct = (100.0 - visibleHint.values.sum()).coerceAtLeast(0.0)

            val currentTable = HiddenTrackTransitionTable.fromJson(calibration.transitionStateJson)
            val hiddenPred = HiddenTrackPredictor.predict(
                visibleSegments = visibleHint,
                unknownPercent = unknownPct,
                previousRoundTracks = previousTracks,
                history = accumulatedHistory,
                persistedTable = currentTable
            )

            val livePred = evaluateLiveRace(
                candidates = round.lineup,
                scenarios = hiddenPred.scenarios,
                visibleTrackHint = round.trackType,
                visibleSegments = visibleHint,
                oddsByVehicle = round.oddsMap,
                history = accumulatedHistory,
                speedMatrix = speedMatrix,
                calibration = calibration,
                hiddenPrediction = hiddenPred
            )

            val outcome = trainOnCompletedRound(
                calibration = calibration,
                actualWinner = round.winner,
                actualSegments = revealedMix,
                visibleHintSegments = if (revealedMix.size > 1) visibleHint else emptyMap(),
                previousRoundTracks = previousTracks,
                prediction = livePred
            )
            calibration = outcome.updatedCalibration
            accumulatedHistory.add(round)
            previousTracks = revealedMix.entries
                .sortedByDescending { it.value }
                .map { it.key }
        }
        return calibration
    }

    fun computeInsightsSummary(
        rounds: List<RaceRound>,
        brainState: AiBrainState
    ): Step3InsightsSummary {
        val cal = brainState.step3Calibration
        // Derive fallback counts from persisted RaceRound metadata if calibration counters are 0
        val highRounds = rounds.filter { it.speedSignal == SpeedSignal.HIGH_CONFIDENCE.name }
        val skipRounds = rounds.count { it.speedSignal == SpeedSignal.SKIP.name }
        val upsetRounds = rounds.filter { it.speedSignal == SpeedSignal.UPSET_ALERT.name }
        val hiddenEvaluatedRounds = rounds.filter { it.hiddenTrackHit != null }

        val evaluated = maxOf(cal.evaluatedRounds, rounds.count { it.speedSignal.isNotBlank() })
        val highEval = maxOf(cal.highConfidenceEvaluated, highRounds.size)
        val highHits = maxOf(
            cal.highConfidenceHits,
            highRounds.count { it.hitMissStatus.equals("HIT", ignoreCase = true) }
        )
        val skips = maxOf(cal.skipCount, skipRounds)
        val upsets = maxOf(cal.upsetAlertCount, upsetRounds.size)
        val upsetHits = maxOf(
            cal.upsetHits,
            upsetRounds.count { it.hitMissStatus.equals("HIT", ignoreCase = true) }
        )
        val hiddenEval = maxOf(cal.hiddenTrackEvaluated, hiddenEvaluatedRounds.size)
        val hiddenHits = maxOf(cal.hiddenTrackHits, hiddenEvaluatedRounds.count { it.hiddenTrackHit == true })

        return Step3InsightsSummary(
            evaluatedRounds = evaluated,
            highConfidenceEvaluated = highEval,
            highConfidenceHitRatePercent = if (highEval == 0) 0.0 else (highHits * 100.0) / highEval,
            skipCount = skips,
            skipRatePercent = if (evaluated == 0) 0.0 else (skips * 100.0) / evaluated,
            upsetAlertCount = upsets,
            upsetHitRatePercent = if (upsets == 0) 0.0 else (upsetHits * 100.0) / upsets,
            hiddenTrackEvaluated = hiddenEval,
            hiddenTrackAccuracyPercent = if (hiddenEval == 0) 0.0 else (hiddenHits * 100.0) / hiddenEval,
            speedWeightPercent = cal.normalizedSpeedWeight,
            oddsWeightPercent = cal.normalizedOddsWeight,
            momentumWeightPercent = cal.normalizedMomentumWeight
        )
    }

    private fun computeRecentMomentumProbabilities(
        candidates: List<VehicleType>,
        history: List<RaceRound>
    ): Map<VehicleType, Double> {
        val recent = history
            .sortedByDescending { it.timestampMillis }
            .take(RECENT_MOMENTUM_WINDOW)
        if (recent.isEmpty()) {
            val uniform = 100.0 / candidates.size.coerceAtLeast(1)
            return candidates.associateWith { uniform }
        }

        val scores = linkedMapOf<VehicleType, Double>()
        for (car in candidates) {
            // Smooth Dirichlet prior + exponential recency decay win rate among appearances
            var weightedWins = 0.65
            var weightedApps = 1.95
            recent.forEachIndexed { idx, r ->
                if (car in r.lineup) {
                    val decay = exp(-0.085 * idx)
                    weightedApps += decay
                    if (r.winner == car) {
                        weightedWins += decay
                    }
                }
            }
            scores[car] = (weightedWins / weightedApps).coerceAtLeast(0.05)
        }
        val total = scores.values.sum().coerceAtLeast(1e-6)
        return scores.mapValues { (_, s) -> (s / total) * 100.0 }
    }

    private fun buildShortStatusPill(
        speedResult: WeightedSpeedResult,
        speedWinner: VehicleType,
        oddsPick: VehicleType?
    ): String {
        return when (speedResult.signal) {
            SpeedSignal.HIGH_CONFIDENCE -> {
                if (oddsPick == speedWinner) {
                    "HIGH • Speed+Odds Agree"
                } else {
                    String.format(Locale.US, "HIGH • +%.1f%% Gap", speedResult.topTwoGapPercent)
                }
            }
            SpeedSignal.UPSET_ALERT -> {
                "ALERT • Upset Risk"
            }
            SpeedSignal.SKIP -> {
                if (speedResult.speedWinnerEdgePercent != null && speedResult.speedWinnerEdgePercent < 0.0) {
                    "SKIP • Low Edge"
                } else {
                    String.format(Locale.US, "SKIP • Tight %.0f%%", speedResult.topTwoGapPercent)
                }
            }
        }
    }

    private fun nudgeWeight(current: Double, signalDelta: Double, lr: Double): Double {
        val step = if (signalDelta >= 0.0) {
            lr * signalDelta.coerceAtMost(0.4) * 2.5
        } else {
            lr * signalDelta.coerceAtLeast(-0.3) * 1.4
        }
        return (current + step).coerceIn(MIN_WEIGHT_FLOOR, MAX_WEIGHT_CEIL)
    }

    companion object {
        private const val RECENT_MOMENTUM_WINDOW = 30
        private const val MIN_WEIGHT_FLOOR = 8.0
        private const val MAX_WEIGHT_CEIL = 80.0
    }
}
