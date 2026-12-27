package com.chamet.autologger.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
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
    val hitMissStatus: String = "N/A"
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
        hitMissStatus = hitMissStatus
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
            hitMissStatus = round.hitMissStatus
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
}
