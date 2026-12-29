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
    val modelStatsJson: String = "",
    val step3CalibrationJson: String = ""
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
        modelStats = parseModelStatsJson(modelStatsJson),
        step3Calibration = parseStep3CalibrationJson(step3CalibrationJson)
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
            modelStatsJson = encodeModelStatsJson(state.modelStats),
            step3CalibrationJson = encodeStep3CalibrationJson(state.step3Calibration)
        )

        internal fun encodeStep3CalibrationJson(
            cal: com.chamet.autologger.domain.model.Step3CalibrationState
        ): String {
            val map = linkedMapOf<String, Any?>(
                "speedWeight" to cal.speedWeight,
                "oddsWeight" to cal.oddsWeight,
                "momentumWeight" to cal.momentumWeight,
                "evaluatedRounds" to cal.evaluatedRounds,
                "highConfidenceEvaluated" to cal.highConfidenceEvaluated,
                "highConfidenceHits" to cal.highConfidenceHits,
                "upsetAlertCount" to cal.upsetAlertCount,
                "upsetHits" to cal.upsetHits,
                "skipCount" to cal.skipCount,
                "hiddenTrackEvaluated" to cal.hiddenTrackEvaluated,
                "hiddenTrackHits" to cal.hiddenTrackHits,
                "transitionStateJson" to cal.transitionStateJson
            )
            return MiniJson.stringify(map)
        }

        internal fun parseStep3CalibrationJson(
            raw: String?
        ): com.chamet.autologger.domain.model.Step3CalibrationState {
            if (raw.isNullOrBlank()) return com.chamet.autologger.domain.model.Step3CalibrationState()
            val obj = MiniJson.parseObjectOrNull(raw)
                ?: return com.chamet.autologger.domain.model.Step3CalibrationState()
            fun numD(key: String, def: Double): Double =
                (obj[key] as? Number)?.toDouble() ?: obj[key]?.toString()?.toDoubleOrNull() ?: def
            fun numI(key: String, def: Int): Int =
                (obj[key] as? Number)?.toInt() ?: obj[key]?.toString()?.toIntOrNull() ?: def
            return com.chamet.autologger.domain.model.Step3CalibrationState(
                speedWeight = numD("speedWeight", 55.0).coerceAtLeast(5.0),
                oddsWeight = numD("oddsWeight", 30.0).coerceAtLeast(5.0),
                momentumWeight = numD("momentumWeight", 15.0).coerceAtLeast(5.0),
                evaluatedRounds = numI("evaluatedRounds", 0).coerceAtLeast(0),
                highConfidenceEvaluated = numI("highConfidenceEvaluated", 0).coerceAtLeast(0),
                highConfidenceHits = numI("highConfidenceHits", 0).coerceAtLeast(0),
                upsetAlertCount = numI("upsetAlertCount", 0).coerceAtLeast(0),
                upsetHits = numI("upsetHits", 0).coerceAtLeast(0),
                skipCount = numI("skipCount", 0).coerceAtLeast(0),
                hiddenTrackEvaluated = numI("hiddenTrackEvaluated", 0).coerceAtLeast(0),
                hiddenTrackHits = numI("hiddenTrackHits", 0).coerceAtLeast(0),
                transitionStateJson = obj["transitionStateJson"]?.toString().orEmpty()
            )
        }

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
