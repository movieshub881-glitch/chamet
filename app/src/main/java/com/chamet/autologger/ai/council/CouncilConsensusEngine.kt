package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.CouncilMemberRoundOutcome
import com.chamet.autologger.domain.model.LocalModelAccuracyState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

object CouncilConsensusEngine {

    private const val RECENT_ACCURACY_WINDOW = 30
    private const val ACCURACY_PRIOR_SAMPLES = 3.0
    private const val ACCURACY_PRIOR_MEAN = 0.36
    private const val LOG_POOL_MIN_PROB = 0.03
    private const val LOG_POOL_TEMP = 0.92

    val MODEL_ENGINES: List<LocalRaceAiModel> = listOf(
        PatternBotModel,
        AdaptBotModel,
        EloBotModel,
        TrendBotModel,
        BayesBotModel,
        PhysicsBotModel,
        ForestBotModel,
        BoostBotModel,
        ThompsonBotModel,
        PlackettBotModel,
        MarkovBotModel
    )

    val COUNCIL_MODEL_ORDER: List<LocalAiModelId> = LocalAiModelId.entries

    fun evaluateCouncil(
        trackType: TrackType,
        trackSlot: Int,
        vehicles: List<VehicleType>,
        history: List<RaceRound>,
        brainState: AiBrainState,
        aiScoringEngine: AiScoringEngine = AiScoringEngine(),
        accuracyMap: Map<LocalAiModelId, ModelAccuracyStat>? = null,
        roundSignature: String = buildRoundSignature(trackType, trackSlot, vehicles)
    ): CouncilAnalysisSnapshot {
        val totalStartNs = System.nanoTime()
        val safeSlot = trackSlot.coerceIn(1, 3)
        val candidates = normalizeCandidates(vehicles)

        val descendingHistory = history.sortedWith(
            compareByDescending<RaceRound> { it.timestampMillis }
                .thenByDescending { it.id }
        )
        val chronologicalHistory = descendingHistory.asReversed()

        val adaptBaseline = aiScoringEngine.predict(
            trackType = trackType,
            trackSlot = safeSlot,
            candidates = candidates,
            history = descendingHistory,
            brainState = brainState
        )

        val context = CouncilRaceContext(
            trackType = trackType,
            trackSlot = safeSlot,
            candidates = candidates,
            descendingHistory = descendingHistory,
            chronologicalHistory = chronologicalHistory,
            brainState = brainState,
            adaptBaseline = adaptBaseline,
            aiEngine = aiScoringEngine
        )

        val resolvedAccMap = accuracyMap ?: computePerModelAccuracy(chronologicalHistory, brainState)

        // First pass: run all 11 on-device models
        val basePredictions = MODEL_ENGINES.map { engine ->
            val modelStartNs = System.nanoTime()
            val pred = engine.evaluate(context)
            val elapsedMs = ((System.nanoTime() - modelStartNs) / 1_000_000L).coerceAtLeast(0L)
            val stat = resolvedAccMap[pred.modelId]
            pred.copy(
                computeTimeMs = elapsedMs,
                trustWeightApplied = stat?.metaWeight ?: 1.0,
                historicalAccuracyPercent = if (stat?.hasData == true) stat.accuracyPercent else null,
                recentAccuracyPercent = if (stat?.hasData == true) stat.recentAccuracyPercent else null,
                historicalEvaluated = stat?.evaluatedCount ?: 0,
                historicalCorrect = stat?.correctCount ?: 0,
                recentEvaluated = stat?.recentEvaluatedCount ?: 0,
                currentStreak = stat?.currentStreak ?: 0
            )
        }

        // Compute Stacking Judge context-aware + meta-logistic weights
        val contextWeights = computeStackingJudgeWeights(
            trackType = trackType,
            trackSlot = safeSlot,
            candidates = candidates,
            history = chronologicalHistory,
            predictions = basePredictions,
            accuracyMap = resolvedAccMap
        )

        // Annotate each model prediction with the effective Stacking Judge weight applied
        val finalPredictions = basePredictions.map { pred ->
            pred.copy(trustWeightApplied = contextWeights.effectiveWeights[pred.modelId] ?: pred.trustWeightApplied)
        }

        val consensus = aggregateConsensus(
            trackType = trackType,
            trackSlot = safeSlot,
            candidates = candidates,
            predictions = finalPredictions,
            adaptBaseline = adaptBaseline,
            accuracyMap = resolvedAccMap,
            stackingWeights = contextWeights
        )

        val totalElapsedMs = ((System.nanoTime() - totalStartNs) / 1_000_000L).coerceAtLeast(1L)

        return CouncilAnalysisSnapshot(
            roundSignature = roundSignature,
            trackType = trackType,
            trackSlot = safeSlot,
            lineup = candidates,
            models = finalPredictions,
            consensus = consensus,
            adaptBaseline = adaptBaseline,
            totalElapsedMs = totalElapsedMs,
            updatedAtMillis = System.currentTimeMillis()
        )
    }

