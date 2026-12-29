package com.chamet.autologger.data.repository

import com.chamet.autologger.data.local.AiBrainDao
import com.chamet.autologger.data.local.AiBrainStateEntity
import com.chamet.autologger.data.local.RaceRoundDao
import com.chamet.autologger.data.local.RaceRoundEntity
import com.chamet.autologger.data.local.SpeedMatrixDao
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class RaceRepository(
    private val dao: RaceRoundDao,
    private val aiBrainDao: AiBrainDao,
    private val speedMatrixDao: SpeedMatrixDao? = null
) {
    fun observeAllRounds(): Flow<List<RaceRound>> =
        dao.observeAllRounds().map { list -> list.map { it.toDomain() } }

    fun observeRoundCount(): Flow<Int> = dao.observeRoundCount()

    fun observeAiBrainState(): Flow<AiBrainState> =
        aiBrainDao.observeBrainState().map { it?.toDomain() ?: AiBrainState() }

    fun observeSpeedMatrix(): Flow<SpeedMatrix> =
        speedMatrixDao?.observeMatrix() ?: flowOf(SpeedMatrix.DEFAULT)

    suspend fun getSpeedMatrixOnce(): SpeedMatrix =
        speedMatrixDao?.getMatrixOnce() ?: SpeedMatrix.DEFAULT

    suspend fun updateSpeedCell(trackType: TrackType, vehicleType: VehicleType, speed: Double) {
        speedMatrixDao?.updateSpeed(trackType, vehicleType, speed)
    }

    suspend fun saveSpeedMatrix(matrix: SpeedMatrix) {
        speedMatrixDao?.saveMatrix(matrix)
    }

    suspend fun resetSpeedMatrixToDefaults() {
        speedMatrixDao?.resetToDefaults()
    }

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
