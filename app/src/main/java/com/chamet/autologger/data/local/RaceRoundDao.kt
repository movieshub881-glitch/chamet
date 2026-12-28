package com.chamet.autologger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface RaceRoundDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRound(round: RaceRoundEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRounds(rounds: List<RaceRoundEntity>): List<Long>

    @Query("SELECT * FROM race_rounds ORDER BY timestampMillis DESC, id DESC")
    fun observeAllRounds(): Flow<List<RaceRoundEntity>>

    @Query("SELECT * FROM race_rounds ORDER BY timestampMillis DESC, id DESC")
    suspend fun getAllRoundsOnce(): List<RaceRoundEntity>

    @Query("SELECT * FROM race_rounds ORDER BY timestampMillis DESC, id DESC LIMIT 1")
    suspend fun getLatestRound(): RaceRoundEntity?

    @Query("SELECT COUNT(*) FROM race_rounds")
    fun observeRoundCount(): Flow<Int>

    @Query("DELETE FROM race_rounds WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM race_rounds")
    suspend fun clearAll()
}