    fun computePerModelAccuracy(
        rounds: List<RaceRound>,
        brainState: AiBrainState? = null
    ): Map<LocalAiModelId, ModelAccuracyStat> {
        val chronological = rounds.sortedWith(
            compareBy<RaceRound> { it.timestampMillis }
                .thenBy { it.id }
        )

        data class MutableAcc(
            var totalEval: Int = 0,
            var totalHit: Int = 0,
            var streak: Int = 0,
            var bestStreak: Int = 0,
            val recentHits: ArrayDeque<Boolean> = ArrayDeque()
        )

        val buckets = COUNCIL_MODEL_ORDER.associateWith { MutableAcc() }

        for (round in chronological) {
            if (round.memberOutcomes.isNotEmpty()) {
                for (outcome in round.memberOutcomes) {
                    val modelId = resolveOutcomeModelId(outcome.providerId) ?: continue
                    if (outcome.hitMissStatus != "HIT" && outcome.hitMissStatus != "MISS") continue
                    val isHit = outcome.hitMissStatus == "HIT"
                    val bucket = buckets[modelId] ?: continue
                    bucket.totalEval++
                    if (isHit) {
                        bucket.totalHit++
                        bucket.streak++
                        if (bucket.streak > bucket.bestStreak) {
                            bucket.bestStreak = bucket.streak
                        }
                    } else {
                        bucket.streak = 0
                    }
                    bucket.recentHits.addLast(isHit)
                    if (bucket.recentHits.size > RECENT_ACCURACY_WINDOW) {
                        bucket.recentHits.removeFirst()
                    }
                }
            } else if (round.predictedWinner != null &&
                (round.hitMissStatus == "HIT" || round.hitMissStatus == "MISS")
            ) {
                val isHit = round.hitMissStatus == "HIT"
                val adaptBucket = buckets[LocalAiModelId.ADAPT_BOT]!!
                adaptBucket.totalEval++
                if (isHit) {
                    adaptBucket.totalHit++
                    adaptBucket.streak++
                    if (adaptBucket.streak > adaptBucket.bestStreak) {
                        adaptBucket.bestStreak = adaptBucket.streak
                    }
                } else {
                    adaptBucket.streak = 0
                }
                adaptBucket.recentHits.addLast(isHit)
                if (adaptBucket.recentHits.size > RECENT_ACCURACY_WINDOW) {
                    adaptBucket.recentHits.removeFirst()
                }
            }
        }

        // Seed from persisted brainState.modelStats when round logs do not yet carry per-model outcomes
        if (brainState != null) {
            for (modelId in COUNCIL_MODEL_ORDER) {
                val bucket = buckets[modelId] ?: continue
                if (bucket.totalEval == 0) {
                    val stored = brainState.modelStats[modelId.id]
                    if (stored != null && stored.evaluatedCount > 0) {
                        bucket.totalEval = stored.evaluatedCount
                        bucket.totalHit = stored.correctCount
                        bucket.streak = stored.currentStreak
                        bucket.bestStreak = stored.bestStreak
                    }
                }
            }
            val adaptBucket = buckets[LocalAiModelId.ADAPT_BOT]!!
            if (adaptBucket.totalEval == 0 && brainState.evaluatedCount > 0) {
                adaptBucket.totalEval = brainState.evaluatedCount
                adaptBucket.totalHit = brainState.correctCount
                adaptBucket.streak = brainState.currentStreak
                adaptBucket.bestStreak = brainState.bestStreak
            }
        }

        return buckets.mapValues { (modelId, b) ->
            val recentEval = b.recentHits.size
            val recentHitsCount = b.recentHits.count { it }
            val metaWeight = computeMetaTrustWeight(
                totalEval = b.totalEval,
                totalHit = b.totalHit,
                recentEval = recentEval,
                recentHit = recentHitsCount,
                streak = b.streak
            )
            ModelAccuracyStat(
                modelId = modelId,
                evaluatedCount = b.totalEval,
                correctCount = b.totalHit,
                recentEvaluatedCount = recentEval,
                recentCorrectCount = recentHitsCount,
                currentStreak = b.streak,
                bestStreak = b.bestStreak,
                metaWeight = metaWeight
            )
        }
    }

