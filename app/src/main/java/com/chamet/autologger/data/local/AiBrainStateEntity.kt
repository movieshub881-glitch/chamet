package com.chamet.autologger.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.chamet.autologger.domain.model.AiBrainState

@Entity(tableName = "ai_brain_state")
data class AiBrainStateEntity(
    @PrimaryKey
    val id: Int = SINGLETON_ID,
    val exactWeight: Double = 40.0,
    val slotWeight: Double = 24.0,
    val trackWeight: Double = 16.0,
    val h2hWeight: Double = 8.0,
    val formWeight: Double = 7.0,
    val posWeight: Double = 5.0,
    val evaluatedCount: Int = 0,
    val correctCount: Int = 0,
    val currentStreak: Int = 0,
    val bestStreak: Int = 0
) {
    fun toDomain(): AiBrainState = AiBrainState(
        exactWeight = exactWeight,
        slotWeight = slotWeight,
        trackWeight = trackWeight,
        h2hWeight = h2hWeight,
        formWeight = formWeight,
        posWeight = posWeight,
        evaluatedCount = evaluatedCount,
        correctCount = correctCount,
        currentStreak = currentStreak,
        bestStreak = bestStreak
    )

    companion object {
        const val SINGLETON_ID = 1

        fun fromDomain(state: AiBrainState): AiBrainStateEntity = AiBrainStateEntity(
            id = SINGLETON_ID,
            exactWeight = state.exactWeight,
            slotWeight = state.slotWeight,
            trackWeight = state.trackWeight,
            h2hWeight = state.h2hWeight,
            formWeight = state.formWeight,
            posWeight = state.posWeight,
            evaluatedCount = state.evaluatedCount,
            correctCount = state.correctCount,
            currentStreak = state.currentStreak,
            bestStreak = state.bestStreak
        )
    }
}
