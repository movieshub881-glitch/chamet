package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType

enum class CouncilMemberStatus(val displayLabel: String) {
    THINKING("Thinking..."),
    ACTIVE("Active"),
    RATE_LIMITED("Rate Limited"),
    ERROR("Offline / Limit"),
    UNCONFIGURED("No API Key"),
    DISABLED("Disabled")
}

data class CouncilMemberResult(
    val provider: AiProvider,
    val modelId: String,
    val status: CouncilMemberStatus,
    val latencyMs: Long = 0L,
    val topPick: VehicleType? = null,
    val probabilities: Map<VehicleType, Double> = emptyMap(),
    val confidence: String = "",
    val reason: String = "",
    val detectedTrack: TrackType? = null,
    val detectedSlot: Int? = null,
    val detectedCars: List<VehicleType> = emptyList(),
    val statusDetail: String = status.displayLabel,
    val trustWeightApplied: Double = 1.0,
    val historicalAccuracyPercent: Double? = null,
    val historicalEvaluated: Int = 0,
    val historicalCorrect: Int = 0,
    val autoHealedFromModel: String? = null
) {
    val isOfflineOrLimited: Boolean
        get() = status == CouncilMemberStatus.RATE_LIMITED || status == CouncilMemberStatus.ERROR
}

data class CouncilConsensusResult(
    val trackType: TrackType,
    val trackSlot: Int,
    val lineup: List<VehicleType>,
    val finalPick: VehicleType,
    val blendedProbabilities: Map<VehicleType, Double>,
    val orderedVehicles: List<VehicleType>,
    val agreeCount: Int,
    val activeResponderCount: Int,
    val agreementShortLabel: String,
    val confidenceTier: String,
    val consensusBadge: String,
    val summaryLine: String
)

data class CouncilAnalysisSnapshot(
    val roundSignature: String,
    val trackType: TrackType,
    val trackSlot: Int,
    val lineup: List<VehicleType>,
    val members: List<CouncilMemberResult>,
    val consensus: CouncilConsensusResult,
    val isSettled: Boolean,
    val localBaseline: AiPredictionResult,
    val updatedAtMillis: Long = System.currentTimeMillis()
) {
    fun memberFor(provider: AiProvider): CouncilMemberResult? =
        members.firstOrNull { it.provider == provider }
}

data class ProviderAccuracyStat(
    val provider: AiProvider,
    val evaluatedCount: Int = 0,
    val correctCount: Int = 0,
    val recentEvaluatedCount: Int = 0,
    val recentCorrectCount: Int = 0,
    val currentStreak: Int = 0,
    val lastModelUsed: String = ""
) {
    val accuracyPercent: Double
        get() = if (evaluatedCount == 0) 0.0 else (correctCount * 100.0) / evaluatedCount

    val recentAccuracyPercent: Double
        get() = if (recentEvaluatedCount == 0) 0.0 else (recentCorrectCount * 100.0) / recentEvaluatedCount

    val hasData: Boolean
        get() = evaluatedCount > 0
}
