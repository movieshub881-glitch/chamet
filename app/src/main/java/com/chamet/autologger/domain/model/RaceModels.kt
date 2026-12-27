package com.chamet.autologger.domain.model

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
    val predictedWinPercent: Double? = null
) {
    val lineup: List<VehicleType>
        get() = listOf(vehicle1, vehicle2, vehicle3)

    val trackAndSlot: String
        get() = "${trackType.name}-$trackSlot"

    fun toCopyableText(rowNumber: Int? = null): String {
        val prefix = if (rowNumber != null) "#$rowNumber | " else ""
        return "${prefix}$formattedTimestamp | Track: ${trackType.name} Slot $trackSlot | " +
            "Cars: ${vehicle1.name}, ${vehicle2.name}, ${vehicle3.name} | Winner: ${winner.name}"
    }
}
