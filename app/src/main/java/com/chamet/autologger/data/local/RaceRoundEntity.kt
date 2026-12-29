package com.chamet.autologger.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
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
    val memberOutcomes: List<CouncilMemberRoundOutcome> = emptyList(),
    val segmentPercentagesJson: String = "",
    val predictedHiddenTracksJson: String = "",
    val hiddenTrackHit: Boolean? = null,
    val speedSignal: String = "",
    val effectiveSpeedDetails: String = "",
    val oddsJson: String = ""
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
        memberOutcomes = memberOutcomes,
        segmentPercentages = parseTrackPercentMap(segmentPercentagesJson),
        predictedHiddenTracks = parseStringList(predictedHiddenTracksJson),
        hiddenTrackHit = hiddenTrackHit,
        speedSignal = speedSignal,
        effectiveSpeedDetails = effectiveSpeedDetails,
        oddsMap = parseVehicleDoubleMap(oddsJson)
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
            memberOutcomes = round.memberOutcomes,
            segmentPercentagesJson = encodeTrackPercentMap(round.segmentPercentages),
            predictedHiddenTracksJson = encodeStringList(round.predictedHiddenTracks),
            hiddenTrackHit = round.hiddenTrackHit,
            speedSignal = round.speedSignal,
            effectiveSpeedDetails = round.effectiveSpeedDetails,
            oddsJson = encodeVehicleDoubleMap(round.oddsMap)
        )

        internal fun encodeTrackPercentMap(map: Map<TrackType, Double>): String {
            if (map.isEmpty()) return ""
            val encoded = linkedMapOf<String, Any?>()
            for ((k, v) in map) {
                encoded[k.name] = v
            }
            return MiniJson.stringify(encoded)
        }

        internal fun parseTrackPercentMap(raw: String?): Map<TrackType, Double> {
            if (raw.isNullOrBlank()) return emptyMap()
            val obj = MiniJson.parseObjectOrNull(raw) ?: return emptyMap()
            val out = linkedMapOf<TrackType, Double>()
            for ((k, v) in obj) {
                val track = TrackType.entries.firstOrNull { it.name.equals(k, ignoreCase = true) }
                    ?: continue
                val pct = (v as? Number)?.toDouble() ?: v?.toString()?.toDoubleOrNull() ?: continue
                if (pct > 0.0) out[track] = pct
            }
            return out
        }

        internal fun encodeVehicleDoubleMap(map: Map<VehicleType, Double>): String {
            if (map.isEmpty()) return ""
            val encoded = linkedMapOf<String, Any?>()
            for ((k, v) in map) {
                encoded[k.name] = v
            }
            return MiniJson.stringify(encoded)
        }

        internal fun parseVehicleDoubleMap(raw: String?): Map<VehicleType, Double> {
            if (raw.isNullOrBlank()) return emptyMap()
            val obj = MiniJson.parseObjectOrNull(raw) ?: return emptyMap()
            val out = linkedMapOf<VehicleType, Double>()
            for ((k, v) in obj) {
                val vehicle = VehicleType.entries.firstOrNull { it.name.equals(k, ignoreCase = true) }
                    ?: continue
                val num = (v as? Number)?.toDouble() ?: v?.toString()?.toDoubleOrNull() ?: continue
                if (num > 0.0) out[vehicle] = num
            }
            return out
        }

        internal fun encodeStringList(items: List<String>): String {
            if (items.isEmpty()) return ""
            return MiniJson.stringify(items)
        }

        internal fun parseStringList(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val parsed = MiniJson.parse(raw) as? List<*> ?: return emptyList()
                parsed.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
            } catch (_: Throwable) {
                emptyList()
            }
        }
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
