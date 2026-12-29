package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.util.Locale
import kotlin.math.abs

/**
 * Classification comparing normalized effective-speed probabilities against OCR-read betting odds.
 */
enum class SpeedSignal(val label: String) {
    HIGH_CONFIDENCE("HIGH CONFIDENCE"),
    UPSET_ALERT("UPSET ALERT"),
    SKIP("SKIP")
}

/**
 * A single track-composition scenario and the probability that this scenario occurs.
 *
 * Both [probability] and the values inside [trackMix] accept either fractions summing to `1.0`
 * (e.g., `0.6, 0.4`) or percentages summing to `100.0` (e.g., `60.0, 40.0`); the engine
 * normalizes positive finite weights automatically.
 */
data class TrackScenario(
    val name: String = "",
    val probability: Double,
    val trackMix: Map<TrackType, Double>
) {
    companion object {
        /** Convenience builder for a single deterministic track mix (`probability = 1.0`). */
        fun single(trackMix: Map<TrackType, Double>, name: String = "Single"): TrackScenario =
            TrackScenario(name = name, probability = 1.0, trackMix = trackMix)

        /** Convenience builder for a 100% single-surface scenario. */
        fun pureTrack(track: TrackType, probability: Double = 1.0): TrackScenario =
            TrackScenario(name = track.name, probability = probability, trackMix = mapOf(track to 1.0))
    }
}

/** Configurable decision thresholds for [WeightedSpeedEngine]. */
data class WeightedSpeedConfig(
    val skipGapPercent: Double = 10.0,
    val highConfidenceMinGapPercent: Double = 10.0,
    val upsetMinEdgePercent: Double = 8.0,
    val upsetMinSpeedProbGapPercent: Double = 10.0,
    val oddsTieTolerance: Double = 1e-6
)

/** Per-car output produced by [WeightedSpeedEngine]. */
data class CarSpeedEvaluation(
    val vehicle: VehicleType,
    val lineupPosition: Int,
    val effectiveSpeed: Double,
    val speedProbPercent: Double,
    val ocrOdds: Double? = null,
    val impliedProbPercent: Double? = null,
    val edgePercent: Double? = null,
    val isCrowdFavorite: Boolean = false
)

/** Complete evaluation for a race lineup (typically 3 cars). */
data class WeightedSpeedResult(
    val evaluations: List<CarSpeedEvaluation>,
    val signal: SpeedSignal,
    val speedWinner: VehicleType,
    val runnerUp: VehicleType?,
    val topTwoGapPercent: Double,
    val crowdFavorite: VehicleType?,
    val hasOddsComparison: Boolean,
    val speedWinnerEdgePercent: Double?,
    val reason: String
) {
    val topPick: CarSpeedEvaluation get() = evaluations.first()

    /** Returns the formatted summary string suitable for logs or overlays. */
    fun toSummary(): String = buildString {
        append("${signal.label}: ${speedWinner.name} ")
        append(String.format(Locale.US, "(%.1f%%, gap %.1f%%)", topPick.speedProbPercent, topTwoGapPercent))
        if (crowdFavorite != null) {
            append(" | Crowd: ${crowdFavorite.name}")
        }
        if (speedWinnerEdgePercent != null) {
            append(String.format(Locale.US, " | Edge: %+.1f%%", speedWinnerEdgePercent))
        }
    }
}

/**
 * Pure-Kotlin offline engine that computes each candidate car's Expected Effective Speed using:
 *
 * `EffectiveSpeed(car) = sum_over_scenarios(scenarioProb * sum_over_tracks(trackPercent * carSpeedOnTrack))`
 *
 * Effective speeds are normalized into win probabilities (`SpeedProb %`) and compared against
 * OCR-read odds to emit [SpeedSignal.HIGH_CONFIDENCE], [SpeedSignal.UPSET_ALERT], or [SpeedSignal.SKIP].
 */
