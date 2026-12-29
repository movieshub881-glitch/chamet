package com.chamet.autologger.domain.model

import java.util.Locale

enum class TrackType(
    val displayName: String,
    val description: String
) {
    HIGH("HIGH", "Smooth Highway — favors top-speed street racers"),
    EXP("EXP", "Expressway — favors high-speed & aero balance"),
    DIRT("DIRT", "Dirt Track — favors AWD & off-road traction"),
    DESS("DESS", "Desert Dunes — favors high torque & sand clearance"),
    BUMPY("BUMPY", "Bumpy Road — favors heavy suspension & stability"),
    POT("POT", "Pothole Road — favors rugged big-wheel & agile rigs")
}

enum class VehicleType(
    val displayName: String,
    val baseScore: Double
) {
    MOTOR("MOTOR", 0.56),
    CAR("CAR", 0.54),
    SPORT("SPORT", 0.64),
    ATV("ATV", 0.57),
    ORV("ORV", 0.61),
    SUV("SUV", 0.59),
    STOCK("STOCK", 0.55),
    MONSTER("MONSTER", 0.62),
    SUPER("SUPER", 0.66)
}

data class LocalModelAccuracyState(
    val evaluatedCount: Int = 0,
    val correctCount: Int = 0,
    val currentStreak: Int = 0,
    val bestStreak: Int = 0
) {
    val accuracyPercent: Double
        get() = if (evaluatedCount == 0) 0.0 else (correctCount * 100.0) / evaluatedCount
}

data class Step3CalibrationState(
    val speedWeight: Double = 55.0,
    val oddsWeight: Double = 30.0,
    val momentumWeight: Double = 15.0,
    val evaluatedRounds: Int = 0,
    val highConfidenceEvaluated: Int = 0,
    val highConfidenceHits: Int = 0,
    val upsetAlertCount: Int = 0,
    val upsetHits: Int = 0,
    val skipCount: Int = 0,
    val hiddenTrackEvaluated: Int = 0,
    val hiddenTrackHits: Int = 0,
    val transitionStateJson: String = ""
) {
    private val weightTotal: Double
        get() = (speedWeight + oddsWeight + momentumWeight).takeIf { it > 0.0 } ?: 100.0

    val normalizedSpeedWeight: Double
        get() = (speedWeight / weightTotal) * 100.0

    val normalizedOddsWeight: Double
        get() = (oddsWeight / weightTotal) * 100.0

    val normalizedMomentumWeight: Double
        get() = (momentumWeight / weightTotal) * 100.0

    val highConfidenceHitRatePercent: Double
        get() = if (highConfidenceEvaluated == 0) 0.0 else (highConfidenceHits * 100.0) / highConfidenceEvaluated

    val skipRatePercent: Double
        get() = if (evaluatedRounds == 0) 0.0 else (skipCount * 100.0) / evaluatedRounds

    val hiddenTrackAccuracyPercent: Double
        get() = if (hiddenTrackEvaluated == 0) 0.0 else (hiddenTrackHits * 100.0) / hiddenTrackEvaluated

    val upsetRatePercent: Double
        get() = if (evaluatedRounds == 0) 0.0 else (upsetAlertCount * 100.0) / evaluatedRounds
}

data class AiBrainState(
    val exactWeight: Double = 40.0,
    val slotWeight: Double = 24.0,
    val trackWeight: Double = 16.0,
    val h2hWeight: Double = 8.0,
    val formWeight: Double = 7.0,
    val posWeight: Double = 5.0,
    val evaluatedCount: Int = 0,
    val correctCount: Int = 0,
    val currentStreak: Int = 0,
    val bestStreak: Int = 0,
    val modelStats: Map<String, LocalModelAccuracyState> = emptyMap(),
    val step3Calibration: Step3CalibrationState = Step3CalibrationState()
) {
    val accuracyPercent: Double
        get() = if (evaluatedCount == 0) 0.0 else (correctCount * 100.0) / evaluatedCount

    fun toWeightsSummary(): String =
        "EXACT ${fmt(exactWeight)} | SLOT ${fmt(slotWeight)} | TRACK ${fmt(trackWeight)} | " +
            "H2H ${fmt(h2hWeight)} | FORM ${fmt(formWeight)} | POS ${fmt(posWeight)}"

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f%%", v)
}

data class CouncilMemberRoundOutcome(
    val providerId: String,
    val providerLabel: String,
    val modelId: String = "",
    val pickedVehicle: VehicleType? = null,
    val pickedPercent: Double = 0.0,
    val statusLabel: String = "ACTIVE",
    val hitMissStatus: String = "N/A"
)

