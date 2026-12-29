package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

data class CouncilRaceContext(
    val trackType: TrackType,
    val trackSlot: Int,
    val candidates: List<VehicleType>,
    val descendingHistory: List<RaceRound>,
    val chronologicalHistory: List<RaceRound>,
    val brainState: AiBrainState,
    val adaptBaseline: AiPredictionResult,
    val aiEngine: AiScoringEngine
)

interface LocalRaceAiModel {
    val modelId: LocalAiModelId
    fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction
}

/**
 * Model 1: PatternBot — Exact Historical Recall
 * Matches exact (Track + Slot + Ordered Lineup) first, then exact (Track + Slot + Unordered
 * Lineup) with exponential recency weighting and gentle smoothing for rare matchups.
 */
object PatternBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.PATTERN_BOT

    private const val ORDERED_MULTIPLIER = 1.75
    private const val UNORDERED_MULTIPLIER = 1.0
    private const val RECENCY_DECAY = 0.90
    private const val PRIOR_ALPHA = 1.5

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val candidateSet = ctx.candidates.toSet()
        val orderedMatches = mutableListOf<RaceRound>()
        val unorderedMatches = mutableListOf<RaceRound>()

        for (round in ctx.descendingHistory) {
            if (round.trackType == ctx.trackType && round.trackSlot == ctx.trackSlot) {
                if (round.lineup == ctx.candidates) {
                    orderedMatches.add(round)
                } else if (round.lineup.toSet() == candidateSet) {
                    unorderedMatches.add(round)
                }
            }
        }

        val weightedWins = LinkedHashMap<VehicleType, Double>().apply {
            ctx.candidates.forEach { put(it, 0.0) }
        }
        val rawOrderedWins = LinkedHashMap<VehicleType, Int>().apply {
            ctx.candidates.forEach { put(it, 0) }
        }
        val rawUnorderedWins = LinkedHashMap<VehicleType, Int>().apply {
            ctx.candidates.forEach { put(it, 0) }
        }
        var totalWeightedMatches = 0.0

        orderedMatches.forEachIndexed { idx, r ->
            val w = ORDERED_MULTIPLIER * RECENCY_DECAY.pow(idx.toDouble())
            totalWeightedMatches += w
            if (r.winner in weightedWins) {
                weightedWins[r.winner] = (weightedWins[r.winner] ?: 0.0) + w
                rawOrderedWins[r.winner] = (rawOrderedWins[r.winner] ?: 0) + 1
            }
        }
        unorderedMatches.forEachIndexed { idx, r ->
            val w = UNORDERED_MULTIPLIER * RECENCY_DECAY.pow(idx.toDouble())
            totalWeightedMatches += w
            if (r.winner in weightedWins) {
                weightedWins[r.winner] = (weightedWins[r.winner] ?: 0.0) + w
                rawUnorderedWins[r.winner] = (rawUnorderedWins[r.winner] ?: 0) + 1
            }
        }

        val priorMean = 1.0 / ctx.candidates.size
        val smoothedRates = ctx.candidates.map { car ->
            val wWins = weightedWins[car] ?: 0.0
            (wWins + PRIOR_ALPHA * priorMean) / (totalWeightedMatches + PRIOR_ALPHA)
        }

        // Exponential temperature sharpening once sample evidence accumulates
        val probsMap = if (totalWeightedMatches <= 1e-6) {
            CouncilProbabilityUtil.normalizeTo100(ctx.candidates, List(ctx.candidates.size) { 33.3 })
        } else {
            val sharpened = smoothedRates.map { exp(it / 0.22) }
            CouncilProbabilityUtil.normalizeTo100(ctx.candidates, sharpened)
        }

        val topCar = ctx.candidates.maxByOrNull { probsMap[it] ?: 0.0 } ?: ctx.candidates.first()
        val sortedVals = probsMap.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val totalMatches = orderedMatches.size + unorderedMatches.size

        val confidence = when {
            totalMatches == 0 -> "LOW"
            (orderedMatches.size >= 3 || totalMatches >= 5) && margin >= 12.0 -> "HIGH"
            totalMatches >= 2 && margin >= 5.0 -> "MEDIUM"
            else -> "LOW"
        }

        val reason = when {
            orderedMatches.isNotEmpty() -> {
                val wins = rawOrderedWins[topCar] ?: 0
                "Exact L->R match: $wins/${orderedMatches.size} ${topCar.name} wins"
            }
            unorderedMatches.isNotEmpty() -> {
                val wins = rawUnorderedWins[topCar] ?: 0
                "Same 3-car trio at S${ctx.trackSlot}: $wins/${unorderedMatches.size} ${topCar.name}"
            }
            else -> "No exact ${ctx.trackType.name}-S${ctx.trackSlot} trio in memory yet"
        }

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probsMap,
            confidenceTier = confidence,
            reason = reason
        )
    }
}

