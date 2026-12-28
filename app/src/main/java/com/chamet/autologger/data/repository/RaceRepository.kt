package com.chamet.autologger.data.repository

import com.chamet.autologger.data.local.AiBrainDao
import com.chamet.autologger.data.local.AiBrainStateEntity
import com.chamet.autologger.data.local.RaceRoundDao
import com.chamet.autologger.data.local.RaceRoundEntity
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RaceRepository(
    private val dao: RaceRoundDao,
    private val aiBrainDao: AiBrainDao
) {
    fun observeAllRounds(): Flow<List<RaceRound>> =
        dao.observeAllRounds().map { list -> list.map { it.toDomain() } }

    fun observeRoundCount(): Flow<Int> = dao.observeRoundCount()

    fun observeAiBrainState(): Flow<AiBrainState> =
        aiBrainDao.observeBrainState().map { it?.toDomain() ?: AiBrainState() }

    suspend fun getAllRoundsOnce(): List<RaceRound> =
        dao.getAllRoundsOnce().map { it.toDomain() }

    suspend fun getLatestRound(): RaceRound? =
        dao.getLatestRound()?.toDomain()

    suspend fun getAiBrainStateOnce(): AiBrainState =
        aiBrainDao.getBrainStateOnce()?.toDomain() ?: AiBrainState()

    suspend fun saveAiBrainState(state: AiBrainState) {
        aiBrainDao.upsertBrainState(AiBrainStateEntity.fromDomain(state))
    }

    suspend fun insertRound(round: RaceRound): Long =
        dao.insertRound(RaceRoundEntity.fromDomain(round))

    suspend fun importRounds(rounds: List<RaceRound>, updatedBrain: AiBrainState?) {
        if (rounds.isNotEmpty()) {
            dao.insertRounds(rounds.map { RaceRoundEntity.fromDomain(it) })
        }
        if (updatedBrain != null) {
            aiBrainDao.upsertBrainState(AiBrainStateEntity.fromDomain(updatedBrain))
        }
    }

    suspend fun replaceWithBackup(rounds: List<RaceRound>, brainState: AiBrainState?) {
        dao.clearAll()
        if (rounds.isNotEmpty()) {
            dao.insertRounds(rounds.map { RaceRoundEntity.fromDomain(it) })
        }
        aiBrainDao.upsertBrainState(AiBrainStateEntity.fromDomain(brainState ?: AiBrainState()))
    }

    suspend fun deleteRound(id: Long) {
        dao.deleteById(id)
    }

    suspend fun clearAllRounds() {
        dao.clearAll()
    }

    suspend fun resetAiBrainAndData() {
        dao.clearAll()
        aiBrainDao.upsertBrainState(AiBrainStateEntity.fromDomain(AiBrainState()))
    }
}
