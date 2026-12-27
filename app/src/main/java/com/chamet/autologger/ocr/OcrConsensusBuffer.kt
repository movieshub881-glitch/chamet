package com.chamet.autologger.ocr

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType

data class ConsensusSnapshot(
    val confirmedTrack: TrackType?,
    val confirmedSlot: Int?,
    val confirmedLineup: List<VehicleType>,
    val trackVotes: Int,
    val slotVotes: Int,
    val lineupVotes: Int,
    val requiredVotes: Int
) {
    val isTrackConfirmed: Boolean get() = confirmedTrack != null && trackVotes >= requiredVotes
    val isSlotConfirmed: Boolean get() = confirmedSlot != null && slotVotes >= requiredVotes
    val isLineupConfirmed: Boolean get() = confirmedLineup.size == 3 && lineupVotes >= requiredVotes

    val confidencePercent: Int
        get() {
            var score = 0
            if (isTrackConfirmed) score += 35
            else if (trackVotes > 0) score += 15
            if (isSlotConfirmed) score += 25
            else if (slotVotes > 0) score += 10
            if (isLineupConfirmed) score += 40
            else if (lineupVotes > 0) score += 15
            return score.coerceIn(0, 100)
        }
}

/**
 * Multi-frame voting / debouncing buffer requiring readings to match across at least
 * [requiredConsecutiveFrames] frames before promoting candidate Track, Slot, or 3-car Lineup.
 */
class OcrConsensusBuffer(
    private val requiredConsecutiveFrames: Int = 2
) {
    private var candidateTrack: TrackType? = null
    private var trackStreak: Int = 0
    private var confirmedTrack: TrackType? = null

    private var candidateSlot: Int? = null
    private var slotStreak: Int = 0
    private var confirmedSlot: Int? = null

    private var candidateLineup: List<VehicleType> = emptyList()
    private var lineupStreak: Int = 0
    private var confirmedLineup: List<VehicleType> = emptyList()

    fun getPendingTrack(): TrackType? = candidateTrack
    fun getPendingSlot(): Int? = candidateSlot
    fun getPendingLineup(): List<VehicleType> = candidateLineup

    fun submit(frame: ParsedOcrFrame, bypassDebounce: Boolean = false): ConsensusSnapshot {
        val threshold = if (bypassDebounce) 1 else requiredConsecutiveFrames

        val incomingTrack = frame.trackType
        if (incomingTrack != null) {
            if (incomingTrack == candidateTrack) {
                trackStreak++
            } else {
                candidateTrack = incomingTrack
                trackStreak = 1
            }
            if (trackStreak >= threshold) {
                confirmedTrack = incomingTrack
            }
        }

        val incomingSlot = frame.trackSlot?.takeIf { it in 1..3 }
        if (incomingSlot != null) {
            if (incomingSlot == candidateSlot) {
                slotStreak++
            } else {
                candidateSlot = incomingSlot
                slotStreak = 1
            }
            if (slotStreak >= threshold) {
                confirmedSlot = incomingSlot
            }
        }

        val incomingLineup = frame.vehicles
        if (incomingLineup.size == 3) {
            if (incomingLineup == candidateLineup) {
                lineupStreak++
            } else {
                candidateLineup = incomingLineup
                lineupStreak = 1
            }
            if (lineupStreak >= threshold) {
                confirmedLineup = incomingLineup
            }
        }

        return ConsensusSnapshot(
            confirmedTrack = confirmedTrack,
            confirmedSlot = confirmedSlot,
            confirmedLineup = confirmedLineup,
            trackVotes = trackStreak,
            slotVotes = slotStreak,
            lineupVotes = lineupStreak,
            requiredVotes = requiredConsecutiveFrames
        )
    }

    fun applyManualOverride(
        track: TrackType? = null,
        slot: Int? = null,
        lineup: List<VehicleType>? = null
    ): ConsensusSnapshot {
        if (track != null) {
            candidateTrack = track
            trackStreak = requiredConsecutiveFrames
            confirmedTrack = track
        }
        if (slot != null && slot in 1..3) {
            candidateSlot = slot
            slotStreak = requiredConsecutiveFrames
            confirmedSlot = slot
        }
        if (lineup != null && lineup.size == 3) {
            candidateLineup = lineup
            lineupStreak = requiredConsecutiveFrames
            confirmedLineup = lineup
        }
        return ConsensusSnapshot(
            confirmedTrack = confirmedTrack,
            confirmedSlot = confirmedSlot,
            confirmedLineup = confirmedLineup,
            trackVotes = trackStreak,
            slotVotes = slotStreak,
            lineupVotes = lineupStreak,
            requiredVotes = requiredConsecutiveFrames
        )
    }

    fun reset() {
        candidateTrack = null
        trackStreak = 0
        confirmedTrack = null

        candidateSlot = null
        slotStreak = 0
        confirmedSlot = null

        candidateLineup = emptyList()
        lineupStreak = 0
        confirmedLineup = emptyList()
    }
}
