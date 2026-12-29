package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object CouncilConsensusEngine {

    private const val RECENT_ACCURACY_WINDOW = 30
    private const val ACCURACY_PRIOR_SAMPLES = 5.0
    private const val ACCURACY_PRIOR_MEAN = 0.42

    val COUNCIL_MEMBER_ORDER = listOf(
        AiProvider.LOCAL_AI,
        AiProvider.GEMINI,
        AiProvider.OPENROUTER,
        AiProvider.GROQ
    )

    fun computePerAiAccuracy(
        rounds: List<RaceRound>,
        brainState: AiBrainState? = null
    ): Map<AiProvider, ProviderAccuracyStat> {
        val chronological = rounds.sortedWith(
            compareBy<RaceRound> { it.timestampMillis }
                .thenBy { it.id }
        )

        data class MutableAcc(
            var totalEval: Int = 0,
            var totalHit: Int = 0,
            var streak: Int = 0,
            val recentHits: ArrayDeque<Boolean> = ArrayDeque(),
            var lastModel: String = ""
        )

        val buckets = COUNCIL_MEMBER_ORDER.associateWith { MutableAcc() }

        for (round in chronological) {
            if (round.memberOutcomes.isNotEmpty()) {
                for (outcome in round.memberOutcomes) {
                    val provider = AiProvider.entries.firstOrNull {
                        it.id.equals(outcome.providerId, ignoreCase = true)
                    } ?: continue
                    if (outcome.hitMissStatus != "HIT" && outcome.hitMissStatus != "MISS") continue
                    val isHit = outcome.hitMissStatus == "HIT"
                    val bucket = buckets[provider] ?: continue
                    bucket.totalEval++
                    if (isHit) {
                        bucket.totalHit++
                        bucket.streak++
                    } else {
                        bucket.streak = 0
                    }
                    bucket.recentHits.addLast(isHit)
                    if (bucket.recentHits.size > RECENT_ACCURACY_WINDOW) {
                        bucket.recentHits.removeFirst()
                    }
                    if (outcome.modelId.isNotBlank()) {
                        bucket.lastModel = outcome.modelId
                    }
                }
            } else if (round.predictedWinner != null &&
                (round.hitMissStatus == "HIT" || round.hitMissStatus == "MISS")
            ) {
                // Backward compatibility: pre-Council rounds count toward Local Adaptive AI
                val isHit = round.hitMissStatus == "HIT"
                val localBucket = buckets[AiProvider.LOCAL_AI]!!
                localBucket.totalEval++
                if (isHit) {
                    localBucket.totalHit++
                    localBucket.streak++
                } else {
                    localBucket.streak = 0
                }
                localBucket.recentHits.addLast(isHit)
                if (localBucket.recentHits.size > RECENT_ACCURACY_WINDOW) {
                    localBucket.recentHits.removeFirst()
                }
            }
        }

        // If DB has only brainState accuracy without per-round outcome flags, keep fallback count for Local AI
        val localBucket = buckets[AiProvider.LOCAL_AI]!!
        if (localBucket.totalEval == 0 && brainState != null && brainState.evaluatedCount > 0) {
            localBucket.totalEval = brainState.evaluatedCount
            localBucket.totalHit = brainState.correctCount
            localBucket.streak = brainState.currentStreak
        }

        return buckets.mapValues { (provider, b) ->
            ProviderAccuracyStat(
                provider = provider,
                evaluatedCount = b.totalEval,
                correctCount = b.totalHit,
                recentEvaluatedCount = b.recentHits.size,
                recentCorrectCount = b.recentHits.count { it },
                currentStreak = b.streak,
                lastModelUsed = b.lastModel
            )
        }
    }

    fun computeTrustWeight(
        provider: AiProvider,
        accuracyStat: ProviderAccuracyStat?,
        memberConfidence: String,
        localBaseline: AiPredictionResult,
        brainState: AiBrainState
    ): Double {
        val baseTrust = when (provider) {
            AiProvider.GEMINI -> 1.12
            AiProvider.GROQ -> 1.02
            AiProvider.OPENROUTER -> 1.00
            AiProvider.LOCAL_AI -> {
                val historyMaturityBoost = (localBaseline.totalHistoryCount.coerceAtMost(40) / 40.0) * 0.25
                val weightConcentrationBoost = ((brainState.exactWeight / 100.0) * 0.10).coerceIn(0.0, 0.10)
                0.95 + historyMaturityBoost + weightConcentrationBoost
            }
        }

        val recentEval = accuracyStat?.recentEvaluatedCount ?: 0
        val recentHit = accuracyStat?.recentCorrectCount ?: 0
        val smoothedRecentAcc = (recentHit + ACCURACY_PRIOR_SAMPLES * ACCURACY_PRIOR_MEAN) /
            (recentEval + ACCURACY_PRIOR_SAMPLES)
        val accuracyMultiplier = (0.70 + 0.72 * smoothedRecentAcc).coerceIn(0.65, 1.45)

        val confMultiplier = when {
            memberConfidence.contains("HIGH", ignoreCase = true) -> 1.08
            memberConfidence.contains("LOW", ignoreCase = true) -> 0.90
            else -> 1.00
        }

        return (baseTrust * accuracyMultiplier * confMultiplier).coerceIn(0.45, 2.0)
    }

    fun aggregateConsensus(
        trackType: TrackType,
        trackSlot: Int,
        lineup: List<VehicleType>,
        members: List<CouncilMemberResult>,
        accuracyStats: Map<AiProvider, ProviderAccuracyStat>,
        localBaseline: AiPredictionResult,
        brainState: AiBrainState
    ): Pair<CouncilConsensusResult, List<CouncilMemberResult>> {
        val activeMembers = members.filter {
            it.status == CouncilMemberStatus.ACTIVE &&
                it.topPick != null &&
                it.probabilities.isNotEmpty()
        }

        if (activeMembers.isEmpty()) {
            val fallbackProbs = localBaseline.predictions.associate { it.vehicle to it.winProbabilityPercent }
            val ordered = lineup.sortedByDescending { fallbackProbs[it] ?: 0.0 }
            val pick = ordered.firstOrNull() ?: lineup.first()
            val pickPct = fallbackProbs[pick] ?: 33.4
            val fallbackTier = normalizeTierLabel(localBaseline.confidenceLabel)
            val fallbackReason = localBaseline.topPick?.reasonTag.orEmpty().ifBlank {
                "${trackType.name} Slot $trackSlot history baseline"
            }
            val consensus = CouncilConsensusResult(
                trackType = trackType,
                trackSlot = trackSlot,
                lineup = lineup,
                finalPick = pick,
                blendedProbabilities = fallbackProbs,
                orderedVehicles = ordered,
                agreeCount = 1,
                activeResponderCount = 1,
                agreementShortLabel = "1/1 Local",
                confidenceTier = fallbackTier,
                consensusBadge = "1/1 Local • $fallbackTier",
                summaryLine = String.format(
                    Locale.US,
                    "Final: %s (%.0f%%) — Local AI baseline; %s",
                    pick.name,
                    pickPct,
                    fallbackReason
                )
            )
            return consensus to members
        }

        val memberTrustWeights = mutableMapOf<AiProvider, Double>()
        val rawScores = LinkedHashMap<VehicleType, Double>().apply {
            lineup.forEach { put(it, 0.0) }
        }
        var totalWeightSum = 0.0

        for (member in activeMembers) {
            val stat = accuracyStats[member.provider]
            val weight = computeTrustWeight(
                provider = member.provider,
                accuracyStat = stat,
                memberConfidence = member.confidence,
                localBaseline = localBaseline,
                brainState = brainState
            )
            memberTrustWeights[member.provider] = weight
            totalWeightSum += weight

            for (car in lineup) {
                val carProb = member.probabilities[car] ?: (100.0 / lineup.size)
                rawScores[car] = (rawScores[car] ?: 0.0) + (carProb * weight)
            }
        }

        val averagedRaw = lineup.map { car ->
            if (totalWeightSum > 1e-6) (rawScores[car] ?: 0.0) / totalWeightSum else (100.0 / lineup.size)
        }
        val blendedProbs = normalizeProbabilityMap(lineup, averagedRaw)

        // Vote tally by each AI's individual topPick
        val voteCountsByCar = lineup.associateWith { car ->
            activeMembers.count { it.topPick == car }
        }
        val weightedVoteScoreByCar = lineup.associateWith { car ->
            activeMembers.filter { it.topPick == car }
                .sumOf { memberTrustWeights[it.provider] ?: 1.0 }
        }

        val orderedVehicles = lineup.sortedWith(
            compareByDescending<VehicleType> { blendedProbs[it] ?: 0.0 }
                .thenByDescending { voteCountsByCar[it] ?: 0 }
                .thenByDescending { weightedVoteScoreByCar[it] ?: 0.0 }
        )

        val finalPick = orderedVehicles.first()
        val finalPct = blendedProbs[finalPick] ?: 0.0
        val secondPct = orderedVehicles.getOrNull(1)?.let { blendedProbs[it] } ?: 0.0
        val margin = finalPct - secondPct

        val agreeMembers = activeMembers.filter { it.topPick == finalPick }
        val agreeCount = agreeMembers.size
        val responderCount = activeMembers.size

        val (agreementShortLabel, confidenceTier) = when {
            responderCount == 1 -> {
                val soloName = activeMembers.first().provider.shortLabel
                val tier = if (activeMembers.first().provider == AiProvider.LOCAL_AI) {
                    normalizeTierLabel(localBaseline.confidenceLabel)
                } else {
                    normalizeTierLabel(activeMembers.first().confidence)
                }
                "1/1 $soloName" to tier
            }
            agreeCount == responderCount -> {
                val tier = if (margin >= 4.0) "HIGH" else "MEDIUM"
                "$agreeCount/$responderCount Agree" to tier
            }
            agreeCount * 2 > responderCount -> {
                val tier = if (agreeCount >= 3 && margin >= 14.0) "HIGH" else "MEDIUM"
                "$agreeCount/$responderCount Agree" to tier
            }
            else -> {
                val tier = "LOW"
                "Split Vote" to tier
            }
        }

        val consensusBadge = "$agreementShortLabel • $confidenceTier"

        val updatedMembers = members.map { member ->
            val stat = accuracyStats[member.provider]
            member.copy(
                trustWeightApplied = memberTrustWeights[member.provider] ?: 0.0,
                historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                historicalEvaluated = stat?.evaluatedCount ?: 0,
                historicalCorrect = stat?.correctCount ?: 0
            )
        }

        val summaryLine = buildBriefVerdict(
            finalPick = finalPick,
            finalPct = finalPct,
            agreeMembers = agreeMembers,
            responderCount = responderCount,
            trackType = trackType,
            trackSlot = trackSlot,
            localBaseline = localBaseline,
            trustWeights = memberTrustWeights
        )

        val consensus = CouncilConsensusResult(
            trackType = trackType,
            trackSlot = trackSlot,
            lineup = lineup,
            finalPick = finalPick,
            blendedProbabilities = blendedProbs,
            orderedVehicles = orderedVehicles,
            agreeCount = agreeCount,
            activeResponderCount = responderCount,
            agreementShortLabel = agreementShortLabel,
            confidenceTier = confidenceTier,
            consensusBadge = consensusBadge,
            summaryLine = summaryLine
        )
        return consensus to updatedMembers
    }

    private fun normalizeTierLabel(rawConfidence: String): String {
        val upper = rawConfidence.trim().uppercase(Locale.US)
        return when {
            upper.contains("HIGH") -> "HIGH"
            upper.contains("MED") -> "MEDIUM"
            else -> "LOW"
        }
    }

    private fun buildBriefVerdict(
        finalPick: VehicleType,
        finalPct: Double,
        agreeMembers: List<CouncilMemberResult>,
        responderCount: Int,
        trackType: TrackType,
        trackSlot: Int,
        localBaseline: AiPredictionResult,
        trustWeights: Map<AiProvider, Double>
    ): String {
        val agreeNames = agreeMembers.map { it.provider.shortLabel }
        val agreementPhrase = when {
            responderCount == 1 -> "Solo ${agreeNames.firstOrNull() ?: "Local"} prediction"
            agreeMembers.isEmpty() -> "Weighted probability blend"
            agreeMembers.size == 1 -> "Weighted edge to ${agreeNames.first()} in split vote"
            agreeMembers.size == responderCount && responderCount >= 3 ->
                "Agreed by all $responderCount (${formatJoinNames(agreeNames)})"
            else -> "Agreed by ${formatJoinNames(agreeNames)}"
        }

        val bestCloudReason = agreeMembers
            .filter { it.provider != AiProvider.LOCAL_AI && it.reason.isNotBlank() }
            .maxByOrNull { trustWeights[it.provider] ?: 1.0 }
            ?.reason
            ?.trim()

        val localCarPred = localBaseline.predictions.firstOrNull { it.vehicle == finalPick }
        val fallbackClause = localCarPred?.reasonTag?.takeIf { it.isNotBlank() }
            ?.let { "${trackType.name} S$trackSlot ($it)" }
            ?: trackType.description.substringAfter("— ").trim()

        val whyClause = (bestCloudReason ?: fallbackClause)
            .replace("\n", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(88)

        return String.format(
            Locale.US,
            "Final: %s (%.0f%%) — %s; %s",
            finalPick.name,
            finalPct,
            agreementPhrase,
            whyClause
        )
    }

    private fun formatJoinNames(names: List<String>): String = when (names.size) {
        0 -> ""
        1 -> names[0]
        2 -> "${names[0]} & ${names[1]}"
        else -> names.dropLast(1).joinToString(", ") + " & " + names.last()
    }

    internal fun normalizeProbabilityMap(
        cars: List<VehicleType>,
        rawScaledInput: List<Double>
    ): Map<VehicleType, Double> {
        if (cars.isEmpty()) return emptyMap()
        val sum = rawScaledInput.sum()
        val scaled = if (sum > 1e-6) {
            rawScaledInput.map { (it / sum) * 100.0 }
        } else {
            List(cars.size) { 100.0 / cars.size }
        }

        val tenths = scaled.map { (it * 10.0).roundToInt() }.toMutableList()
        val diff = 1000 - tenths.sum()
        if (diff != 0) {
            val adjustIdx = if (diff > 0) {
                scaled.indices.maxByOrNull { scaled[it] } ?: 0
            } else {
                scaled.indices.filter { tenths[it] > 0 }.maxByOrNull { abs(tenths[it]) } ?: 0
            }
            tenths[adjustIdx] = (tenths[adjustIdx] + diff).coerceAtLeast(0)
        }

        return cars.indices.associate { idx ->
            cars[idx] to (tenths[idx] / 10.0)
        }
    }
}
