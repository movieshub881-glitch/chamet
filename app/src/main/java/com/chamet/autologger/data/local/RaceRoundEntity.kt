package com.chamet.autologger.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.chamet.autologger.ai.cloud.MiniJson
import com.chamet.autologger.domain.model.CouncilMemberRoundOutcome
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType

@Entity(
    tableName = "race_rounds",
    indices = [
        Index(value = ["timestampMillis"]),
        Index(value = ["trackType", "trackSlot"])
    ]
)
data class RaceRoundEntity(
    @PrimaryKey(autoGenerate = true)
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
    fun toDomain(): RaceRound = RaceRound(
        id = id,
        timestampMillis = timestampMillis,
        formattedTimestamp = formattedTimestamp,
        trackType = trackType,
        trackSlot = trackSlot,
        vehicle1 = vehicle1,
        vehicle2 = vehicle2,
        vehicle3 = vehicle3,
        winner = winner,
        predictedWinner = predictedWinner,
        predictedWinPercent = predictedWinPercent,
        predictionDetails = predictionDetails,
        hitMissStatus = hitMissStatus,
        councilAgreement = councilAgreement,
        councilSummary = councilSummary,
        memberOutcomes = memberOutcomes
    )

    companion object {
        fun fromDomain(round: RaceRound): RaceRoundEntity = RaceRoundEntity(
            id = round.id,
            timestampMillis = round.timestampMillis,
            formattedTimestamp = round.formattedTimestamp,
            trackType = round.trackType,
            trackSlot = round.trackSlot,
            vehicle1 = round.vehicle1,
            vehicle2 = round.vehicle2,
            vehicle3 = round.vehicle3,
            winner = round.winner,
            predictedWinner = round.predictedWinner,
            predictedWinPercent = round.predictedWinPercent,
            predictionDetails = round.predictionDetails,
            hitMissStatus = round.hitMissStatus,
            councilAgreement = round.councilAgreement,
            councilSummary = round.councilSummary,
            memberOutcomes = round.memberOutcomes
        )
    }
}

class RaceTypeConverters {
    @TypeConverter
    fun fromTrackType(value: TrackType): String = value.name

    @TypeConverter
    fun toTrackType(value: String): TrackType = TrackType.valueOf(value)

    @TypeConverter
    fun fromVehicleType(value: VehicleType?): String? = value?.name

    @TypeConverter
    fun toVehicleType(value: String?): VehicleType? = value?.let { VehicleType.valueOf(it) }

    @TypeConverter
    fun fromCouncilMemberOutcomes(value: List<CouncilMemberRoundOutcome>?): String {
        if (value.isNullOrEmpty()) return ""
        val list = value.map { item ->
            linkedMapOf<String, Any?>(
                "providerId" to item.providerId,
                "providerLabel" to item.providerLabel,
                "modelId" to item.modelId,
                "pickedVehicle" to item.pickedVehicle?.name,
                "pickedPercent" to item.pickedPercent,
                "statusLabel" to item.statusLabel,
                "hitMissStatus" to item.hitMissStatus
            )
        }
        return MiniJson.stringify(list)
    }

    @TypeConverter
    fun toCouncilMemberOutcomes(raw: String?): List<CouncilMemberRoundOutcome> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val parsed = MiniJson.parse(raw) as? List<*> ?: return emptyList()
            parsed.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val providerId = map["providerId"]?.toString()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val providerLabel = map["providerLabel"]?.toString()?.ifBlank { providerId } ?: providerId
                val modelId = map["modelId"]?.toString().orEmpty()
                val pickName = map["pickedVehicle"]?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                val pickedVehicle = pickName?.let {
                    VehicleType.entries.firstOrNull { v -> v.name.equals(it, ignoreCase = true) }
                }
                val pct = (map["pickedPercent"] as? Number)?.toDouble()
                    ?: map["pickedPercent"]?.toString()?.toDoubleOrNull()
                    ?: 0.0
                val statusLabel = map["statusLabel"]?.toString()?.ifBlank { "ACTIVE" } ?: "ACTIVE"
                val hitMiss = map["hitMissStatus"]?.toString()?.ifBlank { "N/A" } ?: "N/A"
                CouncilMemberRoundOutcome(
                    providerId = providerId,
                    providerLabel = providerLabel,
                    modelId = modelId,
                    pickedVehicle = pickedVehicle,
                    pickedPercent = pct,
                    statusLabel = statusLabel,
                    hitMissStatus = hitMiss
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