    fun computeLeaderboard(
        rounds: List<RaceRound>,
        brainState: AiBrainState? = null
    ): List<ModelAccuracyStat> {
        val stats = computePerModelAccuracy(rounds, brainState).values
        return stats.sortedWith(
            compareByDescending<ModelAccuracyStat> { it.hasData }
                .thenByDescending { it.accuracyPercent }
                .thenByDescending { it.recentAccuracyPercent }
                .thenByDescending { it.correctCount }
                .thenBy { it.modelId.ordinal }
        )
    }

    fun updateCouncilAndModelBrain(
        currentBrain: AiBrainState,
        snapshot: CouncilAnalysisSnapshot,
        actualWinner: VehicleType,
        aiScoringEngine: AiScoringEngine = AiScoringEngine()
    ): AiBrainState {
        // Nudge AdaptBot's 6 dynamic weights using online learning
        val adaptUpdated = aiScoringEngine.updateAIBrain(
            currentBrain = currentBrain,
            prediction = snapshot.adaptBaseline,
            actualWinner = actualWinner
        )

        // Track overall Stacking Judge Consensus accuracy alongside AdaptBot weights
        val consensusCorrect = snapshot.consensus.finalPick == actualWinner
        val nextConsensusEvaluated = currentBrain.evaluatedCount + 1
        val nextConsensusCorrect = currentBrain.correctCount + if (consensusCorrect) 1 else 0
        val nextConsensusStreak = if (consensusCorrect) currentBrain.currentStreak + 1 else 0
        val nextConsensusBestStreak = maxOf(currentBrain.bestStreak, nextConsensusStreak)

        // Update all 11 individual model accuracy counters
        val updatedModelStats = currentBrain.modelStats.toMutableMap()
        for (modelPred in snapshot.models) {
            val prev = updatedModelStats[modelPred.modelId.id] ?: LocalModelAccuracyState()
            val hit = modelPred.topPick == actualWinner
            val newEval = prev.evaluatedCount + 1
            val newCorrect = prev.correctCount + if (hit) 1 else 0
            val newStreak = if (hit) prev.currentStreak + 1 else 0
            val newBest = maxOf(prev.bestStreak, newStreak)
            updatedModelStats[modelPred.modelId.id] = LocalModelAccuracyState(
                evaluatedCount = newEval,
                correctCount = newCorrect,
                currentStreak = newStreak,
                bestStreak = newBest
            )
        }

        return adaptUpdated.copy(
            evaluatedCount = nextConsensusEvaluated,
            correctCount = nextConsensusCorrect,
            currentStreak = nextConsensusStreak,
            bestStreak = nextConsensusBestStreak,
            modelStats = updatedModelStats
        )
    }

    fun buildMemberOutcomes(
        snapshot: CouncilAnalysisSnapshot,
        actualWinner: VehicleType
    ): List<CouncilMemberRoundOutcome> {
        return snapshot.models.map { model ->
            val topProb = model.probabilities[model.topPick] ?: 0.0
            val hitMiss = if (model.topPick == actualWinner) "HIT" else "MISS"
            CouncilMemberRoundOutcome(
                providerId = model.modelId.id,
                providerLabel = model.modelId.displayName,
                modelId = model.modelId.shortCode,
                pickedVehicle = model.topPick,
                pickedPercent = topProb,
                statusLabel = "ACTIVE",
                hitMissStatus = hitMiss
            )
        }
    }

    fun buildRoundSignature(
        trackType: TrackType,
        trackSlot: Int,
        vehicles: List<VehicleType>
    ): String {
        val cars = vehicles.joinToString(",") { it.name }
        return "${trackType.name}:${trackSlot.coerceIn(1, 3)}:$cars"
    }

