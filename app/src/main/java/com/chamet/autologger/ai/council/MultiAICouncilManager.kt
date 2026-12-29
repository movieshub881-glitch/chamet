package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.cloud.CloudProviderConfig
import com.chamet.autologger.ai.cloud.HybridVisionPromptPayload
import com.chamet.autologger.ai.cloud.MultiProviderAiManager
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

class MultiAICouncilManager(
    private val multiProviderAiManager: MultiProviderAiManager,
    private val nowMillisProvider: () -> Long = { System.currentTimeMillis() }
) {

    suspend fun runCouncilParallel(
        roundSignature: String,
        prompts: HybridVisionPromptPayload,
        imageBase64Jpeg: String?,
        configs: List<CloudProviderConfig>,
        cloudEnabled: Boolean,
        primaryMode: AiProvider,
        fallbackTrack: TrackType?,
        fallbackSlot: Int?,
        fallbackLineup: List<VehicleType>,
        history: List<RaceRound>,
        brainState: AiBrainState,
        localPrediction: AiPredictionResult?,
        aiEngine: AiScoringEngine = AiScoringEngine(),
        perProviderTimeoutMs: Long = DEFAULT_PROVIDER_TIMEOUT_MS,
        onSnapshotUpdate: (suspend (CouncilAnalysisSnapshot) -> Unit)? = null,
        onModelAutoHealed: (suspend (AiProvider, String) -> Unit)? = null
    ): CouncilAnalysisSnapshot? {
        val accuracyStats = CouncilConsensusEngine.computePerAiAccuracy(history, brainState)
        val cloudAllowed = cloudEnabled && primaryMode != AiProvider.LOCAL_AI

        val memberMap = LinkedHashMap<AiProvider, CouncilMemberResult>()
        val runnableConfigs = mutableListOf<CloudProviderConfig>()

        var effectiveBaseline: AiPredictionResult? = localPrediction

        // Seat 1: Always evaluate Local Adaptive AI synchronously
        if (effectiveBaseline != null) {
            memberMap[AiProvider.LOCAL_AI] = buildLocalMember(
                baseline = effectiveBaseline,
                stat = accuracyStats[AiProvider.LOCAL_AI]
            )
        } else {
            val localStat = accuracyStats[AiProvider.LOCAL_AI]
            memberMap[AiProvider.LOCAL_AI] = CouncilMemberResult(
                provider = AiProvider.LOCAL_AI,
                modelId = AiProvider.LOCAL_AI.defaultModel,
                status = if (cloudAllowed) CouncilMemberStatus.THINKING else CouncilMemberStatus.UNCONFIGURED,
                statusDetail = if (cloudAllowed) "Waiting for 3-car lineup..." else "Need Track & 3 Cars",
                historicalAccuracyPercent = localStat?.takeIf { it.hasData }?.accuracyPercent,
                historicalEvaluated = localStat?.evaluatedCount ?: 0,
                historicalCorrect = localStat?.correctCount ?: 0
            )
        }

        // Cloud Seats: GEMINI, OPENROUTER, GROQ
        val configByProvider = configs.associateBy { it.provider }
        val cloudProviders = listOf(AiProvider.GEMINI, AiProvider.OPENROUTER, AiProvider.GROQ)

        for (provider in cloudProviders) {
            val cfg = configByProvider[provider] ?: CloudProviderConfig(
                provider = provider,
                enabled = false,
                apiKey = "",
                model = provider.defaultModel
            )
            val stat = accuracyStats[provider]
            val modelId = cfg.model.trim().ifBlank { provider.defaultModel }

            if (!cloudAllowed || !cfg.enabled) {
                memberMap[provider] = CouncilMemberResult(
                    provider = provider,
                    modelId = modelId,
                    status = CouncilMemberStatus.DISABLED,
                    statusDetail = if (!cloudAllowed) "Local-Only Mode" else "Disabled in AI API",
                    historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                    historicalEvaluated = stat?.evaluatedCount ?: 0,
                    historicalCorrect = stat?.correctCount ?: 0
                )
            } else if (cfg.apiKey.isBlank()) {
                memberMap[provider] = CouncilMemberResult(
                    provider = provider,
                    modelId = modelId,
                    status = CouncilMemberStatus.UNCONFIGURED,
                    statusDetail = "No API Key — add in AI API",
                    historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                    historicalEvaluated = stat?.evaluatedCount ?: 0,
                    historicalCorrect = stat?.correctCount ?: 0
                )
            } else if (multiProviderAiManager.isProviderInCooldown(provider, nowMillisProvider())) {
                memberMap[provider] = CouncilMemberResult(
                    provider = provider,
                    modelId = modelId,
                    status = CouncilMemberStatus.RATE_LIMITED,
                    statusDetail = "Offline / Limit (429 Cooldown)",
                    historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                    historicalEvaluated = stat?.evaluatedCount ?: 0,
                    historicalCorrect = stat?.correctCount ?: 0
                )
            } else {
                memberMap[provider] = CouncilMemberResult(
                    provider = provider,
                    modelId = modelId,
                    status = CouncilMemberStatus.THINKING,
                    statusDetail = "Thinking...",
                    historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                    historicalEvaluated = stat?.evaluatedCount ?: 0,
                    historicalCorrect = stat?.correctCount ?: 0
                )
                runnableConfigs.add(cfg.copy(model = modelId))
            }
        }

        fun buildSnapshotLocked(settled: Boolean): CouncilAnalysisSnapshot? {
            val base = effectiveBaseline ?: return null
            val lineup = base.predictions.map { it.vehicle }.takeIf { it.size == 3 }
                ?: fallbackLineup.takeIf { it.size == 3 }
                ?: return null
            val orderedMembers = CouncilConsensusEngine.COUNCIL_MEMBER_ORDER.mapNotNull { memberMap[it] }
            val (consensus, enrichedMembers) = CouncilConsensusEngine.aggregateConsensus(
                trackType = base.trackType,
                trackSlot = base.trackSlot,
                lineup = lineup,
                members = orderedMembers,
                accuracyStats = accuracyStats,
                localBaseline = base,
                brainState = brainState
            )
            return CouncilAnalysisSnapshot(
                roundSignature = roundSignature,
                trackType = base.trackType,
                trackSlot = base.trackSlot,
                lineup = lineup,
                members = enrichedMembers,
                consensus = consensus,
                isSettled = settled,
                localBaseline = base,
                updatedAtMillis = nowMillisProvider()
            )
        }

        if (runnableConfigs.isEmpty()) {
            val soloSnapshot = buildSnapshotLocked(settled = true)
            if (soloSnapshot != null) {
                onSnapshotUpdate?.invoke(soloSnapshot)
            }
            return soloSnapshot
        }

        // Emit initial thinking snapshot right away so cards show spinners while Local AI gives instant baseline
        buildSnapshotLocked(settled = false)?.let { initial ->
            onSnapshotUpdate?.invoke(initial)
        }

        val stateMutex = Mutex()
        val httpTimeoutMs = (perProviderTimeoutMs - 1_000L).toInt().coerceIn(3_000, 20_000)

        coroutineScope {
            runnableConfigs.map { cfg ->
                async {
                    val callStart = nowMillisProvider()
                    val callOutcome = try {
                        withTimeoutOrNull(perProviderTimeoutMs) {
                            multiProviderAiManager.invokeSingleProviderForCouncil(
                                config = cfg,
                                prompts = prompts,
                                imageBase64Jpeg = imageBase64Jpeg,
                                fallbackTrack = fallbackTrack,
                                fallbackSlot = fallbackSlot,
                                fallbackLineup = fallbackLineup,
                                timeoutMs = httpTimeoutMs
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        MultiProviderAiManager.SingleProviderCallOutcome.Failed(
                            provider = cfg.provider,
                            modelAttempted = cfg.model,
                            latencyMs = (nowMillisProvider() - callStart).coerceAtLeast(1L),
                            httpCode = null,
                            isTimeout = false,
                            isNetworkError = true,
                            detail = "Offline / Limit (${t.message ?: t.javaClass.simpleName})"
                        )
                    }

                    val elapsed = (nowMillisProvider() - callStart).coerceAtLeast(1L)
                    val stat = accuracyStats[cfg.provider]

                    val memberResult: CouncilMemberResult = when (callOutcome) {
                        null -> CouncilMemberResult(
                            provider = cfg.provider,
                            modelId = cfg.model,
                            status = CouncilMemberStatus.ERROR,
                            latencyMs = elapsed,
                            statusDetail = "Offline / Limit (Timeout)",
                            historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                            historicalEvaluated = stat?.evaluatedCount ?: 0,
                            historicalCorrect = stat?.correctCount ?: 0
                        )

                        is MultiProviderAiManager.SingleProviderCallOutcome.RateLimited -> CouncilMemberResult(
                            provider = cfg.provider,
                            modelId = callOutcome.modelAttempted,
                            status = CouncilMemberStatus.RATE_LIMITED,
                            latencyMs = callOutcome.latencyMs,
                            statusDetail = callOutcome.detail,
                            historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                            historicalEvaluated = stat?.evaluatedCount ?: 0,
                            historicalCorrect = stat?.correctCount ?: 0
                        )

                        is MultiProviderAiManager.SingleProviderCallOutcome.Failed -> CouncilMemberResult(
                            provider = cfg.provider,
                            modelId = callOutcome.modelAttempted,
                            status = CouncilMemberStatus.ERROR,
                            latencyMs = callOutcome.latencyMs,
                            statusDetail = callOutcome.detail,
                            historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                            historicalEvaluated = stat?.evaluatedCount ?: 0,
                            historicalCorrect = stat?.correctCount ?: 0
                        )

                        is MultiProviderAiManager.SingleProviderCallOutcome.Success -> {
                            val pred = callOutcome.prediction
                            if (callOutcome.autoHealedFromModel != null) {
                                onModelAutoHealed?.invoke(cfg.provider, callOutcome.modelUsed)
                            }
                            CouncilMemberResult(
                                provider = cfg.provider,
                                modelId = callOutcome.modelUsed,
                                status = CouncilMemberStatus.ACTIVE,
                                latencyMs = callOutcome.latencyMs,
                                topPick = pred.predictedWinner,
                                probabilities = pred.probabilities,
                                confidence = pred.confidence,
                                reason = pred.reason,
                                detectedTrack = pred.detectedTrack,
                                detectedSlot = pred.detectedSlot,
                                detectedCars = pred.detectedCars,
                                statusDetail = callOutcome.statusNote ?: "Active",
                                historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
                                historicalEvaluated = stat?.evaluatedCount ?: 0,
                                historicalCorrect = stat?.correctCount ?: 0,
                                autoHealedFromModel = callOutcome.autoHealedFromModel
                            )
                        }
                    }

                    val liveSnapshot = stateMutex.withLock {
                        memberMap[cfg.provider] = memberResult

                        // If pre-race OCR didn't have complete Track/Cars yet and this Cloud Vision result filled them in,
                        // lazily build Local Adaptive AI baseline so both Local and Cloud vote together.
                        if (effectiveBaseline == null &&
                            callOutcome is MultiProviderAiManager.SingleProviderCallOutcome.Success
                        ) {
                            val pred = callOutcome.prediction
                            val resolvedTrack = fallbackTrack ?: pred.detectedTrack
                            val resolvedSlot = (fallbackSlot ?: pred.detectedSlot)?.takeIf { it in 1..3 } ?: 1
                            val resolvedCars = if (fallbackLineup.size == 3) {
                                fallbackLineup
                            } else {
                                pred.detectedCars
                            }
                            if (resolvedTrack != null && resolvedCars.size == 3) {
                                val baseline = aiEngine.predict(
                                    trackType = resolvedTrack,
                                    trackSlot = resolvedSlot,
                                    candidates = resolvedCars,
                                    history = history,
                                    brainState = brainState
                                )
                                effectiveBaseline = baseline
                                memberMap[AiProvider.LOCAL_AI] = buildLocalMember(
                                    baseline = baseline,
                                    stat = accuracyStats[AiProvider.LOCAL_AI]
                                )
                            }
                        }

                        buildSnapshotLocked(settled = false)
                    }

                    if (liveSnapshot != null) {
                        onSnapshotUpdate?.invoke(liveSnapshot)
                    }
                }
            }.awaitAll()
        }

        val finalSnapshot = stateMutex.withLock {
            buildSnapshotLocked(settled = true)
        }
        if (finalSnapshot != null) {
            onSnapshotUpdate?.invoke(finalSnapshot)
        }
        return finalSnapshot
    }

    private fun buildLocalMember(
        baseline: AiPredictionResult,
        stat: ProviderAccuracyStat?
    ): CouncilMemberResult {
        val top = baseline.topPick
        val probs = baseline.predictions.associate { it.vehicle to it.winProbabilityPercent }
        val pctLabel = top?.let { "${it.winProbabilityPercent.roundToInt()}%" } ?: ""
        val reasonText = top?.reasonTag?.takeIf { it.isNotBlank() }
            ?: "6-factor weights ($pctLabel)"
        return CouncilMemberResult(
            provider = AiProvider.LOCAL_AI,
            modelId = AiProvider.LOCAL_AI.defaultModel,
            status = CouncilMemberStatus.ACTIVE,
            latencyMs = 1L,
            topPick = top?.vehicle,
            probabilities = probs,
            confidence = baseline.confidenceLabel,
            reason = reasonText,
            detectedTrack = baseline.trackType,
            detectedSlot = baseline.trackSlot,
            detectedCars = baseline.predictions.map { it.vehicle },
            statusDetail = "Active • Instant",
            historicalAccuracyPercent = stat?.takeIf { it.hasData }?.accuracyPercent,
            historicalEvaluated = stat?.evaluatedCount ?: 0,
            historicalCorrect = stat?.correctCount ?: 0
        )
    }

    companion object {
        const val DEFAULT_PROVIDER_TIMEOUT_MS = 13_000L
    }
}