class WeightedSpeedEngine(
    private val config: WeightedSpeedConfig = WeightedSpeedConfig()
) {

    /**
     * Evaluates the expected effective speed, normalized win probability, and odds signal for
     * every car in [candidates].
     */
    fun evaluate(
        candidates: List<VehicleType>,
        scenarios: List<TrackScenario>,
        oddsByVehicle: Map<VehicleType, Double> = emptyMap(),
        matrix: SpeedMatrix = SpeedMatrix.DEFAULT
    ): WeightedSpeedResult {
        require(candidates.isNotEmpty()) { "Candidate vehicle list must not be empty" }

        val normalizedScenarios = normalizeScenarios(scenarios)
        require(normalizedScenarios.isNotEmpty()) {
            "At least one scenario with positive probability and positive track mix is required"
        }

        // Compute Expected Effective Speed for each car across all normalized scenarios & tracks.
        val effectiveSpeeds = candidates.mapIndexed { index, vehicle ->
            var expectedSpeed = 0.0
            for (scenario in normalizedScenarios) {
                var scenarioSpeed = 0.0
                for ((track, trackShare) in scenario.normalizedTrackMix) {
                    scenarioSpeed += trackShare * matrix.getSpeed(track, vehicle)
                }
                expectedSpeed += scenario.normalizedProbability * scenarioSpeed
            }
            Triple(vehicle, index + 1, expectedSpeed.coerceAtLeast(0.0))
        }

        val totalEffectiveSpeed = effectiveSpeeds.sumOf { it.third }
        val speedProbs: Map<VehicleType, Double> = if (totalEffectiveSpeed > 0.0) {
            effectiveSpeeds.associate { (vehicle, _, speed) ->
                vehicle to (speed / totalEffectiveSpeed) * 100.0
            }
        } else {
            val equalShare = 100.0 / candidates.size
            effectiveSpeeds.associate { (vehicle, _, _) -> vehicle to equalShare }
        }

        // Parse OCR-read odds when valid positive odds exist for every candidate.
        val validOdds = candidates.mapNotNull { vehicle ->
            val odd = oddsByVehicle[vehicle]
            if (odd != null && odd.isFinite() && odd > 0.0) vehicle to odd else null
        }.toMap()
        val hasCompleteOdds = validOdds.size == candidates.size && candidates.isNotEmpty()

        val impliedProbs: Map<VehicleType, Double> = if (hasCompleteOdds) {
            val rawImplied = validOdds.mapValues { (_, odd) -> 1.0 / odd }
            val sumImplied = rawImplied.values.sum()
            if (sumImplied > 0.0 && sumImplied.isFinite()) {
                rawImplied.mapValues { (_, raw) -> (raw / sumImplied) * 100.0 }
            } else {
                emptyMap()
            }
        } else {
            emptyMap()
        }

        val hasOddsComparison = hasCompleteOdds && impliedProbs.size == candidates.size
        val crowdFavorite: VehicleType? = if (hasOddsComparison) {
            resolveUniqueLowestOddsVehicle(validOdds)
        } else {
            null
        }

        val evaluations = effectiveSpeeds
            .map { (vehicle, lineupPos, speed) ->
                val speedProb = speedProbs.getValue(vehicle)
                val odd = if (hasOddsComparison) validOdds[vehicle] else null
                val implied = if (hasOddsComparison) impliedProbs[vehicle] else null
                val edge = if (implied != null) speedProb - implied else null
                CarSpeedEvaluation(
                    vehicle = vehicle,
                    lineupPosition = lineupPos,
                    effectiveSpeed = speed,
                    speedProbPercent = speedProb,
                    ocrOdds = odd,
                    impliedProbPercent = implied,
                    edgePercent = edge,
                    isCrowdFavorite = crowdFavorite != null && vehicle == crowdFavorite
                )
            }
            .sortedWith(
                compareByDescending<CarSpeedEvaluation> { it.effectiveSpeed }
                    .thenBy { it.lineupPosition }
            )

        val winner = evaluations.first()
        val runnerUp = evaluations.getOrNull(1)
        val topTwoGapPercent = if (runnerUp != null) {
            (winner.speedProbPercent - runnerUp.speedProbPercent).coerceAtLeast(0.0)
        } else {
            100.0
        }

        val (signal, reason) = classifySignal(
            winner = winner,
            topTwoGapPercent = topTwoGapPercent,
            crowdFavorite = crowdFavorite,
            hasOddsComparison = hasOddsComparison
        )

        return WeightedSpeedResult(
            evaluations = evaluations,
            signal = signal,
            speedWinner = winner.vehicle,
            runnerUp = runnerUp?.vehicle,
            topTwoGapPercent = topTwoGapPercent,
            crowdFavorite = crowdFavorite,
            hasOddsComparison = hasOddsComparison,
            speedWinnerEdgePercent = winner.edgePercent,
            reason = reason
        )
    }

    /** Convenience helper when evaluating against a single known track percentage mix. */
    fun evaluateSingleMix(
        candidates: List<VehicleType>,
        trackMix: Map<TrackType, Double>,
        oddsByVehicle: Map<VehicleType, Double> = emptyMap(),
        matrix: SpeedMatrix = SpeedMatrix.DEFAULT
    ): WeightedSpeedResult = evaluate(
        candidates = candidates,
        scenarios = listOf(TrackScenario.single(trackMix)),
        oddsByVehicle = oddsByVehicle,
        matrix = matrix
    )

    private fun classifySignal(
        winner: CarSpeedEvaluation,
        topTwoGapPercent: Double,
        crowdFavorite: VehicleType?,
        hasOddsComparison: Boolean
    ): Pair<SpeedSignal, String> {
        // 1. Too close to call -> SKIP
        if (topTwoGapPercent < config.skipGapPercent) {
            return SpeedSignal.SKIP to String.format(
                Locale.US,
                "Top 2 cars too close (gap %.1f%% < %.1f%%)",
                topTwoGapPercent,
                config.skipGapPercent
            )
        }

        // 2. Clear speed gap without OCR odds -> HIGH CONFIDENCE (speed-only)
        if (!hasOddsComparison) {
            return if (topTwoGapPercent >= config.highConfidenceMinGapPercent) {
                SpeedSignal.HIGH_CONFIDENCE to String.format(
                    Locale.US,
                    "Clear speed winner %s (gap %.1f%%; OCR odds unavailable)",
                    winner.vehicle.name,
                    topTwoGapPercent
                )
            } else {
                SpeedSignal.SKIP to String.format(
                    Locale.US,
                    "Insufficient speed margin %.1f%% without OCR odds",
                    topTwoGapPercent
                )
            }
        }

        // 3. Tied lowest odds -> no unique crowd favorite
        if (crowdFavorite == null) {
            return SpeedSignal.SKIP to String.format(
                Locale.US,
                "OCR lowest odds are tied; skipping despite %.1f%% speed gap",
                topTwoGapPercent
            )
        }

        // 4. Speed winner matches lowest odds with clear margin -> HIGH CONFIDENCE
        if (winner.vehicle == crowdFavorite) {
            return if (topTwoGapPercent >= config.highConfidenceMinGapPercent) {
                SpeedSignal.HIGH_CONFIDENCE to String.format(
                    Locale.US,
                    "%s leads both speed math (gap %.1f%%) and lowest odds (%.2fx)",
                    winner.vehicle.name,
                    topTwoGapPercent,
                    winner.ocrOdds ?: 0.0
                )
            } else {
                SpeedSignal.SKIP to String.format(
                    Locale.US,
                    "Speed matches crowd but margin %.1f%% < %.1f%%",
                    topTwoGapPercent,
                    config.highConfidenceMinGapPercent
                )
            }
        }

        // 5. Crowd backs a different car; check if speed math strongly favors the speed winner -> UPSET ALERT
        val edge = winner.edgePercent ?: 0.0
        return if (
            topTwoGapPercent >= config.upsetMinSpeedProbGapPercent &&
            edge >= config.upsetMinEdgePercent
        ) {
            SpeedSignal.UPSET_ALERT to String.format(
                Locale.US,
                "Crowd backs %s, speed math favors %s (gap %.1f%%, edge %+.1f%%)",
                crowdFavorite.name,
                winner.vehicle.name,
                topTwoGapPercent,
                edge
            )
        } else {
            SpeedSignal.SKIP to String.format(
                Locale.US,
                "Crowd backs %s vs speed winner %s, but upset edge (%+.1f%%) is below %.1f%%",
                crowdFavorite.name,
                winner.vehicle.name,
                edge,
                config.upsetMinEdgePercent
            )
        }
    }

    private fun resolveUniqueLowestOddsVehicle(validOdds: Map<VehicleType, Double>): VehicleType? {
        val sorted = validOdds.entries.sortedBy { it.value }
        val lowest = sorted.firstOrNull() ?: return null
        val second = sorted.getOrNull(1)
        if (second != null && abs(second.value - lowest.value) <= config.oddsTieTolerance) {
            return null
        }
        return lowest.key
    }

    private data class NormalizedScenario(
        val normalizedProbability: Double,
        val normalizedTrackMix: Map<TrackType, Double>
    )

    private fun normalizeScenarios(scenarios: List<TrackScenario>): List<NormalizedScenario> {
        val valid = scenarios.mapNotNull { scenario ->
            val prob = scenario.probability
            if (!prob.isFinite() || prob <= 0.0) return@mapNotNull null

            val validTracks = scenario.trackMix.filterValues { it.isFinite() && it > 0.0 }
            val trackSum = validTracks.values.sum()
            if (trackSum <= 0.0 || !trackSum.isFinite()) return@mapNotNull null

            val normalizedMix = validTracks.mapValues { (_, weight) -> weight / trackSum }
            Triple(scenario.name, prob, normalizedMix)
        }

        val totalProb = valid.sumOf { it.second }
        if (totalProb <= 0.0 || !totalProb.isFinite()) return emptyList()

        return valid.map { (_, prob, normalizedMix) ->
            NormalizedScenario(
                normalizedProbability = prob / totalProb,
                normalizedTrackMix = normalizedMix
            )
        }
    }
}
