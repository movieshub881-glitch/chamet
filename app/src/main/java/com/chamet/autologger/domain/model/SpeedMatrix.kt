package com.chamet.autologger.domain.model

/**
 * Editable 6x9 Vehicle-Track speed lookup matrix backing [com.chamet.autologger.ai.WeightedSpeedEngine].
 *
 * Rows correspond to the 6 [TrackType] surfaces and columns correspond to the 9 [VehicleType]
 * classes. Defaults match the exact measured speed table for Chamet racing.
 */
data class SpeedMatrix(
    val speeds: Map<TrackType, Map<VehicleType, Double>> = DEFAULT_SPEEDS
) {
    /** Returns the configured speed for [vehicle] on [track], falling back to [DEFAULT_SPEEDS]. */
    fun getSpeed(track: TrackType, vehicle: VehicleType): Double {
        val value = speeds[track]?.get(vehicle) ?: DEFAULT_SPEEDS[track]?.get(vehicle) ?: 0.0
        return if (value.isFinite() && value >= 0.0) value else 0.0
    }

    /** Returns a copy of this matrix with a single cell updated (coerced to a finite non-negative speed). */
    fun withSpeed(track: TrackType, vehicle: VehicleType, speed: Double): SpeedMatrix {
        val safeSpeed = if (speed.isFinite() && speed >= 0.0) speed else 0.0
        val updatedRow = LinkedHashMap<VehicleType, Double>(VehicleType.entries.size).apply {
            for (v in VehicleType.entries) {
                put(v, if (v == vehicle) safeSpeed else getSpeed(track, v))
            }
        }
        val updatedMatrix = LinkedHashMap<TrackType, Map<VehicleType, Double>>(TrackType.entries.size).apply {
            for (t in TrackType.entries) {
                if (t == track) {
                    put(t, updatedRow)
                } else {
                    val existing = LinkedHashMap<VehicleType, Double>(VehicleType.entries.size)
                    for (v in VehicleType.entries) {
                        existing[v] = getSpeed(t, v)
                    }
                    put(t, existing)
                }
            }
        }
        return SpeedMatrix(updatedMatrix)
    }

    /** Flattens all 6x9 (54) cells in canonical enum order. */
    fun toEntries(): List<SpeedMatrixCell> = buildList(TrackType.entries.size * VehicleType.entries.size) {
        for (track in TrackType.entries) {
            for (vehicle in VehicleType.entries) {
                add(SpeedMatrixCell(track, vehicle, getSpeed(track, vehicle)))
            }
        }
    }

    data class SpeedMatrixCell(
        val trackType: TrackType,
        val vehicleType: VehicleType,
        val speed: Double
    )

    companion object {
        /** Exact default 6x9 Vehicle-Track speed matrix. */
        val DEFAULT_SPEEDS: Map<TrackType, Map<VehicleType, Double>> = mapOf(
            // Expressway
            TrackType.EXP to mapOf(
                VehicleType.SUPER to 390.0,
                VehicleType.SPORT to 300.0,
                VehicleType.CAR to 235.0,
                VehicleType.SUV to 180.0,
                VehicleType.ORV to 140.0,
                VehicleType.MONSTER to 110.0,
                VehicleType.STOCK to 100.0,
                VehicleType.MOTOR to 94.0,
                VehicleType.ATV to 80.0
            ),
            // Highway
            TrackType.HIGH to mapOf(
                VehicleType.SUPER to 320.0,
                VehicleType.SPORT to 240.0,
                VehicleType.CAR to 180.0,
                VehicleType.SUV to 143.0,
                VehicleType.ORV to 112.0,
                VehicleType.STOCK to 100.0,
                VehicleType.MONSTER to 99.0,
                VehicleType.MOTOR to 89.0,
                VehicleType.ATV to 80.0
            ),
            // Dirt
            TrackType.DIRT to mapOf(
                VehicleType.SUV to 134.0,
                VehicleType.CAR to 130.0,
                VehicleType.SPORT to 120.0,
                VehicleType.SUPER to 100.0,
                VehicleType.ORV to 92.0,
                VehicleType.MOTOR to 81.0,
                VehicleType.STOCK to 80.0,
                VehicleType.ATV to 76.0,
                VehicleType.MONSTER to 66.0
            ),
            // Bumpy
            TrackType.BUMPY to mapOf(
                VehicleType.MONSTER to 99.0,
                VehicleType.ORV to 91.0,
                VehicleType.MOTOR to 81.0,
                VehicleType.STOCK to 80.0,
                VehicleType.SUV to 76.0,
                VehicleType.CAR to 75.0,
                VehicleType.ATV to 72.0,
                VehicleType.SPORT to 66.0,
                VehicleType.SUPER to 60.0
            ),
            // Desert
            TrackType.DESS to mapOf(
                VehicleType.STOCK to 80.0,
                VehicleType.ATV to 72.0,
                VehicleType.ORV to 70.0,
                VehicleType.MOTOR to 63.0,
                VehicleType.SUV to 57.0,
                VehicleType.MONSTER to 55.0,
                VehicleType.CAR to 50.0,
                VehicleType.SPORT to 45.0,
                VehicleType.SUPER to 40.0
            ),
            // Potholes
            TrackType.POT to mapOf(
                VehicleType.MONSTER to 77.0,
                VehicleType.ATV to 72.0,
                VehicleType.MOTOR to 68.0,
                VehicleType.STOCK to 60.0,
                VehicleType.ORV to 49.0,
                VehicleType.SUV to 48.0,
                VehicleType.CAR to 45.0,
                VehicleType.SPORT to 36.0,
                VehicleType.SUPER to 32.0
            )
        )

        val DEFAULT: SpeedMatrix = SpeedMatrix(DEFAULT_SPEEDS)

        /**
         * Builds a complete [SpeedMatrix] from persisted flat cells, filling any missing entries
         * from [DEFAULT_SPEEDS] so partial database rows never break calculations.
         */
        fun fromCells(cells: Iterable<SpeedMatrixCell>): SpeedMatrix {
            val map = LinkedHashMap<TrackType, MutableMap<VehicleType, Double>>(TrackType.entries.size)
            for (track in TrackType.entries) {
                val row = LinkedHashMap<VehicleType, Double>(VehicleType.entries.size)
                for (vehicle in VehicleType.entries) {
                    row[vehicle] = DEFAULT_SPEEDS.getValue(track).getValue(vehicle)
                }
                map[track] = row
            }
            for (cell in cells) {
                if (cell.speed.isFinite() && cell.speed >= 0.0) {
                    map[cell.trackType]?.put(cell.vehicleType, cell.speed)
                }
            }
            return SpeedMatrix(map)
        }
    }
}