/**
 * Model 2: AdaptBot — Dynamic 6-Factor Online Learning Engine
 * Runs the self-adjusting 6-factor scoring model (exact, slot, track, h2h, form, pos).
 */
object AdaptBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.ADAPT_BOT

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val base = ctx.adaptBaseline
        val probs = ctx.candidates.associateWith { car ->
            base.predictions.firstOrNull { it.vehicle == car }?.winProbabilityPercent ?: 33.3
        }
        val topPred = base.topPick
        val topCar = topPred?.vehicle ?: ctx.candidates.first()
        val conf = when {
            base.confidenceLabel.contains("HIGH", ignoreCase = true) -> "HIGH"
            base.confidenceLabel.contains("MED", ignoreCase = true) -> "MEDIUM"
            else -> "LOW"
        }
        val topFactor = listOf(
            "EXACT" to ctx.brainState.exactWeight,
            "SLOT" to ctx.brainState.slotWeight,
            "TRACK" to ctx.brainState.trackWeight,
            "H2H" to ctx.brainState.h2hWeight,
            "FORM" to ctx.brainState.formWeight,
            "POS" to ctx.brainState.posWeight
        ).maxByOrNull { it.second }
        val signalText = topPred?.reasonTag?.takeIf { it.isNotBlank() } ?: "6-factor blend"
        val reason = if (topFactor != null) {
            String.format(Locale.US, "%s (Top wt: %s %.0f%%)", signalText, topFactor.first, topFactor.second)
        } else {
            signalText
        }

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }
}

/**
 * Model 3: EloBot — Head-to-Head & Per-Track Elo Rating Engine
 * Replays race history chronologically updating pairwise Elo ratings overall and per track.
 */
object EloBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.ELO_BOT

    private const val INITIAL_ELO = 1500.0
    private const val K_GLOBAL = 28.0
    private const val K_TRACK = 32.0
    private const val ELO_SCALE = 175.0

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val globalElo = EnumMapLike.vehicles(INITIAL_ELO)
        val trackElo = TrackType.entries.associateWith { EnumMapLike.vehicles(INITIAL_ELO) }

        for (round in ctx.chronologicalHistory) {
            val winner = round.winner
            val losers = round.lineup.filter { it != winner }
            if (losers.isEmpty()) continue
            val tMap = trackElo[round.trackType] ?: continue

            for (loser in losers) {
                val wGlobal = globalElo[winner] ?: INITIAL_ELO
                val lGlobal = globalElo[loser] ?: INITIAL_ELO
                val expectedG = 1.0 / (1.0 + 10.0.pow((lGlobal - wGlobal) / 400.0))
                val deltaG = K_GLOBAL * (1.0 - expectedG) * 0.65
                globalElo[winner] = wGlobal + deltaG
                globalElo[loser] = lGlobal - deltaG

                val wTrack = tMap[winner] ?: INITIAL_ELO
                val lTrack = tMap[loser] ?: INITIAL_ELO
                val expectedT = 1.0 / (1.0 + 10.0.pow((lTrack - wTrack) / 400.0))
                val deltaT = K_TRACK * (1.0 - expectedT) * 0.65
                tMap[winner] = wTrack + deltaT
                tMap[loser] = lTrack - deltaT
            }
        }

        val currentTrackRatings = trackElo[ctx.trackType] ?: globalElo
        val effectiveRatings = ctx.candidates.associateWith { car ->
            0.42 * (globalElo[car] ?: INITIAL_ELO) + 0.58 * (currentTrackRatings[car] ?: INITIAL_ELO)
        }
        val meanRating = effectiveRatings.values.average()
        val expScores = ctx.candidates.map { car ->
            exp(((effectiveRatings[car] ?: INITIAL_ELO) - meanRating) / ELO_SCALE)
        }

        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, expScores)
        val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()
        val topElo = effectiveRatings[topCar] ?: INITIAL_ELO
        val oppAvgElo = ctx.candidates.filter { it != topCar }
            .map { effectiveRatings[it] ?: INITIAL_ELO }
            .average()
            .takeIf { !it.isNaN() } ?: INITIAL_ELO
        val edge = topElo - oppAvgElo

        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val conf = when {
            ctx.chronologicalHistory.size < 4 -> "LOW"
            margin >= 12.0 && abs(edge) >= 35.0 -> "HIGH"
            margin >= 5.0 -> "MEDIUM"
            else -> "LOW"
        }

        val edgeSign = if (edge >= 0) "+" else ""
        val reason = String.format(
            Locale.US,
            "%s Elo %.0f (%s%.0f vs field)",
            ctx.trackType.name,
            topElo,
            edgeSign,
            edge
        )

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }
}

/**
 * Model 4: TrendBot — Recent Momentum & Hot Streak Analyzer
 * Strictly inspects the most recent 35 rounds with steep exponential decay to spot hot streaks.
 */
object TrendBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.TREND_BOT

    private const val WINDOW_SIZE = 35
    private const val TIME_DECAY = 0.87
    private const val PRIOR_ALPHA = 1.8

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val recent = ctx.descendingHistory.take(WINDOW_SIZE)

        val scores = LinkedHashMap<VehicleType, Double>()
        val recentAppsMap = LinkedHashMap<VehicleType, Int>()
        val recentWinsMap = LinkedHashMap<VehicleType, Int>()
        val activeStreakMap = LinkedHashMap<VehicleType, Int>()

        for (car in ctx.candidates) {
            var decayedApps = 0.0
            var decayedWins = 0.0
            var rawApps = 0
            var rawWins = 0
            var streak = 0
            var streakBroken = false

            recent.forEachIndexed { idx, r ->
                if (car in r.lineup) {
                    val decay = TIME_DECAY.pow(idx.toDouble()) * if (r.trackType == ctx.trackType) 1.35 else 1.0
                    decayedApps += decay
                    rawApps++
                    if (r.winner == car) {
                        decayedWins += decay
                        rawWins++
                        if (!streakBroken) streak++
                    } else {
                        streakBroken = true
                    }
                }
            }

            val baseRate = (decayedWins + PRIOR_ALPHA * 0.333) / (decayedApps + PRIOR_ALPHA)
            val streakBonus = when {
                streak >= 3 -> 0.14
                streak == 2 -> 0.08
                streak == 1 -> 0.03
                else -> 0.0
            }
            scores[car] = baseRate + streakBonus
            recentAppsMap[car] = rawApps
            recentWinsMap[car] = rawWins
            activeStreakMap[car] = streak
        }

        val maxScore = scores.values.maxOrNull() ?: 0.333
        val expVals = ctx.candidates.map { car ->
            exp(((scores[car] ?: 0.333) - maxScore) / 0.16)
        }
        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, expVals)
        val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()

        val topApps = recentAppsMap[topCar] ?: 0
        val topWins = recentWinsMap[topCar] ?: 0
        val topStreak = activeStreakMap[topCar] ?: 0
        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)

        val conf = when {
            recent.size < 4 || topApps == 0 -> "LOW"
            (topStreak >= 2 || topApps >= 4) && margin >= 12.0 -> "HIGH"
            margin >= 5.0 -> "MEDIUM"
            else -> "LOW"
        }

        val reason = if (topApps > 0) {
            "Hot L${recent.size}: $topWins/$topApps wins • Streak $topStreak"
        } else {
            "No appearances in last ${recent.size} rounds"
        }

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }
}

