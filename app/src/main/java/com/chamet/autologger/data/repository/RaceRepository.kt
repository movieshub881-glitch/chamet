package com.chamet.autologger.data.repository

import com.chamet.autologger.data.local.AiBrainDao
import com.chamet.autologger.data.local.AiBrainStateEntity
import com.chamet.autologger.data.local.Lucky28BrainStateEntity
import com.chamet.autologger.data.local.Lucky28Dao
import com.chamet.autologger.data.local.Lucky28RoundEntity
import com.chamet.autologger.data.local.RaceRoundDao
import com.chamet.autologger.data.local.RaceRoundEntity
import com.chamet.autologger.data.local.SpeedMatrixDao
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.Lucky28BrainState
import com.chamet.autologger.domain.model.Lucky28Round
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
    private val speedMatrixDao: SpeedMatrixDao? = null,
    private val lucky28Dao: Lucky28Dao? = null
) {
    fun observeAllRounds(): Flow<List<RaceRound>> =
        dao.observeAllRounds().map { list -> list.map { it.toDomain() } }

    fun observeRoundCount(): Flow<Int> = dao.observeRoundCount()

    fun observeAiBrainState(): Flow<AiBrainState> =
        aiBrainDao.observeBrainState().map { it?.toDomain() ?: AiBrainState() }

    fun observeSpeedMatrix(): Flow<SpeedMatrix> =
        speedMatrixDao?.observeMatrix() ?: flowOf(SpeedMatrix.DEFAULT)

    fun observeLucky28Rounds(): Flow<List<Lucky28Round>> =
        lucky28Dao?.observeAllRounds()?.map { list -> list.map { it.toDomain() } }
            ?: flowOf(emptyList())

    fun observeLucky28RoundCount(): Flow<Int> =
        lucky28Dao?.observeRoundCount() ?: flowOf(0)

    fun observeLucky28BrainState(): Flow<Lucky28BrainState> =
        lucky28Dao?.observeBrainState()?.map { it?.toDomain() ?: Lucky28BrainState() }
            ?: flowOf(Lucky28BrainState())

    suspend fun getLucky28RoundsOnce(): List<Lucky28Round> =
        lucky28Dao?.getAllRoundsOnce()?.map { it.toDomain() } ?: emptyList()

    suspend fun getLucky28BrainStateOnce(): Lucky28BrainState =
        lucky28Dao?.getBrainStateOnce()?.toDomain() ?: Lucky28BrainState()

    suspend fun insertLucky28Round(round: Lucky28Round): Long =
        lucky28Dao?.insertRound(Lucky28RoundEntity.fromDomain(round)) ?: 0L

    suspend fun saveLucky28BrainState(state: Lucky28BrainState) {
        lucky28Dao?.upsertBrainState(Lucky28BrainStateEntity.fromDomain(state))
    }

    suspend fun resetLucky28BrainAndData() {
        lucky28Dao?.clearRounds()
        lucky28Dao?.upsertBrainState(Lucky28BrainStateEntity.fromDomain(Lucky28BrainState()))
    }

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
