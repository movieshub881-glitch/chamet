package com.chamet.autologger.data.repository

import com.chamet.autologger.data.local.RaceRoundDao
import com.chamet.autologger.data.local.RaceRoundEntity
import com.chamet.autologger.domain.model.RaceRound
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RaceRepository(
    private val dao: RaceRoundDao
) {
    fun observeAllRounds(): Flow<List<RaceRound>> =
        dao.observeAllRounds().map { list -> list.map { it.toDomain() } }

    fun observeRoundCount(): Flow<Int> = dao.observeRoundCount()

    suspend fun getAllRoundsOnce(): List<RaceRound> =
        dao.getAllRoundsOnce().map { it.toDomain() }

    suspend fun getLatestRound(): RaceRound? =
        dao.getLatestRound()?.toDomain()

    suspend fun insertRound(round: RaceRound): Long =
        dao.insertRound(RaceRoundEntity.fromDomain(round))

    suspend fun deleteRound(id: Long) {
        dao.deleteById(id)
    }

    suspend fun clearAllRounds() {
        dao.clearAll()
    }
}
