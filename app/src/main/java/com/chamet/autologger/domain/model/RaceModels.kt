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
    val modelStats: Map<String, LocalModelAccuracyState> = emptyMap()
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
    val memberOutcomes: List<CouncilMemberRoundOutcome> = emptyList()
) {
    val lineup: List<VehicleType>
        get() = listOf(vehicle1, vehicle2, vehicle3)

    val trackAndSlot: String
        get() = "${trackType.name}-$trackSlot"

    fun toCopyableText(rowNumber: Int? = null): String {
        val roundLabel = if (rowNumber != null) "Round #$rowNumber" else "Round #$id"
        return buildString {
            append("$roundLabel | $formattedTimestamp | Track: ${trackType.name} Slot $trackSlot | Status: $hitMissStatus\n")
            append("  Lineup: 1.${vehicle1.name}, 2.${vehicle2.name}, 3.${vehicle3.name} | Actual Winner: ${winner.name}\n")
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
