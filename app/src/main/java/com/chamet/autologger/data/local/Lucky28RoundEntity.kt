package com.chamet.autologger.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.chamet.autologger.domain.model.Lucky28Round

@Entity(
    tableName = "lucky28_rounds",
    indices = [
        Index(value = ["timestampMillis"]),
        Index(value = ["winnerSum"])
    ]
)
data class Lucky28RoundEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val timestampMillis: Long,
    val formattedTimestamp: String,
    val digit1: Int? = null,
    val digit2: Int? = null,
    val digit3: Int? = null,
    val winnerSum: Int,
    val sideTag: String,
    val parityTag: String,
    val poolDiamonds: Long? = null,
    val playerCount: Int? = null,
    val redExcludedJson: String = "",
    val predictedTop8Json: String = "",
    val predictedDetails: String = "",
    val hitMissStatus: String = "N/A",
    val wasWinnerInRedList: Boolean = false
) {
    fun toDomain(): Lucky28Round = Lucky28Round(
        id = id,
        timestampMillis = timestampMillis,
        formattedTimestamp = formattedTimestamp,
        digit1 = digit1,
        digit2 = digit2,
        digit3 = digit3,
        winnerSum = winnerSum,
        sideTag = sideTag,
        parityTag = parityTag,
        poolDiamonds = poolDiamonds,
        playerCount = playerCount,
        redExcludedNumbers = parseIntList(redExcludedJson),
        predictedTop8 = parseIntList(predictedTop8Json),
        predictedDetails = predictedDetails,
        hitMissStatus = hitMissStatus,
        wasWinnerInRedList = wasWinnerInRedList
    )

    companion object {
        fun fromDomain(round: Lucky28Round): Lucky28RoundEntity = Lucky28RoundEntity(
            id = round.id,
            timestampMillis = round.timestampMillis,
            formattedTimestamp = round.formattedTimestamp,
            digit1 = round.digit1,
            digit2 = round.digit2,
            digit3 = round.digit3,
            winnerSum = round.winnerSum,
            sideTag = round.sideTag,
            parityTag = round.parityTag,
            poolDiamonds = round.poolDiamonds,
            playerCount = round.playerCount,
            redExcludedJson = encodeIntList(round.redExcludedNumbers),
            predictedTop8Json = encodeIntList(round.predictedTop8),
            predictedDetails = round.predictedDetails,
            hitMissStatus = round.hitMissStatus,
            wasWinnerInRedList = round.wasWinnerInRedList
        )

        internal fun encodeIntList(nums: List<Int>): String {
            if (nums.isEmpty()) return ""
            return MiniJson.stringify(nums)
        }

        internal fun parseIntList(raw: String?): List<Int> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val list = MiniJson.parse(raw) as? List<*> ?: return emptyList()
                list.mapNotNull { (it as? Number)?.toInt() ?: it?.toString()?.toIntOrNull() }
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }
}
