package com.chamet.autologger.domain.model

import java.util.Locale

enum class AppGameMode(val displayName: String) {
    AUTO("Auto Detect"),
    RACE("Chamet Race"),
    LUCKY_28("Lucky 28 (0-27)");

    fun next(): AppGameMode = when (this) {
        AUTO -> RACE
        RACE -> LUCKY_28
        LUCKY_28 -> AUTO
    }
}

enum class Lucky28TickState {
    NONE,
    WHITE,
    YELLOW,
    RED
}

data class Lucky28CellSnapshot(
    val number: Int,
    val tickState: Lucky28TickState = Lucky28TickState.NONE,
    val isRedNow: Boolean = false,
    val whiteFillRatio: Double = 0.0,
    val yellowOverflowRatio: Double = 0.0,
    val totalFillRatio: Double = 0.0,
    val isMaskedByOverlay: Boolean = false
)

data class Lucky28GridGeometry(
    val x0: Float,
    val dx: Float,
    val y0: Float,
    val dy: Float,
    val inlierCount: Int,
    val isCalibratedFromOcr: Boolean
) {
    fun centerXFor(col: Int): Float = x0 + col * dx
    fun centerYFor(row: Int): Float = y0 + row * dy
}

data class Lucky28FrameAnalysis(
    val isLucky28Screen: Boolean = false,
    val isBettingGridVisible: Boolean = false,
    val isResultScreenVisible: Boolean = false,
    val countdownSeconds: Int? = null,
    val playerCount: Int? = null,
    val poolDiamonds: Long? = null,
    val roomTier: String? = null,
    val cells: List<Lucky28CellSnapshot> = emptyList(),
    val liveRedNumbers: Set<Int> = emptySet(),
    val resultDigits: Triple<Int, Int, Int>? = null,
    val resultSum: Int? = null,
    val resultTags: String = "",
    val winnersCount: Int? = null,
    val gridConfidencePercent: Int = 0,
    val gridGeometry: Lucky28GridGeometry? = null,
    val diagnosticSummary: String = "",
    val rawOcrText: String = ""
)

data class Lucky28NumberPrediction(
    val number: Int,
    val winProbabilityPercent: Double,
    val compositeScore: Double,
    val reasonTag: String,
    val waysCount: Int,
    val dicePriorScore: Double,
    val barSweetSpotScore: Double,
    val lowYellowScore: Double,
    val sideEdgeScore: Double,
    val parityEdgeScore: Double,
    val historyNeighborScore: Double
) {
    val sideLabel: String get() = if (number <= 13) "S" else "B"
    val parityLabel: String get() = if (number % 2 == 0) "E" else "O"
    val tagLabel: String get() = "$sideLabel/$parityLabel"
}

data class Lucky28PredictionResult(
    val top8Predictions: List<Lucky28NumberPrediction>,
    val allSafeRanked: List<Lucky28NumberPrediction>,
    val roundRedExcluded: List<Int>,
    val liveRedNumbers: List<Int>,
    val safePoolNumbers: List<Int>,
    val smallRedPressure: Int,
    val bigRedPressure: Int,
    val evenRedPressure: Int,
    val oddRedPressure: Int,
    val confidenceLabel: String,
    val summaryLine: String,
    val brainSnapshot: Lucky28BrainState
) {
    val topPick: Lucky28NumberPrediction? get() = top8Predictions.firstOrNull()
    val predictedNumbers: List<Int> get() = top8Predictions.map { it.number }
}

data class Lucky28BrainState(
    val dicePriorWeight: Double = DEFAULT_DICE_WEIGHT,
    val barSweetSpotWeight: Double = DEFAULT_BAR_WEIGHT,
    val sideEdgeWeight: Double = DEFAULT_SIDE_WEIGHT,
    val parityEdgeWeight: Double = DEFAULT_PARITY_WEIGHT,
    val lowYellowWeight: Double = DEFAULT_LOW_YELLOW_WEIGHT,
    val historyNeighborWeight: Double = DEFAULT_HISTORY_NEIGHBOR_WEIGHT,
    val evaluatedCount: Int = 0,
    val top8HitCount: Int = 0,
    val top1HitCount: Int = 0,
    val currentStreak: Int = 0,
    val bestStreak: Int = 0,
    val redAvoidedSuccessCount: Int = 0
) {
    val top8AccuracyPercent: Double
        get() = if (evaluatedCount == 0) 0.0 else (top8HitCount * 100.0) / evaluatedCount

    val top1AccuracyPercent: Double
        get() = if (evaluatedCount == 0) 0.0 else (top1HitCount * 100.0) / evaluatedCount

    fun toWeightsSummary(): String = String.format(
        Locale.US,
        "DICE %.1f%% | BAR %.1f%% | SIDE %.1f%% | PAR %.1f%% | YEL %.1f%% | HIST %.1f%%",
        dicePriorWeight,
        barSweetSpotWeight,
        sideEdgeWeight,
        parityEdgeWeight,
        lowYellowWeight,
        historyNeighborWeight
    )

    companion object {
        const val DEFAULT_DICE_WEIGHT = 35.0
        const val DEFAULT_BAR_WEIGHT = 22.0
        const val DEFAULT_SIDE_WEIGHT = 15.0
        const val DEFAULT_PARITY_WEIGHT = 15.0
        const val DEFAULT_LOW_YELLOW_WEIGHT = 8.0
        const val DEFAULT_HISTORY_NEIGHBOR_WEIGHT = 5.0
    }
}

data class Lucky28Round(
    val id: Long = 0L,
    val timestampMillis: Long,
    val formattedTimestamp: String,
    val digit1: Int? = null,
    val digit2: Int? = null,
    val digit3: Int? = null,
    val winnerSum: Int,
    val sideTag: String = if (winnerSum <= 13) "S" else "B",
    val parityTag: String = if (winnerSum % 2 == 0) "E" else "O",
    val poolDiamonds: Long? = null,
    val playerCount: Int? = null,
    val redExcludedNumbers: List<Int> = emptyList(),
    val predictedTop8: List<Int> = emptyList(),
    val predictedDetails: String = "",
    val hitMissStatus: String = "N/A",
    val wasWinnerInRedList: Boolean = false
) {
    val digitsEquation: String
        get() = if (digit1 != null && digit2 != null && digit3 != null) {
            "$digit1+$digit2+$digit3=$winnerSum"
        } else {
            "Sum=$winnerSum"
        }

    fun toCopyableText(rowNumber: Int? = null): String {
        val label = if (rowNumber != null) "L28 #$rowNumber" else "L28 #$id"
        return buildString {
            append("$label | $formattedTimestamp | $digitsEquation ($sideTag/$parityTag) | $hitMissStatus\n")
            if (redExcludedNumbers.isNotEmpty()) {
                append("  Red Excluded (${redExcludedNumbers.size}): ${redExcludedNumbers.joinToString(",")}\n")
            } else {
                append("  Red Excluded (0): none\n")
            }
            if (predictedTop8.isNotEmpty()) {
                append("  Predicted Top 8: ${predictedTop8.joinToString(", ")}")
                if (predictedDetails.isNotBlank()) {
                    append(" | $predictedDetails")
                }
                append("\n")
            }
            if (poolDiamonds != null || playerCount != null) {
                append("  Pool: ${poolDiamonds ?: 0} | Players: ${playerCount ?: 0}")
            }
        }.trimEnd()
    }
}
