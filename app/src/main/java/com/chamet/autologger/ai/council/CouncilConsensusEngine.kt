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
import kotlin.math.pow

object CouncilConsensusEngine {

    private const val RECENT_ACCURACY_WINDOW = 30
    private const val ACCURACY_PRIOR_SAMPLES = 3.0
    private const val ACCURACY_PRIOR_MEAN = 0.36

    val MODEL_ENGINES: List<LocalRaceAiModel> = listOf(
        PatternBotModel,
        AdaptBotModel,
        EloBotModel,
        TrendBotModel,
        BayesBotModel,
        PhysicsBotModel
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

        val rawPredictions = MODEL_ENGINES.map { engine ->
            val modelStartNs = System.nanoTime()
            val pred = engine.evaluate(context)
            val elapsedMs = ((System.nanoTime() - modelStartNs) / 1_000_000L).coerceAtLeast(0L)
            val stat = resolvedAccMap[pred.modelId]
            pred.copy(
                computeTimeMs = elapsedMs,
                trustWeightApplied = stat?.metaWeight ?: 1.0,
                historicalAccuracyPercent = if (stat?.hasData == true) stat.accuracyPercent else null,
                historicalEvaluated = stat?.evaluatedCount ?: 0,
                historicalCorrect = stat?.correctCount ?: 0,
                currentStreak = stat?.currentStreak ?: 0
            )
        }

        val consensus = aggregateConsensus(
            trackType = trackType,
            trackSlot = safeSlot,
            candidates = candidates,
            predictions = rawPredictions,
            adaptBaseline = adaptBaseline,
            accuracyMap = resolvedAccMap
        )

        val totalElapsedMs = ((System.nanoTime() - totalStartNs) / 1_000_000L).coerceAtLeast(1L)

        return CouncilAnalysisSnapshot(
            roundSignature = roundSignature,
            trackType = trackType,
            trackSlot = safeSlot,
            lineup = candidates,
            models = rawPredictions,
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
                recentHit = recentHitsCount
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

        // Track overall Council Consensus accuracy cleanly alongside AdaptBot weights
        val consensusCorrect = snapshot.consensus.finalPick == actualWinner
        val nextConsensusEvaluated = currentBrain.evaluatedCount + 1
        val nextConsensusCorrect = currentBrain.correctCount + if (consensusCorrect) 1 else 0
        val nextConsensusStreak = if (consensusCorrect) currentBrain.currentStreak + 1 else 0
        val nextConsensusBestStreak = maxOf(currentBrain.bestStreak, nextConsensusStreak)

        // Update all 6 individual model accuracy counters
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
        recentHit: Int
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
        return (effectiveRate / ACCURACY_PRIOR_MEAN)
            .pow(1.65)
            .coerceIn(0.40, 2.75)
    }

    private fun aggregateConsensus(
        trackType: TrackType,
        trackSlot: Int,
        candidates: List<VehicleType>,
        predictions: List<LocalModelPrediction>,
        adaptBaseline: AiPredictionResult,
        accuracyMap: Map<LocalAiModelId, ModelAccuracyStat>
    ): CouncilConsensusResult {
        val weightedSumByCar = candidates.associateWithTo(LinkedHashMap()) { 0.0 }

        for (modelPred in predictions) {
            val baseTrust = accuracyMap[modelPred.modelId]?.metaWeight ?: modelPred.trustWeightApplied
            val confFactor = when (modelPred.confidenceTier) {
                "HIGH" -> 1.12
                "MEDIUM" -> 1.00
                else -> 0.88
            }
            val weight = (baseTrust * confFactor).coerceAtLeast(0.1)
            for (car in candidates) {
                val p = (modelPred.probabilities[car] ?: (100.0 / candidates.size)).coerceAtLeast(0.0)
                weightedSumByCar[car] = (weightedSumByCar[car] ?: 0.0) + weight * p
            }
        }

        val blendedProbabilities = CouncilProbabilityUtil.normalizeTo100(
            cars = candidates,
            rawValues = candidates.map { weightedSumByCar[it] ?: 0.0 }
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

        val agreementShortLabel = "$agreeCount/$totalModels"
        val agreementRatioLabel = if (agreeCount >= 4) {
            "$agreeCount/$totalModels Agree"
        } else {
            "$agreeCount/$totalModels Split"
        }

        val confidenceTier = when {
            agreeCount >= 5 -> "HIGH"
            agreeCount == 4 -> "MEDIUM"
            probMargin >= 15.0 && adaptBaseline.confidenceLabel == "HIGH" -> "MEDIUM"
            else -> "LOW"
        }

        val consensusBadge = when {
            agreeCount == totalModels -> "$totalModels/$totalModels Agree • HIGH"
            agreeCount >= 5 -> "$agreeCount/$totalModels Agree • HIGH"
            agreeCount == 4 -> "$agreeCount/$totalModels Agree • MEDIUM"
            confidenceTier == "MEDIUM" -> "$agreeCount/$totalModels Split • MEDIUM"
            else -> "Split Vote • LOW"
        }

        val summaryLine = buildSummaryLine(
            finalPick = finalPick,
            finalPct = finalPct,
            agreeMembers = agreeMembers,
            totalModels = totalModels,
            trackType = trackType,
            trackSlot = trackSlot,
            adaptBaseline = adaptBaseline,
            accuracyMap = accuracyMap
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
            summaryLine = summaryLine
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
        accuracyMap: Map<LocalAiModelId, ModelAccuracyStat>
    ): String {
        val agreeCodes = agreeMembers.map { it.modelId.shortCode }
        val agreementClause = when {
            agreeMembers.size == totalModels -> "All 6 agree (${agreeCodes.joinToString(",")})"
            agreeMembers.size >= 4 -> "Agreed by ${agreeMembers.size}/$totalModels (${agreeCodes.joinToString(",")})"
            agreeMembers.isNotEmpty() -> "Split vote ${agreeMembers.size}/$totalModels (${agreeCodes.joinToString(",")})"
            else -> "Weighted 6-model probability edge"
        }

        val bestSupportingReason = agreeMembers
            .maxByOrNull { accuracyMap[it.modelId]?.metaWeight ?: 1.0 }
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
            .take(86)

        return String.format(
            Locale.US,
            "Final: %s (%.0f%%) — %s; %s",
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