/**
 * Model 5: BayesBot — Laplace-Smoothed Naive Bayes Classifier
 * Computes posterior odds from P(Win|Track), P(Win|Slot), P(Win|Pos), and P(Win|Class)
 * with Laplace smoothing to avoid zero-probability collapse on unseen matchups.
 */
object BayesBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.BAYES_BOT

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val totalRounds = ctx.descendingHistory.size
        val slot = ctx.trackSlot.coerceIn(1, 3)

        val logLikelihoods = LinkedHashMap<VehicleType, Double>()
        val pTrackByCar = LinkedHashMap<VehicleType, Double>()
        val pSlotByCar = LinkedHashMap<VehicleType, Double>()
        val pClassByCar = LinkedHashMap<VehicleType, Double>()

        val globalPosWins = IntArray(3)
        for (r in ctx.descendingHistory) {
            val winPos = r.lineup.indexOf(r.winner)
            if (winPos in 0..2) {
                globalPosWins[winPos]++
            }
        }

        ctx.candidates.forEachIndexed { posIdx, car ->
            var gApps = 0
            var gWins = 0
            var tApps = 0
            var tWins = 0
            var sApps = 0
            var sWins = 0
            var carPosApps = 0
            var carPosWins = 0

            for (r in ctx.descendingHistory) {
                val carIdx = r.lineup.indexOf(car)
                if (carIdx < 0) continue

                gApps++
                val won = r.winner == car
                if (won) gWins++

                if (r.trackType == ctx.trackType) {
                    tApps++
                    if (won) tWins++
                }
                if (r.trackSlot == slot) {
                    sApps++
                    if (won) sWins++
                }
                if (carIdx == posIdx) {
                    carPosApps++
                    if (won) carPosWins++
                }
            }

            // Laplace-smoothed conditional probabilities (k = 3 classes)
            val pClass = (gWins + 1.2) / (gApps + 3.6)
            val pTrack = (tWins + 1.0) / (tApps + 3.0)
            val pSlot = (sWins + 1.0) / (sApps + 3.0)
            val pCarPos = (carPosWins + 1.0) / (carPosApps + 3.0)
            val pGlobalPos = (globalPosWins.getOrElse(posIdx) { 0 } + 1.0) / (totalRounds + 3.0)
            val pPos = 0.60 * pCarPos + 0.40 * pGlobalPos

            pTrackByCar[car] = pTrack
            pSlotByCar[car] = pSlot
            pClassByCar[car] = pClass

            // Tempered Naive Bayes log-posterior so correlated factors calibrate smoothly
            val logPost = 0.36 * (ln(pClass) + ln(pTrack) + ln(pSlot) + 0.75 * ln(pPos))
            logLikelihoods[car] = logPost
        }

        val maxLog = logLikelihoods.values.maxOrNull() ?: 0.0
        val posteriors = ctx.candidates.map { car ->
            exp((logLikelihoods[car] ?: maxLog) - maxLog)
        }
        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, posteriors)
        val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()

        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val conf = when {
            totalRounds < 4 -> "LOW"
            totalRounds >= 12 && margin >= 10.0 -> "HIGH"
            margin >= 5.0 -> "MEDIUM"
            else -> "LOW"
        }

        val pt = ((pTrackByCar[topCar] ?: 0.333) * 100.0).roundToInt()
        val ps = ((pSlotByCar[topCar] ?: 0.333) * 100.0).roundToInt()
        val pc = ((pClassByCar[topCar] ?: 0.333) * 100.0).roundToInt()
        val reason = "Bayes P(T)=$pt% • P(S)=$ps% • P(Cls)=$pc%"

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }
}

