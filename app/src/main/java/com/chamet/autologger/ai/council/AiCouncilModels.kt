package com.chamet.autologger.ai.council

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType

enum class LocalAiModelId(
    val id: String,
    val displayName: String,
    val shortCode: String,
    val specialty: String
) {
    PATTERN_BOT(
        id = "PATTERN_BOT",
        displayName = "PatternBot",
        shortCode = "P",
        specialty = "Exact Historical Recall"
    ),
    ADAPT_BOT(
        id = "ADAPT_BOT",
        displayName = "AdaptBot",
        shortCode = "A",
        specialty = "6-Factor Online Learning"
    ),
    ELO_BOT(
        id = "ELO_BOT",
        displayName = "EloBot",
        shortCode = "E",
        specialty = "Head-to-Head & Track Elo"
    ),
    TREND_BOT(
        id = "TREND_BOT",
        displayName = "TrendBot",
        shortCode = "T",
        specialty = "Recent Momentum & Streaks"
    ),
    BAYES_BOT(
        id = "BAYES_BOT",
        displayName = "BayesBot",
        shortCode = "B",
        specialty = "Laplace Naive Bayes"
    ),
    PHYSICS_BOT(
        id = "PHYSICS_BOT",
        displayName = "PhysicsBot",
        shortCode = "Ph",
        specialty = "Terrain Affinity & Slot Bias"
    );

    companion object {
        fun fromId(rawId: String?): LocalAiModelId? {
            if (rawId.isNullOrBlank()) return null
            return entries.firstOrNull {
                it.id.equals(rawId, ignoreCase = true) ||
                    it.displayName.equals(rawId, ignoreCase = true)
            }
        }
    }
}

data class LocalModelPrediction(
    val modelId: LocalAiModelId,
    val topPick: VehicleType,
    val probabilities: Map<VehicleType, Double>,
    val confidenceTier: String,
    val reason: String,
    val computeTimeMs: Long = 0L,
    val trustWeightApplied: Double = 1.0,
    val historicalAccuracyPercent: Double? = null,
    val historicalEvaluated: Int = 0,
    val historicalCorrect: Int = 0,
    val currentStreak: Int = 0
)

data class CouncilConsensusResult(
    val trackType: TrackType,
    val trackSlot: Int,
    val lineup: List<VehicleType>,
    val finalPick: VehicleType,
    val blendedProbabilities: Map<VehicleType, Double>,
    val orderedVehicles: List<VehicleType>,
    val agreeCount: Int,
    val totalModels: Int,
    val agreementRatioLabel: String,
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
    val models: List<LocalModelPrediction>,
    val consensus: CouncilConsensusResult,
    val adaptBaseline: AiPredictionResult,
    val totalElapsedMs: Long = 1L,
    val updatedAtMillis: Long = System.currentTimeMillis()
) {
    fun modelResultFor(modelId: LocalAiModelId): LocalModelPrediction? =
        models.firstOrNull { it.modelId == modelId }
}

data class ModelAccuracyStat(
    val modelId: LocalAiModelId,
    val evaluatedCount: Int = 0,
    val correctCount: Int = 0,
    val recentEvaluatedCount: Int = 0,
    val recentCorrectCount: Int = 0,
    val currentStreak: Int = 0,
    val bestStreak: Int = 0,
    val metaWeight: Double = 1.0
) {
    val accuracyPercent: Double
        get() = if (evaluatedCount == 0) 0.0 else (correctCount * 100.0) / evaluatedCount

    val recentAccuracyPercent: Double
        get() = if (recentEvaluatedCount == 0) accuracyPercent else (recentCorrectCount * 100.0) / recentEvaluatedCount

    val hasData: Boolean
        get() = evaluatedCount > 0
}
