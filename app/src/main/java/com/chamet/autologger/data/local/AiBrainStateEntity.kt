package com.chamet.autologger.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.LocalModelAccuracyState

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
    val bestStreak: Int = 0,
    val modelStatsJson: String = ""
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
        bestStreak = bestStreak,
        modelStats = parseModelStatsJson(modelStatsJson)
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
            bestStreak = state.bestStreak,
            modelStatsJson = encodeModelStatsJson(state.modelStats)
        )

        internal fun encodeModelStatsJson(stats: Map<String, LocalModelAccuracyState>): String {
            if (stats.isEmpty()) return ""
            val map = linkedMapOf<String, Any?>()
            for ((key, value) in stats) {
                map[key] = linkedMapOf(
                    "evaluatedCount" to value.evaluatedCount,
                    "correctCount" to value.correctCount,
                    "currentStreak" to value.currentStreak,
                    "bestStreak" to value.bestStreak
                )
            }
            return MiniJson.stringify(map)
        }

        internal fun parseModelStatsJson(raw: String?): Map<String, LocalModelAccuracyState> {
            if (raw.isNullOrBlank()) return emptyMap()
            val obj = MiniJson.parseObjectOrNull(raw) ?: return emptyMap()
            val result = linkedMapOf<String, LocalModelAccuracyState>()
            for ((key, rawVal) in obj) {
                val inner = rawVal as? Map<*, *> ?: continue
                val eval = (inner["evaluatedCount"] as? Number)?.toInt()
                    ?: inner["evaluatedCount"]?.toString()?.toIntOrNull() ?: 0
                val correct = (inner["correctCount"] as? Number)?.toInt()
                    ?: inner["correctCount"]?.toString()?.toIntOrNull() ?: 0
                val streak = (inner["currentStreak"] as? Number)?.toInt()
                    ?: inner["currentStreak"]?.toString()?.toIntOrNull() ?: 0
                val best = (inner["bestStreak"] as? Number)?.toInt()
                    ?: inner["bestStreak"]?.toString()?.toIntOrNull() ?: 0
                result[key] = LocalModelAccuracyState(
                    evaluatedCount = eval.coerceAtLeast(0),
                    correctCount = correct.coerceAtLeast(0),
                    currentStreak = streak.coerceAtLeast(0),
                    bestStreak = best.coerceAtLeast(0)
                )
            }
            return result
        }
    }
}