/**
 * Model 6: PhysicsBot — Track-Physics & Slot Heuristic Engine
 * Blends baseline terrain synergy with learned per-track win rates and track+slot card bias.
 */
object PhysicsBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.PHYSICS_BOT

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val trackRounds = ctx.descendingHistory.filter { it.trackType == ctx.trackType }
        val exactSlotRounds = trackRounds.filter { it.trackSlot == ctx.trackSlot }

        val slotPosWins = IntArray(3)
        for (r in exactSlotRounds) {
            val idx = r.lineup.indexOf(r.winner)
            if (idx in 0..2) slotPosWins[idx]++
        }

        val rawScores = LinkedHashMap<VehicleType, Double>()
        val affinities = LinkedHashMap<VehicleType, Double>()

        ctx.candidates.forEachIndexed { posIdx, car ->
            val terrainAffinity = ctx.aiEngine.trackVehicleAffinity(ctx.trackType, car)
            affinities[car] = terrainAffinity

            val tApps = trackRounds.count { car in it.lineup }
            val tWins = trackRounds.count { it.winner == car }
            val learnedTrackRate = (tWins + 3.0 * terrainAffinity) / (tApps + 3.0)

            val slotPosRate = (slotPosWins[posIdx] + 3.0 * 0.333) / (exactSlotRounds.size + 3.0)

            rawScores[car] = 0.52 * terrainAffinity + 0.33 * learnedTrackRate + 0.15 * slotPosRate
        }

        val maxRaw = rawScores.values.maxOrNull() ?: 0.5
        val expScores = ctx.candidates.map { car ->
            exp(((rawScores[car] ?: maxRaw) - maxRaw) / 0.15)
        }
        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, expScores)
        val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()
        val topPos = ctx.candidates.indexOf(topCar).coerceAtLeast(0)
        val affPct = ((affinities[topCar] ?: 0.5) * 100.0).roundToInt()

        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val conf = when {
            margin >= 14.0 -> "HIGH"
            margin >= 6.0 -> "MEDIUM"
            else -> "LOW"
        }

        val slotBiasPct = (((slotPosWins[topPos] + 1.0) / (exactSlotRounds.size + 3.0)) * 100.0).roundToInt()
        val reason = "${ctx.trackType.name} synergy $affPct% • S${ctx.trackSlot} C${topPos + 1} $slotBiasPct%"

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }
}

private object EnumMapLike {
    fun vehicles(initialValue: Double): MutableMap<VehicleType, Double> =
        VehicleType.entries.associateWithTo(LinkedHashMap()) { initialValue }
}

internal object CouncilProbabilityUtil {
    fun normalizeTo100(
        cars: List<VehicleType>,
        rawValues: List<Double>
    ): Map<VehicleType, Double> {
        if (cars.isEmpty()) return emptyMap()
        val clean = rawValues.map { it.coerceAtLeast(0.0) }
        val sum = clean.sum()
        val scaled = if (sum > 1e-9) {
            clean.map { (it / sum) * 100.0 }
        } else {
            List(cars.size) { 100.0 / cars.size }
        }

        val tenths = scaled.map { (it * 10.0).roundToInt() }.toMutableList()
        val diff = 1000 - tenths.sum()
        if (diff != 0) {
            val adjustIdx = if (diff > 0) {
                scaled.indices.maxByOrNull { scaled[it] } ?: 0
            } else {
                scaled.indices.filter { tenths[it] > 0 }.maxByOrNull { tenths[it] } ?: 0
            }
            tenths[adjustIdx] = (tenths[adjustIdx] + diff).coerceAtLeast(0)
        }

        return cars.indices.associate { idx ->
            cars[idx] to (tenths[idx] / 10.0)
        }
    }
}
