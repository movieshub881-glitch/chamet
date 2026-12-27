package com.chamet.autologger.ocr

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FrameStatus {
    NO_RACE_DETECTED,
    LIVE_PREDICTION_READY,
    ROUND_LOGGED,
    ALREADY_LOGGED_DUPLICATE,
    WAITING_FOR_MISSING_FIELDS
}

data class SessionFrameUpdate(
    val status: FrameStatus,
    val statusMessage: String,
    val activeTrack: TrackType?,
    val activeSlot: Int?,
    val activeLineup: List<VehicleType>,
    val detectedWinner: VehicleType?,
    val prediction: AiPredictionResult?,
    val loggedRound: RaceRound?
)

class RaceSessionTracker(
    private val aiEngine: AiScoringEngine = AiScoringEngine()
) {
    private var activeTrack: TrackType? = null
    private var activeSlot: Int? = null
    private var activeLineup: List<VehicleType> = emptyList()
    private var lastPrediction: AiPredictionResult? = null
    private var lastLoggedSignature: String? = null
    private var lastLoggedAtMillis: Long = 0L

    fun processFrame(
        frame: ParsedOcrFrame,
        history: List<RaceRound>,
        isAutoCapture: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): SessionFrameUpdate {
        val incomingTrack = frame.trackType
        val incomingSlot = frame.trackSlot
        val incomingVehicles = frame.vehicles
        val incomingWinner = frame.winner

        // Reset round-logged lock when a genuinely new race lineup or track/slot appears without a winner
        if (incomingWinner == null) {
            val lineupChanged = incomingVehicles.size == 3 &&
                activeLineup.size == 3 &&
                incomingVehicles.toSet() != activeLineup.toSet()
            val trackChanged = incomingTrack != null && activeTrack != null && incomingTrack != activeTrack
            val slotChanged = incomingSlot != null && activeSlot != null && incomingSlot != activeSlot
            if (lineupChanged || trackChanged || slotChanged) {
                lastLoggedSignature = null
            }
        }

        if (incomingTrack != null) {
            activeTrack = incomingTrack
        }
        if (incomingSlot != null && incomingSlot in 1..3) {
            activeSlot = incomingSlot
        }
        if (incomingVehicles.size == 3) {
            activeLineup = incomingVehicles
        } else if (incomingVehicles.isNotEmpty() && activeLineup.size < 3) {
            val merged = (activeLineup + incomingVehicles).distinct().take(3)
            activeLineup = merged
        }

        // If winner was seen and lineup has 2 cars + winner missing from it, merge winner into lineup
        if (incomingWinner != null && activeLineup.size == 2 && incomingWinner !in activeLineup) {
            activeLineup = activeLineup + incomingWinner
        }

        val track = activeTrack
        val slot = activeSlot
        val lineup = activeLineup

        val prediction = if (track != null && lineup.size == 3) {
            aiEngine.predict(
                trackType = track,
                trackSlot = slot ?: 1,
                candidates = lineup,
                history = history
            ).also { lastPrediction = it }
        } else {
            null
        }

        if (incomingWinner == null) {
            return when {
                prediction != null -> SessionFrameUpdate(
                    status = FrameStatus.LIVE_PREDICTION_READY,
                    statusMessage = "AI Ready • ${track!!.name}-${slot ?: "?"}",
                    activeTrack = track,
                    activeSlot = slot,
                    activeLineup = lineup,
                    detectedWinner = null,
                    prediction = prediction,
                    loggedRound = null
                )
                track != null || lineup.isNotEmpty() -> SessionFrameUpdate(
                    status = FrameStatus.WAITING_FOR_MISSING_FIELDS,
                    statusMessage = buildMissingHint(track, slot, lineup, null),
                    activeTrack = track,
                    activeSlot = slot,
                    activeLineup = lineup,
                    detectedWinner = null,
                    prediction = null,
                    loggedRound = null
                )
                else -> SessionFrameUpdate(
                    status = FrameStatus.NO_RACE_DETECTED,
                    statusMessage = "No race screen detected",
                    activeTrack = null,
                    activeSlot = null,
                    activeLineup = emptyList(),
                    detectedWinner = null,
                    prediction = null,
                    loggedRound = null
                )
            }
        }

        // Winner detected: check if we have complete Track + Slot + 3 Vehicles
        if (track == null || slot == null || slot !in 1..3 || lineup.size != 3) {
            return SessionFrameUpdate(
                status = FrameStatus.WAITING_FOR_MISSING_FIELDS,
                statusMessage = buildMissingHint(track, slot, lineup, incomingWinner),
                activeTrack = track,
                activeSlot = slot,
                activeLineup = lineup,
                detectedWinner = incomingWinner,
                prediction = prediction,
                loggedRound = null
            )
        }

        val signature = "${track.name}-$slot-${lineup.joinToString(",") { it.name }}-${incomingWinner.name}"
        val withinCooldown = (nowMillis - lastLoggedAtMillis) < AUTO_DEDUP_COOLDOWN_MS
        if (signature == lastLoggedSignature && (isAutoCapture || withinCooldown)) {
            return SessionFrameUpdate(
                status = FrameStatus.ALREADY_LOGGED_DUPLICATE,
                statusMessage = "Winner ${incomingWinner.name} already logged",
                activeTrack = track,
                activeSlot = slot,
                activeLineup = lineup,
                detectedWinner = incomingWinner,
                prediction = prediction,
                loggedRound = null
            )
        }

        val formattedTime = formatTimestamp(nowMillis)
        val topPick = prediction?.topPick
        val newRound = RaceRound(
            timestampMillis = nowMillis,
            formattedTimestamp = formattedTime,
            trackType = track,
            trackSlot = slot,
            vehicle1 = lineup[0],
            vehicle2 = lineup[1],
            vehicle3 = lineup[2],
            winner = incomingWinner,
            predictedWinner = topPick?.vehicle,
            predictedWinPercent = topPick?.winProbabilityPercent
        )

        lastLoggedSignature = signature
        lastLoggedAtMillis = nowMillis

        return SessionFrameUpdate(
            status = FrameStatus.ROUND_LOGGED,
            statusMessage = "Logged ${track.name}-$slot • Winner: ${incomingWinner.name}",
            activeTrack = track,
            activeSlot = slot,
            activeLineup = lineup,
            detectedWinner = incomingWinner,
            prediction = prediction,
            loggedRound = newRound
        )
    }

    fun reset() {
        activeTrack = null
        activeSlot = null
        activeLineup = emptyList()
        lastPrediction = null
        lastLoggedSignature = null
        lastLoggedAtMillis = 0L
    }

    private fun buildMissingHint(
        track: TrackType?,
        slot: Int?,
        lineup: List<VehicleType>,
        winner: VehicleType?
    ): String {
        val missing = mutableListOf<String>()
        if (track == null) missing.add("Track")
        if (slot == null) missing.add("Slot")
        if (lineup.size < 3) missing.add("Cars(${lineup.size}/3)")
        val prefix = if (winner != null) "Win:${winner.name} • " else ""
        return "${prefix}Need: ${missing.joinToString(", ")}"
    }

    companion object {
        private const val AUTO_DEDUP_COOLDOWN_MS = 15_000L

        fun formatTimestamp(millis: Long): String {
            val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            return formatter.format(Date(millis))
        }
    }
}
