package com.chamet.autologger.data.local

import androidx.room.Entity
import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType

@Entity(
    tableName = "speed_matrix",
    primaryKeys = ["trackType", "vehicleType"]
)
data class SpeedMatrixEntity(
    val trackType: String,
    val vehicleType: String,
    val speed: Double
) {
    fun toCellOrNull(): SpeedMatrix.SpeedMatrixCell? {
        val track = TrackType.entries.firstOrNull { it.name.equals(trackType, ignoreCase = true) }
            ?: return null
        val vehicle = VehicleType.entries.firstOrNull { it.name.equals(vehicleType, ignoreCase = true) }
            ?: return null
        return SpeedMatrix.SpeedMatrixCell(track, vehicle, speed)
    }

    companion object {
        fun fromCell(cell: SpeedMatrix.SpeedMatrixCell): SpeedMatrixEntity = SpeedMatrixEntity(
            trackType = cell.trackType.name,
            vehicleType = cell.vehicleType.name,
            speed = cell.speed
        )

        fun fromMatrix(matrix: SpeedMatrix = SpeedMatrix.DEFAULT): List<SpeedMatrixEntity> =
            matrix.toEntries().map(::fromCell)

        fun toMatrix(entities: List<SpeedMatrixEntity>): SpeedMatrix =
            SpeedMatrix.fromCells(entities.mapNotNull { it.toCellOrNull() })
    }
}
