package com.chamet.autologger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AiBrainDao {

    @Query("SELECT * FROM ai_brain_state WHERE id = 1 LIMIT 1")
    fun observeBrainState(): Flow<AiBrainStateEntity?>

    @Query("SELECT * FROM ai_brain_state WHERE id = 1 LIMIT 1")
    suspend fun getBrainStateOnce(): AiBrainStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBrainState(state: AiBrainStateEntity)

    @Query("DELETE FROM ai_brain_state")
    suspend fun clearBrainState()
}
