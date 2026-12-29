package com.chamet.autologger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Dao
interface SpeedMatrixDao {

    @Query("SELECT * FROM speed_matrix")
    fun observeAllEntries(): Flow<List<SpeedMatrixEntity>>

    @Query("SELECT * FROM speed_matrix")
    suspend fun getAllEntriesOnce(): List<SpeedMatrixEntity>

    @Query("SELECT * FROM speed_matrix WHERE trackType = :trackType AND vehicleType = :vehicleType LIMIT 1")
    suspend fun getEntry(trackType: String, vehicleType: String): SpeedMatrixEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SpeedMatrixEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<SpeedMatrixEntity>)

    @Query("DELETE FROM speed_matrix")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM speed_matrix")
    suspend fun count(): Int

    /** Observes the complete 6x9 [SpeedMatrix], filling any missing cells with defaults. */
    fun observeMatrix(): Flow<SpeedMatrix> =
        observeAllEntries().map { entries -> SpeedMatrixEntity.toMatrix(entries) }

    /** Loads the complete 6x9 [SpeedMatrix] once, filling any missing cells with defaults. */
    suspend fun getMatrixOnce(): SpeedMatrix =
        SpeedMatrixEntity.toMatrix(getAllEntriesOnce())

    /** Updates a single cell in the persisted matrix. */
    suspend fun updateSpeed(trackType: TrackType, vehicleType: VehicleType, speed: Double) {
        val safeSpeed = if (speed.isFinite() && speed >= 0.0) speed else 0.0
        upsert(SpeedMatrixEntity(trackType.name, vehicleType.name, safeSpeed))
    }

    /** Saves an entire [SpeedMatrix] atomically. */
    @Transaction
    suspend fun saveMatrix(matrix: SpeedMatrix) {
        upsertAll(SpeedMatrixEntity.fromMatrix(matrix))
    }

    /** Resets all 54 cells to the default 6x9 speed matrix. */
    @Transaction
    suspend fun resetToDefaults() {
        clearAll()
        upsertAll(SpeedMatrixEntity.fromMatrix(SpeedMatrix.DEFAULT))
    }
}
