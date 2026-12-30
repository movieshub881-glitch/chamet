package com.chamet.autologger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface Lucky28Dao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRound(round: Lucky28RoundEntity): Long

    @Query("SELECT * FROM lucky28_rounds ORDER BY timestampMillis DESC, id DESC")
    fun observeAllRounds(): Flow<List<Lucky28RoundEntity>>

    @Query("SELECT * FROM lucky28_rounds ORDER BY timestampMillis DESC, id DESC")
    suspend fun getAllRoundsOnce(): List<Lucky28RoundEntity>

    @Query("SELECT COUNT(*) FROM lucky28_rounds")
    fun observeRoundCount(): Flow<Int>

    @Query("DELETE FROM lucky28_rounds")
    suspend fun clearRounds()

    @Query("SELECT * FROM lucky28_brain_state WHERE id = 1 LIMIT 1")
    fun observeBrainState(): Flow<Lucky28BrainStateEntity?>

    @Query("SELECT * FROM lucky28_brain_state WHERE id = 1 LIMIT 1")
    suspend fun getBrainStateOnce(): Lucky28BrainStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBrainState(state: Lucky28BrainStateEntity)
}
