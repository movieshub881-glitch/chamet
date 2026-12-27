package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

data class FactorWeights(
    val trackAffinity: Double = 0.32,
    val historicalTrackSlot: Double = 0.28,
    val recentMomentum: Double = 0.18,
    val slotAndMatchup: Double = 0.12,
    val baseClass: Double = 0.10
)

data class VehiclePrediction(
    val vehicle: VehicleType,
    val winProbabilityPercent: Double,
    val compositeScore: Double,
    val trackAffinityScore: Double,
    val historicalWinRate: Double,
    val recentMomentumScore: Double,
    val matchupAndSlotScore: Double,
    val baseClassScore: Double,
    val trackSlotAppearances: Int,
    val reasonTag: String
)

data class AiPredictionResult(
    val trackType: TrackType,
    val trackSlot: Int,
    val predictions: List<VehiclePrediction>,
    val totalHistoryCount: Int,
    val trackSpecificHistoryCount: Int,
    val confidenceLabel: String
) {
    val topPick: VehiclePrediction? get() = predictions.firstOrNull()
}

class AiScoringEngine(
    private val weights: FactorWeights = FactorWeights(),
    private val softmaxTemperature: Double = 0.16
) {

    fun predict(
        trackType: TrackType,
        trackSlot: Int,
        candidates: List<VehicleType>,
        history: List<RaceRound>
    ): AiPredictionResult {
        require(candidates.isNotEmpty()) { "Candidate vehicle list must not be empty" }
        val normalizedSlot = trackSlot.coerceIn(1, 3)

        val orderedHistory = history.sortedByDescending { it.timestampMillis }
        val trackSlotRounds = orderedHistory.filter {
            it.trackType == trackType && it.trackSlot == normalizedSlot
        }
        val trackRounds = orderedHistory.filter { it.trackType == trackType }

        val rawScored = candidates.map { vehicle ->
            val affinity = trackVehicleAffinity(trackType, vehicle)

            // Factor 2: Bayesian smoothed win rate on exact Track+Slot, blended with Track-wide stats
            val exactApps = trackSlotRounds.count { vehicle in it.lineup }
            val exactWins = trackSlotRounds.count { it.winner == vehicle }
            val trackApps = trackRounds.count { vehicle in it.lineup }
            val trackWins = trackRounds.count { it.winner == vehicle }

            val priorWinRate = (0.20 + affinity * 0.25).coerceIn(0.15, 0.55)
            val blendedWins = exactWins * 1.4 + trackWins * 0.45
            val blendedApps = exactApps * 1.4 + trackApps * 0.45
            val bayesianTrackWinRate = (blendedWins + BAYESIAN_ALPHA * priorWinRate) /
                (blendedApps + BAYESIAN_ALPHA)

            // Factor 3: Exponentially decayed recent global form (last 30 rounds)
            val momentumScore = computeRecentMomentum(vehicle, orderedHistory, priorWinRate)

            // Factor 4: Slot bias + head-to-head matchup dominance against the other candidates
            val opponents = candidates.filter { it != vehicle }
            val matchupScore = computeSlotAndMatchupScore(
                vehicle = vehicle,
                slot = normalizedSlot,
                opponents = opponents,
                history = orderedHistory,
                fallbackPrior = priorWinRate
            )

            // Factor 5: Intrinsic base class rating
            val baseScore = vehicle.baseScore

            val composite =
                weights.trackAffinity * affinity +
                    weights.historicalTrackSlot * bayesianTrackWinRate +
                    weights.recentMomentum * momentumScore +
                    weights.slotAndMatchup * matchupScore +
                    weights.baseClass * baseScore

            val reason = buildReasonTag(
                affinity = affinity,
                exactApps = exactApps,
                exactWins = exactWins,
                momentum = momentumScore,
                matchup = matchupScore
            )

            RawCandidateScore(
                vehicle = vehicle,
                composite = composite,
                affinity = affinity,
                historicalWinRate = bayesianTrackWinRate,
                momentum = momentumScore,
                matchup = matchupScore,
                base = baseScore,
                exactApps = exactApps,
                reason = reason
            )
        }

        // Convert composite scores to calibrated probabilities via temperature-scaled softmax
        val maxComposite = rawScored.maxOf { it.composite }
        val expScores = rawScored.map { exp((it.composite - maxComposite) / softmaxTemperature) }
        val expSum = expScores.sum().coerceAtLeast(1e-9)

        val rawPercentages = expScores.map { (it / expSum) * 100.0 }
        val roundedPercentages = normalizePercentagesTo100(rawPercentages)

        val predictions = rawScored.mapIndexed { idx, item ->
            VehiclePrediction(
                vehicle = item.vehicle,
                winProbabilityPercent = roundedPercentages[idx],
                compositeScore = item.composite,
                trackAffinityScore = item.affinity,
                historicalWinRate = item.historicalWinRate,
                recentMomentumScore = item.momentum,
                matchupAndSlotScore = item.matchup,
                baseClassScore = item.base,
                trackSlotAppearances = item.exactApps,
                reasonTag = item.reason
            )
        }.sortedByDescending { it.winProbabilityPercent }

        val topProb = predictions.firstOrNull()?.winProbabilityPercent ?: 0.0
        val secondProb = predictions.getOrNull(1)?.winProbabilityPercent ?: 0.0
        val margin = topProb - secondProb

        val confidence = when {
            trackRounds.size >= 10 && margin >= 10.0 -> "HIGH"
            trackRounds.size >= 4 || margin >= 12.0 -> "MEDIUM"
            else -> "BASE"
        }

        return AiPredictionResult(
            trackType = trackType,
            trackSlot = normalizedSlot,
            predictions = predictions,
            totalHistoryCount = orderedHistory.size,
            trackSpecificHistoryCount = trackRounds.size,
            confidenceLabel = confidence
        )
    }

    private fun computeRecentMomentum(
        vehicle: VehicleType,
        orderedHistory: List<RaceRound>,
        prior: Double
    ): Double {
        var weightedWins = 0.0
        var weightedApps = 0.0
        val window = orderedHistory.take(30)

        window.forEachIndexed { index, round ->
            if (vehicle in round.lineup) {
                val decay = MOMENTUM_DECAY.pow(index.toDouble())
                weightedApps += decay
                if (round.winner == vehicle) {
                    weightedWins += decay
                }
            }
        }
        return (weightedWins + 2.5 * prior) / (weightedApps + 2.5)
    }

    private fun computeSlotAndMatchupScore(
        vehicle: VehicleType,
        slot: Int,
        opponents: List<VehicleType>,
        history: List<RaceRound>,
        fallbackPrior: Double
    ): Double {
        val slotRounds = history.filter { it.trackSlot == slot && vehicle in it.lineup }
        val slotWins = slotRounds.count { it.winner == vehicle }
        val slotRate = (slotWins + 3.0 * fallbackPrior) / (slotRounds.size + 3.0)

        if (opponents.isEmpty()) return slotRate

        val headToHeadRates = opponents.map { opp ->
            val shared = history.filter { vehicle in it.lineup && opp in it.lineup }
            val winsOverOpp = shared.count { it.winner == vehicle }
            (winsOverOpp + 2.0 * 0.5) / (shared.size + 4.0)
        }
        val avgH2H = headToHeadRates.average()
        return 0.45 * slotRate + 0.55 * avgH2H
    }

    private fun normalizePercentagesTo100(raw: List<Double>): List<Double> {
        if (raw.isEmpty()) return emptyList()
        val tenths = raw.map { (it * 10.0).roundToInt() }.toMutableList()
        val diff = 1000 - tenths.sum()
        if (diff != 0) {
            val maxIdx = raw.indices.maxByOrNull { raw[it] } ?: 0
            tenths[maxIdx] = (tenths[maxIdx] + diff).coerceAtLeast(0)
        }
        return tenths.map { it / 10.0 }
    }

    private fun buildReasonTag(
        affinity: Double,
        exactApps: Int,
        exactWins: Int,
        momentum: Double,
        matchup: Double
    ): String {
        val parts = mutableListOf<String>()
        if (affinity >= 0.78) {
            parts.add("Track Fit ${(affinity * 100).roundToInt()}%")
        } else if (affinity <= 0.40) {
            parts.add("Low Track Fit")
        }
        if (exactApps >= 2) {
            val pct = ((exactWins.toDouble() / exactApps) * 100).roundToInt()
            parts.add("Slot $exactWins/$exactApps ($pct%)")
        }
        if (momentum >= 0.48 && parts.size < 2) {
            parts.add("Hot Form")
        }
        if (matchup >= 0.54 && parts.size < 2) {
            parts.add("Matchup Edge")
        }
        return if (parts.isEmpty()) "Balanced Baseline" else parts.joinToString(" • ")
    }

    fun trackVehicleAffinity(track: TrackType, vehicle: VehicleType): Double {
        return TRACK_AFFINITY_MATRIX[track]?.get(vehicle) ?: 0.50
    }

    private data class RawCandidateScore(
        val vehicle: VehicleType,
        val composite: Double,
        val affinity: Double,
        val historicalWinRate: Double,
        val momentum: Double,
        val matchup: Double,
        val base: Double,
        val exactApps: Int,
        val reason: String
    )

    companion object {
        private const val BAYESIAN_ALPHA = 4.0
        private const val MOMENTUM_DECAY = 0.92

        private val TRACK_AFFINITY_MATRIX: Map<TrackType, Map<VehicleType, Double>> = mapOf(
            TrackType.HIGH to mapOf(
                VehicleType.SUPER to 0.94,
                VehicleType.SPORT to 0.90,
                VehicleType.CAR to 0.76,
                VehicleType.STOCK to 0.72,
                VehicleType.MOTOR to 0.62,
                VehicleType.SUV to 0.48,
                VehicleType.ORV to 0.36,
                VehicleType.MONSTER to 0.32,
                VehicleType.ATV to 0.30
            ),
            TrackType.EXP to mapOf(
                VehicleType.SPORT to 0.91,
                VehicleType.SUPER to 0.89,
                VehicleType.STOCK to 0.78,
                VehicleType.CAR to 0.75,
                VehicleType.MOTOR to 0.66,
                VehicleType.SUV to 0.56,
                VehicleType.ORV to 0.44,
                VehicleType.ATV to 0.38,
                VehicleType.MONSTER to 0.34
            ),
            TrackType.DIRT to mapOf(
                VehicleType.ORV to 0.91,
                VehicleType.ATV to 0.88,
                VehicleType.MONSTER to 0.82,
                VehicleType.SUV to 0.74,
                VehicleType.MOTOR to 0.69,
                VehicleType.STOCK to 0.52,
                VehicleType.CAR to 0.45,
                VehicleType.SPORT to 0.35,
                VehicleType.SUPER to 0.28
            ),
            TrackType.DESS to mapOf(
                VehicleType.ORV to 0.92,
                VehicleType.MONSTER to 0.87,
                VehicleType.ATV to 0.85,
                VehicleType.SUV to 0.76,
                VehicleType.MOTOR to 0.65,
                VehicleType.STOCK to 0.46,
                VehicleType.CAR to 0.40,
                VehicleType.SPORT to 0.31,
                VehicleType.SUPER to 0.26
            ),
            TrackType.BUMPY to mapOf(
                VehicleType.MONSTER to 0.93,
                VehicleType.ORV to 0.88,
                VehicleType.SUV to 0.80,
                VehicleType.ATV to 0.77,
                VehicleType.MOTOR to 0.64,
                VehicleType.STOCK to 0.49,
                VehicleType.CAR to 0.42,
                VehicleType.SPORT to 0.32,
                VehicleType.SUPER to 0.24
            ),
            TrackType.POT to mapOf(
                VehicleType.MONSTER to 0.92,
                VehicleType.ORV to 0.86,
                VehicleType.SUV to 0.79,
                VehicleType.MOTOR to 0.74,
                VehicleType.ATV to 0.73,
                VehicleType.STOCK to 0.50,
                VehicleType.CAR to 0.43,
                VehicleType.SPORT to 0.33,
                VehicleType.SUPER to 0.27
            )
        )
    }
}