    internal fun computeMetaTrustWeight(
        totalEval: Int,
        totalHit: Int,
        recentEval: Int,
        recentHit: Int,
        streak: Int = 0
    ): Double {
        if (totalEval <= 0) return 1.0
        val overallSmoothed = (totalHit + ACCURACY_PRIOR_SAMPLES * ACCURACY_PRIOR_MEAN) /
            (totalEval + ACCURACY_PRIOR_SAMPLES)
        val effectiveRate = if (recentEval > 0) {
            val recentSmoothed = (recentHit + ACCURACY_PRIOR_SAMPLES * ACCURACY_PRIOR_MEAN) /
                (recentEval + ACCURACY_PRIOR_SAMPLES)
            0.60 * recentSmoothed + 0.40 * overallSmoothed
        } else {
            overallSmoothed
        }
        val streakBonus = (streak.coerceAtMost(5) * 0.025)
        return ((effectiveRate / ACCURACY_PRIOR_MEAN).pow(1.65) + streakBonus)
            .coerceIn(0.35, 2.85)
    }

    private data class StackingWeightResult(
        val effectiveWeights: Map<LocalAiModelId, Double>,
        val contextNote: String
    )

    /**
     * Stacking Judge dynamic weight allocator:
     * Combines each model's live accuracy trust (overall + recent 30 rounds + streak),
     * online logistic skill adjustment from historical memberOutcomes, and context boosts
     * (exact-match recall, sparse-data bandit/Bayes boost, rich-data tree/PL boost).
     */
    private fun computeStackingJudgeWeights(
        trackType: TrackType,
        trackSlot: Int,
        candidates: List<VehicleType>,
        history: List<RaceRound>,
        predictions: List<LocalModelPrediction>,
        accuracyMap: Map<LocalAiModelId, ModelAccuracyStat>
    ): StackingWeightResult {
        val candidateSet = candidates.toSet()
        var exactOrdered = 0
        var exactUnordered = 0
        for (r in history) {
            if (r.trackType == trackType && r.trackSlot == trackSlot) {
                if (r.lineup == candidates) exactOrdered++
                else if (r.lineup.toSet() == candidateSet) exactUnordered++
            }
        }
        val nHist = history.size
        val isSparse = nHist < 12
        val isVerySparse = nHist < 6
        val isRich = nHist >= 20
        val hasExactMatch = exactOrdered >= 1 || exactUnordered >= 2

        val logisticSkill = computeOnlineLogisticSkillBoosts(history)

        val notes = mutableListOf<String>()
        if (hasExactMatch) notes.add("Exact boost: P")
        if (isSparse) notes.add("Sparse boost: Th/B/Ph")
        else if (isRich) notes.add("Rich data: F/Gb/PL")

        val weights = LinkedHashMap<LocalAiModelId, Double>(predictions.size)
        for (pred in predictions) {
            val id = pred.modelId
            val baseTrust = accuracyMap[id]?.metaWeight ?: pred.trustWeightApplied
            val skillMult = logisticSkill[id] ?: 1.0
            val confFactor = when (pred.confidenceTier) {
                "HIGH" -> 1.12
                "MEDIUM" -> 1.00
                else -> 0.88
            }

            var contextMult = 1.0
            if (hasExactMatch && id == LocalAiModelId.PATTERN_BOT) {
                contextMult *= if (exactOrdered >= 3) 1.55 else 1.32
            }
            if (isSparse) {
                when (id) {
                    LocalAiModelId.THOMPSON_BOT, LocalAiModelId.BAYES_BOT -> contextMult *= 1.30
                    LocalAiModelId.PHYSICS_BOT -> contextMult *= 1.25
                    LocalAiModelId.FOREST_BOT, LocalAiModelId.BOOST_BOT, LocalAiModelId.MARKOV_BOT -> {
                        if (isVerySparse) contextMult *= 0.72
                    }
                    else -> {}
                }
            } else if (isRich) {
                when (id) {
                    LocalAiModelId.FOREST_BOT, LocalAiModelId.BOOST_BOT, LocalAiModelId.PLACKETT_BOT ->
                        contextMult *= 1.12
                    else -> {}
                }
            }
            if (id == LocalAiModelId.MARKOV_BOT && pred.confidenceTier == "HIGH") {
                contextMult *= 1.15
            }

            weights[id] = (baseTrust * skillMult * confFactor * contextMult).coerceIn(0.25, 3.80)
        }

        val note = if (notes.isEmpty()) "Balanced meta-logistic stack" else notes.joinToString(" • ")
        return StackingWeightResult(effectiveWeights = weights, contextNote = note)
    }

