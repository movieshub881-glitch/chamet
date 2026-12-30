package com.chamet.autologger.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.chamet.autologger.domain.model.Lucky28BrainState

@Entity(tableName = "lucky28_brain_state")
data class Lucky28BrainStateEntity(
    @PrimaryKey
    val id: Int = SINGLETON_ID,
    val dicePriorWeight: Double = Lucky28BrainState.DEFAULT_DICE_WEIGHT,
    val barSweetSpotWeight: Double = Lucky28BrainState.DEFAULT_BAR_WEIGHT,
    val sideEdgeWeight: Double = Lucky28BrainState.DEFAULT_SIDE_WEIGHT,
    val parityEdgeWeight: Double = Lucky28BrainState.DEFAULT_PARITY_WEIGHT,
    val lowYellowWeight: Double = Lucky28BrainState.DEFAULT_LOW_YELLOW_WEIGHT,
    val historyNeighborWeight: Double = Lucky28BrainState.DEFAULT_HISTORY_NEIGHBOR_WEIGHT,
    val evaluatedCount: Int = 0,
    val top8HitCount: Int = 0,
    val top1HitCount: Int = 0,
    val currentStreak: Int = 0,
    val bestStreak: Int = 0,
    val redAvoidedSuccessCount: Int = 0
) {
    fun toDomain(): Lucky28BrainState = Lucky28BrainState(
        dicePriorWeight = dicePriorWeight,
        barSweetSpotWeight = barSweetSpotWeight,
        sideEdgeWeight = sideEdgeWeight,
        parityEdgeWeight = parityEdgeWeight,
        lowYellowWeight = lowYellowWeight,
        historyNeighborWeight = historyNeighborWeight,
        evaluatedCount = evaluatedCount,
        top8HitCount = top8HitCount,
        top1HitCount = top1HitCount,
        currentStreak = currentStreak,
        bestStreak = bestStreak,
        redAvoidedSuccessCount = redAvoidedSuccessCount
    )

    companion object {
        const val SINGLETON_ID = 1

        fun fromDomain(state: Lucky28BrainState): Lucky28BrainStateEntity = Lucky28BrainStateEntity(
            id = SINGLETON_ID,
            dicePriorWeight = state.dicePriorWeight,
            barSweetSpotWeight = state.barSweetSpotWeight,
            sideEdgeWeight = state.sideEdgeWeight,
            parityEdgeWeight = state.parityEdgeWeight,
            lowYellowWeight = state.lowYellowWeight,
            historyNeighborWeight = state.historyNeighborWeight,
            evaluatedCount = state.evaluatedCount,
            top8HitCount = state.top8HitCount,
            top1HitCount = state.top1HitCount,
            currentStreak = state.currentStreak,
            bestStreak = state.bestStreak,
            redAvoidedSuccessCount = state.redAvoidedSuccessCount
        )
    }
}