data class RaceRound(
    val id: Long = 0L,
    val timestampMillis: Long,
    val formattedTimestamp: String,
    val trackType: TrackType,
    val trackSlot: Int,
    val vehicle1: VehicleType,
    val vehicle2: VehicleType,
    val vehicle3: VehicleType,
    val winner: VehicleType,
    val predictedWinner: VehicleType? = null,
    val predictedWinPercent: Double? = null,
    val predictionDetails: String = "",
    val hitMissStatus: String = "N/A",
    val councilAgreement: String = "",
    val councilSummary: String = "",
    val memberOutcomes: List<CouncilMemberRoundOutcome> = emptyList(),
    val segmentPercentages: Map<TrackType, Double> = emptyMap(),
    val predictedHiddenTracks: List<String> = emptyList(),
    val hiddenTrackHit: Boolean? = null,
    val speedSignal: String = "",
    val effectiveSpeedDetails: String = "",
    val oddsMap: Map<VehicleType, Double> = emptyMap()
) {
    val lineup: List<VehicleType>
        get() = listOf(vehicle1, vehicle2, vehicle3)

    val trackAndSlot: String
        get() = "${trackType.name}-$trackSlot"

    fun segmentPercentagesFormatted(): String {
        if (segmentPercentages.isEmpty()) return ""
        return segmentPercentages.entries
            .filter { it.value > 0.0 }
            .sortedByDescending { it.value }
            .joinToString(", ") { (track, pct) ->
                String.format(Locale.US, "%s %.0f%%", track.name, pct)
            }
    }

    fun toCopyableText(rowNumber: Int? = null): String {
        val roundLabel = if (rowNumber != null) "Round #$rowNumber" else "Round #$id"
        return buildString {
            append("$roundLabel | $formattedTimestamp | Track: ${trackType.name} Slot $trackSlot | Status: $hitMissStatus\n")
            append("  Lineup: 1.${vehicle1.name}, 2.${vehicle2.name}, 3.${vehicle3.name} | Actual Winner: ${winner.name}\n")
            val segmentText = segmentPercentagesFormatted()
            if (segmentText.isNotBlank()) {
                val hiddenTag = when (hiddenTrackHit) {
                    true -> " (Hidden Match: HIT)"
                    false -> " (Hidden Match: MISS)"
                    null -> ""
                }
                append("  Track Mix: $segmentText$hiddenTag\n")
            }
            if (speedSignal.isNotBlank() || effectiveSpeedDetails.isNotBlank()) {
                val sig = speedSignal.ifBlank { "INFO" }
                val det = effectiveSpeedDetails.ifBlank { "--" }
                append("  Speed Engine [$sig]: $det\n")
            }
            if (oddsMap.isNotEmpty()) {
                val oddsStr = lineup.mapNotNull { car ->
                    oddsMap[car]?.let { o -> String.format(Locale.US, "%s %.2fx", car.name, o) }
                }.joinToString(" | ")
                if (oddsStr.isNotBlank()) {
                    append("  Odds: $oddsStr\n")
                }
            }
            if (predictedWinner != null && predictedWinPercent != null) {
                val agreeTag = if (councilAgreement.isNotBlank()) " [$councilAgreement]" else ""
                append(
                    String.format(
                        Locale.US,
                        "  Final Consensus: %s (%.1f%%)%s",
                        predictedWinner.name,
                        predictedWinPercent,
                        agreeTag
                    )
                )
                if (predictionDetails.isNotBlank()) {
                    append(" | Probabilities: $predictionDetails")
                }
                append("\n")
            } else if (predictionDetails.isNotBlank()) {
                append("  Probabilities: $predictionDetails\n")
            }
            if (councilSummary.isNotBlank()) {
                append("  Verdict: $councilSummary\n")
            }
            if (memberOutcomes.isNotEmpty()) {
                val picksSummary = memberOutcomes.joinToString(" | ") { member ->
                    if (member.pickedVehicle != null) {
                        String.format(
                            Locale.US,
                            "%s: %s (%.0f%%) %s",
                            member.providerLabel,
                            member.pickedVehicle.name,
                            member.pickedPercent,
                            member.hitMissStatus
                        )
                    } else {
                        "${member.providerLabel}: Offline/Limit"
                    }
                }
                append("  AI Picks: $picksSummary")
            }
        }.trimEnd()
    }
}