    /**
     * Gentle online logistic skill weight from rounds carrying per-model outcomes:
     * rewards models whose high-confidence picks actually matched the winner (Brier/log-loss aligned).
     */
    private fun computeOnlineLogisticSkillBoosts(history: List<RaceRound>): Map<LocalAiModelId, Double> {
        val recent = history.takeLast(60)
        val sumScore = LinkedHashMap<LocalAiModelId, Double>()
        val count = LinkedHashMap<LocalAiModelId, Int>()

        for (r in recent) {
            if (r.memberOutcomes.isEmpty()) continue
            for (o in r.memberOutcomes) {
                val id = resolveOutcomeModelId(o.providerId) ?: continue
                if (o.hitMissStatus != "HIT" && o.hitMissStatus != "MISS") continue
                val p = (o.pickedPercent / 100.0).coerceIn(0.15, 0.95)
                val reward = if (o.hitMissStatus == "HIT") p - 0.35 else -(p * 0.55)
                sumScore[id] = (sumScore[id] ?: 0.0) + reward
                count[id] = (count[id] ?: 0) + 1
            }
        }

        return COUNCIL_MODEL_ORDER.associateWith { id ->
            val n = count[id] ?: 0
            if (n < 3) {
                1.0
            } else {
                val avgReward = (sumScore[id] ?: 0.0) / (n + 2.0)
                exp(avgReward * 0.85).coerceIn(0.75, 1.38)
            }
        }
    }

    private fun aggregateConsensus(
        trackType: TrackType,
        trackSlot: Int,
        candidates: List<VehicleType>,
        predictions: List<LocalModelPrediction>,
        adaptBaseline: AiPredictionResult,
        accuracyMap: Map<LocalAiModelId, ModelAccuracyStat>,
        stackingWeights: StackingWeightResult
    ): CouncilConsensusResult {
        // Meta-Logistic Combiner: weighted log-odds pooling + softmax normalization
        val logSumByCar = candidates.associateWithTo(LinkedHashMap()) { 0.0 }
        var totalWeight = 0.0

        for (modelPred in predictions) {
            val w = (stackingWeights.effectiveWeights[modelPred.modelId] ?: 1.0).coerceAtLeast(0.1)
            totalWeight += w
            for (car in candidates) {
                val p = ((modelPred.probabilities[car] ?: (100.0 / candidates.size)) / 100.0)
                    .coerceIn(LOG_POOL_MIN_PROB, 0.97)
                logSumByCar[car] = (logSumByCar[car] ?: 0.0) + w * ln(p)
            }
        }

        val invW = if (totalWeight > 1e-9) 1.0 / totalWeight else 1.0
        val avgLogByCar = candidates.associateWith { (logSumByCar[it] ?: 0.0) * invW }
        val maxLog = avgLogByCar.values.maxOrNull() ?: 0.0
        val pooledRaw = candidates.map { car ->
            exp(((avgLogByCar[car] ?: maxLog) - maxLog) / LOG_POOL_TEMP)
        }

        val blendedProbabilities = CouncilProbabilityUtil.normalizeTo100(
            cars = candidates,
            rawValues = pooledRaw
        )

        val candidateOrder = candidates.withIndex().associate { it.value to it.index }
        val orderedVehicles = candidates.sortedWith(
            compareByDescending<VehicleType> { blendedProbabilities[it] ?: 0.0 }
                .thenBy { candidateOrder[it] ?: 0 }
        )
        val finalPick = orderedVehicles.first()
        val finalPct = blendedProbabilities[finalPick] ?: 33.3
        val secondPct = orderedVehicles.getOrNull(1)?.let { blendedProbabilities[it] } ?: 33.3
        val probMargin = finalPct - secondPct

        val agreeMembers = predictions.filter { it.topPick == finalPick }
        val agreeCount = agreeMembers.size
        val totalModels = predictions.size
        val majorityThreshold = (totalModels / 2) + 1 // 6 for 11 models

        val agreementShortLabel = "$agreeCount/$totalModels"
        val agreementRatioLabel = if (agreeCount >= majorityThreshold) {
            "$agreeCount/$totalModels Agree"
        } else {
            "$agreeCount/$totalModels Split"
        }

        val confidenceTier = when {
            agreeCount >= 8 -> "HIGH"
            agreeCount >= 7 && probMargin >= 14.0 -> "HIGH"
            agreeCount >= majorityThreshold -> "MEDIUM"
            probMargin >= 16.0 && adaptBaseline.confidenceLabel == "HIGH" -> "MEDIUM"
            else -> "LOW"
        }

        val consensusBadge = when {
            agreeCount == totalModels -> "$totalModels/$totalModels Agree • HIGH"
            agreeCount >= 8 -> "$agreeCount/$totalModels Agree • HIGH"
            agreeCount >= 7 && confidenceTier == "HIGH" -> "$agreeCount/$totalModels Agree • HIGH"
            agreeCount >= majorityThreshold -> "$agreeCount/$totalModels Agree • MEDIUM"
            confidenceTier == "MEDIUM" -> "$agreeCount/$totalModels Split • MEDIUM"
            else -> "$agreeCount/$totalModels Split • LOW"
        }

        val summaryLine = buildSummaryLine(
            finalPick = finalPick,
            finalPct = finalPct,
            agreeMembers = agreeMembers,
            totalModels = totalModels,
            trackType = trackType,
            trackSlot = trackSlot,
            adaptBaseline = adaptBaseline,
            accuracyMap = accuracyMap,
            stackingWeights = stackingWeights
        )

        return CouncilConsensusResult(
            trackType = trackType,
            trackSlot = trackSlot,
            lineup = candidates,
            finalPick = finalPick,
            blendedProbabilities = blendedProbabilities,
            orderedVehicles = orderedVehicles,
            agreeCount = agreeCount,
            totalModels = totalModels,
            agreementRatioLabel = agreementRatioLabel,
            agreementShortLabel = agreementShortLabel,
            confidenceTier = confidenceTier,
            consensusBadge = consensusBadge,
            summaryLine = summaryLine,
            stackingJudgeNote = stackingWeights.contextNote,
            modelWeightsUsed = stackingWeights.effectiveWeights
        )
    }

