package com.chamet.autologger.ai

import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

data class VehicleFactorScores(
    val exact: Double,
    val slot: Double,
    val track: Double,
    val h2h: Double,
    val form: Double,
    val pos: Double
) {
    fun asArray(): DoubleArray = doubleArrayOf(exact, slot, track, h2h, form, pos)
}

data class VehiclePrediction(
    val vehicle: VehicleType,
    val lineupPosition: Int,
    val winProbabilityPercent: Double,
    val compositeScore: Double,
    val factors: VehicleFactorScores,
    val exactAppearances: Int,
    val exactWins: Int,
    val reasonTag: String
)

data class AiPredictionResult(
    val trackType: TrackType,
    val trackSlot: Int,
    val predictions: List<VehiclePrediction>,
    val brainStateSnapshot: AiBrainState,
    val totalHistoryCount: Int,
    val trackSpecificHistoryCount: Int,
    val confidenceLabel: String,
    val providerName: String = "Local AI",
    val providerModel: String = "",
    val visionReason: String = "",
    val agreementBadge: String = ""
) {
    val topPick: VehiclePrediction? get() = predictions.firstOrNull()
}

data class TrackInsight(
    val trackType: TrackType,
    val totalRounds: Int,
    val bestVehicle: VehicleType?,
    val bestVehicleWins: Int,
    val bestVehicleAppearances: Int,
    val winRatePercent: Double,
    val priorTopVehicle: VehicleType,
    val trackAiAccuracyPercent: Double?,
    val evaluatedRounds: Int
)

data class FactorWeightInfo(
    val key: String,
    val label: String,
    val weightPercent: Double,
    val baselinePercent: Double
) {
    val deltaPercent: Double get() = weightPercent - baselinePercent
}

data class AiInsightsSummary(
    val totalRounds: Int,
    val evaluatedRounds: Int,
    val aiAccuracyPercent: Double,
    val currentWinStreak: Int,
    val currentLossStreak: Int,
    val bestWinStreak: Int,
    val worstLossStreak: Int,
    val bestPerformingFactor: FactorWeightInfo,
    val mostImprovedFactor: FactorWeightInfo?,
    val allFactorsSorted: List<FactorWeightInfo>,
    val trackInsights: List<TrackInsight>
)