    private fun buildSummaryLine(
        finalPick: VehicleType,
        finalPct: Double,
        agreeMembers: List<LocalModelPrediction>,
        totalModels: Int,
        trackType: TrackType,
        trackSlot: Int,
        adaptBaseline: AiPredictionResult,
        accuracyMap: Map<LocalAiModelId, ModelAccuracyStat>,
        stackingWeights: StackingWeightResult
    ): String {
        val topCodes = agreeMembers
            .sortedByDescending { stackingWeights.effectiveWeights[it.modelId] ?: 1.0 }
            .take(5)
            .map { it.modelId.shortCode }
        val extra = (agreeMembers.size - topCodes.size).coerceAtLeast(0)
        val codesText = if (extra > 0) "${topCodes.joinToString(",")}+$extra" else topCodes.joinToString(",")

        val agreementClause = when {
            agreeMembers.size == totalModels -> "Unanimous $totalModels/$totalModels ($codesText)"
            agreeMembers.size >= (totalModels / 2) + 1 -> "${agreeMembers.size}/$totalModels agree ($codesText)"
            agreeMembers.isNotEmpty() -> "Split ${agreeMembers.size}/$totalModels ($codesText)"
            else -> "Stacking log-odds edge"
        }

        val bestSupportingReason = agreeMembers
            .maxByOrNull { stackingWeights.effectiveWeights[it.modelId] ?: accuracyMap[it.modelId]?.metaWeight ?: 1.0 }
            ?.reason
            ?.takeIf { it.isNotBlank() }

        val adaptFallback = adaptBaseline.predictions
            .firstOrNull { it.vehicle == finalPick }
            ?.reasonTag
            ?.takeIf { it.isNotBlank() }
            ?.let { "${trackType.name} S$trackSlot ($it)" }
            ?: "${trackType.name} S$trackSlot offline consensus"

        val whyClause = (bestSupportingReason ?: adaptFallback)
            .replace("\n", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(78)

        return String.format(
            Locale.US,
            "Judge: %s (%.0f%%) — %s; %s",
            finalPick.name,
            finalPct,
            agreementClause,
            whyClause
        )
    }

    private fun normalizeCandidates(vehicles: List<VehicleType>): List<VehicleType> {
        val distinct = vehicles.distinct()
        if (distinct.size >= 3) return distinct.take(3)
        val merged = distinct.toMutableList()
        for (fallback in VehicleType.entries) {
            if (merged.size >= 3) break
            if (fallback !in merged) merged.add(fallback)
        }
        return merged
    }

    private fun resolveOutcomeModelId(rawId: String): LocalAiModelId? {
        LocalAiModelId.fromId(rawId)?.let { return it }
        if (rawId.equals("LOCAL_AI", ignoreCase = true)) {
            return LocalAiModelId.ADAPT_BOT
        }
        return null
    }
}