class AiScoringEngine(
    private val softmaxTemperature: Double = 0.16
) {

    fun predict(
        trackType: TrackType,
        trackSlot: Int,
        candidates: List<VehicleType>,
        history: List<RaceRound>,
        brainState: AiBrainState = AiBrainState()
    ): AiPredictionResult {
        require(candidates.isNotEmpty()) { "Candidate vehicle list must not be empty" }
        val normalizedSlot = trackSlot.coerceIn(1, 3)

        val orderedHistory = history.sortedWith(
            compareByDescending<RaceRound> { it.timestampMillis }
                .thenByDescending { it.id }
        )
        val weightedHistory = orderedHistory.mapIndexed { index, round ->
            WeightedRound(
                round = round,
                weight = recencyWeightForIndex(index)
            )
        }
        val exactRounds = weightedHistory.filter {
            it.round.trackType == trackType && it.round.trackSlot == normalizedSlot
        }
        val trackRounds = weightedHistory.filter { it.round.trackType == trackType }
        val slotRounds = weightedHistory.filter { it.round.trackSlot == normalizedSlot }

        // Normalize 6 brain weights to proportions summing to 1.0
        val wExact = brainState.exactWeight / 100.0
        val wSlot = brainState.slotWeight / 100.0
        val wTrack = brainState.trackWeight / 100.0
        val wH2h = brainState.h2hWeight / 100.0
        val wForm = brainState.formWeight / 100.0
        val wPos = brainState.posWeight / 100.0
        val wSum = (wExact + wSlot + wTrack + wH2h + wForm + wPos).coerceAtLeast(1e-6)

        val rawScored = candidates.mapIndexed { posIndex, vehicle ->
            val affinity = trackVehicleAffinity(trackType, vehicle)
            val priorWinRate = (0.18 + affinity * 0.28).coerceIn(0.15, 0.56)

            // 1. EXACT: Recency-weighted Track + Slot empirical win rate (Bayesian smoothed)
            var exactApps = 0
            var exactWins = 0
            var weightedExactApps = 0.0
            var weightedExactWins = 0.0
            for (item in exactRounds) {
                if (vehicle in item.round.lineup) {
                    exactApps++
                    weightedExactApps += item.weight
                    if (item.round.winner == vehicle) {
                        exactWins++
                        weightedExactWins += item.weight
                    }
                }
            }
            val exactScore = (weightedExactWins + EXACT_ALPHA * priorWinRate) /
                (weightedExactApps + EXACT_ALPHA)

            // 2. SLOT: Recency-weighted win rate at this slot (1, 2, or 3) across races
            var slotApps = 0
            var slotWins = 0
            var weightedSlotApps = 0.0
            var weightedSlotWins = 0.0
            for (item in slotRounds) {
                if (vehicle in item.round.lineup) {
                    slotApps++
                    weightedSlotApps += item.weight
                    if (item.round.winner == vehicle) {
                        slotWins++
                        weightedSlotWins += item.weight
                    }
                }
            }
            val slotScore = (weightedSlotWins + SLOT_ALPHA * priorWinRate) /
                (weightedSlotApps + SLOT_ALPHA)

            // 3. TRACK: Terrain affinity blended with recency-weighted track-wide historical performance
            var weightedTrackApps = 0.0
            var weightedTrackWins = 0.0
            for (item in trackRounds) {
                if (vehicle in item.round.lineup) {
                    weightedTrackApps += item.weight
                    if (item.round.winner == vehicle) {
                        weightedTrackWins += item.weight
                    }
                }
            }
            val trackHistRate = (weightedTrackWins + TRACK_ALPHA * affinity) /
                (weightedTrackApps + TRACK_ALPHA)
            val trackScore = 0.55 * affinity + 0.45 * trackHistRate

            // 4. H2H: Recency-weighted head-to-head matchup dominance against lineup opponents
            val opponents = candidates.filter { it != vehicle }
            val h2hResult = computeHeadToHead(vehicle, opponents, weightedHistory)

            // 5. FORM: Exponentially decayed recent global momentum (last 30 races)
            val formScore = computeRecentForm(vehicle, orderedHistory, priorWinRate)

            // 6. POS: Recency-weighted lineup horizontal position (Car 1/2/3) win bias + base rating
            val posScore = computePositionScore(posIndex, vehicle, weightedHistory)

            val factors = VehicleFactorScores(
                exact = exactScore,
                slot = slotScore,
                track = trackScore,
                h2h = h2hResult.score,
                form = formScore,
                pos = posScore
            )

            val composite = (
                wExact * exactScore +
                    wSlot * slotScore +
                    wTrack * trackScore +
                    wH2h * h2hResult.score +
                    wForm * formScore +
                    wPos * posScore
                ) / wSum

            val reason = buildReasonBreakdown(
                factors = factors,
                exactApps = exactApps,
                weightedExactApps = weightedExactApps,
                weightedExactWins = weightedExactWins,
                slotApps = slotApps,
                weightedSlotApps = weightedSlotApps,
                weightedSlotWins = weightedSlotWins,
                h2hSamples = h2hResult.sharedRaces
            )

            RawCandidateScore(
                vehicle = vehicle,
                lineupPosition = posIndex,
                composite = composite,
                factors = factors,
                exactApps = exactApps,
                exactWins = exactWins,
                reason = reason
            )
        }

        val maxComposite = rawScored.maxOf { it.composite }
        val expScores = rawScored.map { exp((it.composite - maxComposite) / softmaxTemperature) }
        val expSum = expScores.sum().coerceAtLeast(1e-9)

        val rawPercentages = expScores.map { (it / expSum) * 100.0 }
        val roundedPercentages = normalizePercentagesTo100(rawPercentages)

        val predictions = rawScored.mapIndexed { idx, item ->
            VehiclePrediction(
                vehicle = item.vehicle,
                lineupPosition = item.lineupPosition,
                winProbabilityPercent = roundedPercentages[idx],
                compositeScore = item.composite,
                factors = item.factors,
                exactAppearances = item.exactApps,
                exactWins = item.exactWins,
                reasonTag = item.reason
            )
        }.sortedByDescending { it.winProbabilityPercent }

        val topProb = predictions.firstOrNull()?.winProbabilityPercent ?: 0.0
        val secondProb = predictions.getOrNull(1)?.winProbabilityPercent ?: 0.0
        val margin = topProb - secondProb
        val topPickExactApps = predictions.firstOrNull()?.exactAppearances ?: 0

        val confidence = calibrateConfidenceTier(
            totalHistorySize = orderedHistory.size,
            trackHistorySize = trackRounds.size,
            exactHistorySize = exactRounds.size,
            topPickExactApps = topPickExactApps,
            probabilityMargin = margin
        )

        return AiPredictionResult(
            trackType = trackType,
            trackSlot = normalizedSlot,
            predictions = predictions,
            brainStateSnapshot = brainState,
            totalHistoryCount = orderedHistory.size,
            trackSpecificHistoryCount = trackRounds.size,
            confidenceLabel = confidence
        )
    }

    fun calibrateConfidenceTier(
        totalHistorySize: Int,
        trackHistorySize: Int,
        exactHistorySize: Int,
        topPickExactApps: Int,
        probabilityMargin: Double
    ): String {
        return when {
            totalHistorySize < 4 || probabilityMargin < 5.0 -> CONFIDENCE_LOW_SKIP
            (exactHistorySize >= 5 || trackHistorySize >= 10 || (topPickExactApps >= 3 && trackHistorySize >= 6)) &&
                probabilityMargin >= 10.0 -> CONFIDENCE_HIGH
            (trackHistorySize >= 3 || exactHistorySize >= 2 || totalHistorySize >= 6) &&
                probabilityMargin >= 5.0 -> CONFIDENCE_MEDIUM
            else -> CONFIDENCE_LOW_SKIP
        }
    }

    /**
     * Online learning step updating AI accuracy stats, streak, and nudging the 6 active factor
     * weights with learning rate [learningRate] (default 1.2) and minimum floor [minWeightFloor] (2.0),
     * re-normalized so all 6 weights strictly sum to 100.0%.
     */
    fun updateAIBrain(
        currentBrain: AiBrainState,
        prediction: AiPredictionResult,
        actualWinner: VehicleType,
        learningRate: Double = DEFAULT_LEARNING_RATE,
        minWeightFloor: Double = MIN_WEIGHT_FLOOR
    ): AiBrainState {
        val topPick = prediction.topPick?.vehicle
        val isHit = topPick == actualWinner

        val newEvaluated = currentBrain.evaluatedCount + 1
        val newCorrect = if (isHit) currentBrain.correctCount + 1 else currentBrain.correctCount
        val newStreak = if (isHit) currentBrain.currentStreak + 1 else 0
        val newBestStreak = max(currentBrain.bestStreak, newStreak)

        val winnerPred = prediction.predictions.firstOrNull { it.vehicle == actualWinner }
        if (winnerPred == null || prediction.predictions.size < 2) {
            return currentBrain.copy(
                evaluatedCount = newEvaluated,
                correctCount = newCorrect,
                currentStreak = newStreak,
                bestStreak = newBestStreak
            )
        }

        val currentWeights = doubleArrayOf(
            currentBrain.exactWeight,
            currentBrain.slotWeight,
            currentBrain.trackWeight,
            currentBrain.h2hWeight,
            currentBrain.formWeight,
            currentBrain.posWeight
        )

        val updatedRaw = DoubleArray(6)
        val allFactorArrays = prediction.predictions.map { it.factors.asArray() }
        val winnerFactors = winnerPred.factors.asArray()

        for (k in 0 until 6) {
            val valuesForFactor = allFactorArrays.map { it[k] }
            val avg = valuesForFactor.average()
            val minVal = valuesForFactor.minOrNull() ?: avg
            val maxVal = valuesForFactor.maxOrNull() ?: avg
            val spread = maxVal - minVal

            val newWeight = if (spread > 1e-4) {
                val deltaFromAvg = winnerFactors[k] - avg
                // Normalize advantage into [-1.0, +1.0] relative to factor spread
                val normalizedSignal = (deltaFromAvg / (spread * 0.5)).coerceIn(-1.0, 1.0)
                max(minWeightFloor, currentWeights[k] + learningRate * normalizedSignal)
            } else {
                max(minWeightFloor, currentWeights[k])
            }
            updatedRaw[k] = newWeight
        }

        val normalized = normalizeWeightsWithFloor(
            raw = updatedRaw,
            floor = minWeightFloor,
            targetSum = 100.0
        )

        return AiBrainState(
            exactWeight = normalized[0],
            slotWeight = normalized[1],
            trackWeight = normalized[2],
            h2hWeight = normalized[3],
            formWeight = normalized[4],
            posWeight = normalized[5],
            evaluatedCount = newEvaluated,
            correctCount = newCorrect,
            currentStreak = newStreak,
            bestStreak = newBestStreak
        )
    }

    /**
     * Normalizes positive weights to sum exactly to [targetSum] (100.0) while preserving
     * every weight >= [floor] (2.0).
     */
    fun normalizeWeightsWithFloor(
        raw: DoubleArray,
        floor: Double = MIN_WEIGHT_FLOOR,
        targetSum: Double = 100.0
    ): DoubleArray {
        val n = raw.size
        require(n * floor <= targetSum) { "Floor sum exceeds targetSum" }

        val clamped = DoubleArray(n) { max(floor, raw[it]) }
        val fixed = BooleanArray(n)
        val result = DoubleArray(n)

        var remainingBudget = targetSum
        var changed = true
        while (changed) {
            changed = false
            var freeSum = 0.0
            for (i in 0 until n) {
                if (!fixed[i]) freeSum += clamped[i]
            }
            if (freeSum <= 1e-9) {
                val freeCount = fixed.count { !it }.coerceAtLeast(1)
                val evenShare = (remainingBudget / freeCount).coerceAtLeast(floor)
                for (i in 0 until n) {
                    if (!fixed[i]) result[i] = evenShare
                }
                break
            }

            for (i in 0 until n) {
                if (!fixed[i]) {
                    val scaled = clamped[i] * (remainingBudget / freeSum)
                    if (scaled <= floor + 1e-9) {
                        result[i] = floor
                        fixed[i] = true
                        remainingBudget -= floor
                        changed = true
                    } else {
                        result[i] = scaled
                    }
                }
            }
        }

        // Round to 1 decimal place and reconcile any 0.1% drift onto the largest non-floor weight
        val tenths = IntArray(n) { (result[it] * 10.0).roundToInt() }
        val floorTenths = (floor * 10.0).roundToInt()
        for (i in 0 until n) {
            if (tenths[i] < floorTenths) tenths[i] = floorTenths
        }

        val targetTenths = (targetSum * 10.0).roundToInt()
        var diff = targetTenths - tenths.sum()
        while (diff != 0) {
            val adjustIdx = if (diff > 0) {
                tenths.indices.maxByOrNull { tenths[it] } ?: 0
            } else {
                tenths.indices.filter { tenths[it] > floorTenths }.maxByOrNull { tenths[it] } ?: 0
            }
            val step = if (diff > 0) 1 else -1
            tenths[adjustIdx] += step
            diff -= step
        }

        return DoubleArray(n) { tenths[it] / 10.0 }
    }

    private data class WeightedRound(val round: RaceRound, val weight: Double)

    private data class H2hResult(val score: Double, val sharedRaces: Int)

    private fun recencyWeightForIndex(descendingIndex: Int): Double {
        if (descendingIndex <= 0) return 1.0
        return max(RECENCY_MIN_FLOOR, RECENCY_DECAY.pow(descendingIndex.toDouble()))
    }

    private fun computeHeadToHead(
        vehicle: VehicleType,
        opponents: List<VehicleType>,
        weightedHistory: List<WeightedRound>
    ): H2hResult {
        if (opponents.isEmpty()) return H2hResult(0.5, 0)
        var totalSharedCount = 0
        val rates = opponents.map { opp ->
            var sharedCount = 0
            var weightedShared = 0.0
            var weightedWinsOverOpp = 0.0
            for (item in weightedHistory) {
                val lineup = item.round.lineup
                if (vehicle in lineup && opp in lineup) {
                    sharedCount++
                    weightedShared += item.weight
                    if (item.round.winner == vehicle) {
                        weightedWinsOverOpp += item.weight
                    }
                }
            }
            totalSharedCount += sharedCount
            (weightedWinsOverOpp + 2.0 * 0.5) / (weightedShared + 4.0)
        }
        return H2hResult(rates.average(), totalSharedCount)
    }

    private fun computeRecentForm(
        vehicle: VehicleType,
        orderedHistory: List<RaceRound>,
        prior: Double
    ): Double {
        var weightedWins = 0.0
        var weightedApps = 0.0
        orderedHistory.take(30).forEachIndexed { index, round ->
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

    private fun computePositionScore(
        posIndex: Int,
        vehicle: VehicleType,
        weightedHistory: List<WeightedRound>
    ): Double {
        var weightedTotal = 0.0
        var weightedPosWins = 0.0
        for (item in weightedHistory) {
            weightedTotal += item.weight
            if (item.round.lineup.getOrNull(posIndex) == item.round.winner) {
                weightedPosWins += item.weight
            }
        }
        val posWinRate = (weightedPosWins + 3.0 * 0.333) / (weightedTotal + 3.0)
        return 0.45 * posWinRate + 0.55 * vehicle.baseScore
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

    private fun buildReasonBreakdown(
        factors: VehicleFactorScores,
        exactApps: Int,
        weightedExactApps: Double,
        weightedExactWins: Double,
        slotApps: Int,
        weightedSlotApps: Double,
        weightedSlotWins: Double,
        h2hSamples: Int
    ): String {
        val exactDisplayPct = if (exactApps > 0 && weightedExactApps > 1e-9) {
            ((weightedExactWins / weightedExactApps) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            (factors.exact * 100.0).roundToInt()
        }
        val slotDisplayPct = if (slotApps > 0 && weightedSlotApps > 1e-9) {
            ((weightedSlotWins / weightedSlotApps) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            (factors.slot * 100.0).roundToInt()
        }
        val trackDisplayPct = (factors.track * 100.0).roundToInt()
        val h2hDisplayPct = (factors.h2h * 100.0).roundToInt()
        val formDisplayPct = (factors.form * 100.0).roundToInt()

        val signals = mutableListOf<Pair<Double, String>>()
        if (exactApps > 0) {
            signals.add(factors.exact + 0.25 to "Exact $exactDisplayPct%")
        } else {
            signals.add(factors.track + 0.20 to "Track $trackDisplayPct%")
        }
        if (slotApps > 0) {
            signals.add(factors.slot + 0.15 to "Slot $slotDisplayPct%")
        } else if (exactApps == 0) {
            signals.add(factors.exact to "Exact $exactDisplayPct%")
        }
        if (h2hSamples > 0) {
            signals.add(factors.h2h + 0.10 to "H2H $h2hDisplayPct%")
        } else {
            signals.add(factors.form to "Form $formDisplayPct%")
        }
        if (signals.size < 3) {
            signals.add(factors.slot to "Slot $slotDisplayPct%")
        }

        return signals
            .distinctBy { it.second.substringBefore(" ") }
            .sortedByDescending { it.first }
            .take(3)
            .joinToString(" • ") { it.second }
    }

    fun trackVehicleAffinity(track: TrackType, vehicle: VehicleType): Double {
        return TRACK_AFFINITY_MATRIX[track]?.get(vehicle) ?: 0.50
    }

    fun computeInsights(
        rounds: List<RaceRound>,
        brainState: AiBrainState
    ): AiInsightsSummary {
        val chronological = rounds.sortedWith(
            compareBy<RaceRound> { it.timestampMillis }
                .thenBy { it.id }
        )

        val evaluatedFromRounds = chronological.filter {
            it.hitMissStatus == "HIT" || it.hitMissStatus == "MISS"
        }

        var currentWinStreak: Int
        var currentLossStreak = 0
        var bestWinStreak = brainState.bestStreak
        var worstLossStreak = 0
        var runningLoss = 0

        if (evaluatedFromRounds.isNotEmpty()) {
            var runningWin = 0
            for (r in evaluatedFromRounds) {
                if (r.hitMissStatus == "HIT") {
                    runningWin++
                    runningLoss = 0
                    if (runningWin > bestWinStreak) bestWinStreak = runningWin
                } else {
                    runningLoss++
                    runningWin = 0
                    if (runningLoss > worstLossStreak) worstLossStreak = runningLoss
                }
            }
            currentWinStreak = if (brainState.currentStreak > 0) brainState.currentStreak else runningWin
            currentLossStreak = if (currentWinStreak == 0) runningLoss else 0
        } else {
            currentWinStreak = brainState.currentStreak
        }

        val factorInfos = listOf(
            FactorWeightInfo("exact", "EXACT", brainState.exactWeight, 40.0),
            FactorWeightInfo("slot", "SLOT", brainState.slotWeight, 24.0),
            FactorWeightInfo("track", "TRACK", brainState.trackWeight, 16.0),
            FactorWeightInfo("h2h", "H2H", brainState.h2hWeight, 8.0),
            FactorWeightInfo("form", "FORM", brainState.formWeight, 7.0),
            FactorWeightInfo("pos", "POS", brainState.posWeight, 5.0)
        )
        val sortedFactors = factorInfos.sortedByDescending { it.weightPercent }
        val bestFactor = sortedFactors.first()
        val mostImproved = factorInfos
            .filter { it.deltaPercent > 0.05 }
            .maxByOrNull { it.deltaPercent }

        val trackInsights = TrackType.entries.map { track ->
            val trackRounds = chronological.filter { it.trackType == track }
            val priorTopVehicle = VehicleType.entries.maxByOrNull {
                trackVehicleAffinity(track, it)
            } ?: VehicleType.SPORT

            var bestVehicle: VehicleType? = null
            var bestWins = 0
            var bestApps = 0
            var bestRate = -1.0

            if (trackRounds.isNotEmpty()) {
                for (vehicle in VehicleType.entries) {
                    val apps = trackRounds.count { vehicle in it.lineup || it.winner == vehicle }
                    if (apps == 0) continue
                    val wins = trackRounds.count { it.winner == vehicle }
                    val rate = wins.toDouble() / apps.toDouble()
                    val isBetter = when {
                        rate > bestRate + 1e-9 -> true
                        abs(rate - bestRate) <= 1e-9 && wins > bestWins -> true
                        abs(rate - bestRate) <= 1e-9 && wins == bestWins && apps > bestApps -> true
                        abs(rate - bestRate) <= 1e-9 && wins == bestWins && apps == bestApps &&
                            bestVehicle != null &&
                            trackVehicleAffinity(track, vehicle) > trackVehicleAffinity(track, bestVehicle) -> true
                        else -> false
                    }
                    if (isBetter) {
                        bestVehicle = vehicle
                        bestWins = wins
                        bestApps = apps
                        bestRate = rate
                    }
                }
            }

            val trackEval = trackRounds.filter {
                it.hitMissStatus == "HIT" || it.hitMissStatus == "MISS"
            }
            val trackAcc = if (trackEval.isNotEmpty()) {
                (trackEval.count { it.hitMissStatus == "HIT" } * 100.0) / trackEval.size
            } else {
                null
            }

            TrackInsight(
                trackType = track,
                totalRounds = trackRounds.size,
                bestVehicle = bestVehicle,
                bestVehicleWins = bestWins,
                bestVehicleAppearances = bestApps,
                winRatePercent = if (bestApps > 0) bestRate * 100.0 else 0.0,
                priorTopVehicle = priorTopVehicle,
                trackAiAccuracyPercent = trackAcc,
                evaluatedRounds = trackEval.size
            )
        }

        return AiInsightsSummary(
            totalRounds = chronological.size,
            evaluatedRounds = brainState.evaluatedCount,
            aiAccuracyPercent = brainState.accuracyPercent,
            currentWinStreak = currentWinStreak,
            currentLossStreak = currentLossStreak,
            bestWinStreak = bestWinStreak,
            worstLossStreak = worstLossStreak,
            bestPerformingFactor = bestFactor,
            mostImprovedFactor = mostImproved,
            allFactorsSorted = sortedFactors,
            trackInsights = trackInsights
        )
    }

    private data class RawCandidateScore(
        val vehicle: VehicleType,
        val lineupPosition: Int,
        val composite: Double,
        val factors: VehicleFactorScores,
        val exactApps: Int,
        val exactWins: Int,
        val reason: String
    )

    companion object {
        const val DEFAULT_LEARNING_RATE = 1.2
        const val MIN_WEIGHT_FLOOR = 2.0
        const val CONFIDENCE_HIGH = "HIGH"
        const val CONFIDENCE_MEDIUM = "MEDIUM"
        const val CONFIDENCE_LOW_SKIP = "LOW / SKIP"

        private const val EXACT_ALPHA = 2.5
        private const val SLOT_ALPHA = 3.0
        private const val TRACK_ALPHA = 3.0
        private const val MOMENTUM_DECAY = 0.90
        private const val RECENCY_DECAY = 0.965
        private const val RECENCY_MIN_FLOOR = 0.20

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
