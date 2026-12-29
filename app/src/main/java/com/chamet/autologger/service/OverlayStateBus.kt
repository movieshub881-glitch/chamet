package com.chamet.autologger.service

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.council.CouncilAnalysisSnapshot
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.FrameStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class OverlayServiceState(
    val isServiceRunning: Boolean = false,
    val hasMediaProjection: Boolean = false,
    val isAutoCaptureEnabled: Boolean = false,
    val isDebugOcrEnabled: Boolean = false,
    val isScanning: Boolean = false,
    val status: FrameStatus = FrameStatus.NO_RACE_DETECTED,
    val statusMessage: String = "Overlay stopped",
    val activeTrack: TrackType? = null,
    val activeSlot: Int? = null,
    val activeLineup: List<VehicleType> = emptyList(),
    val detectedWinner: VehicleType? = null,
    val ocrConfidencePercent: Int = 0,
    val consensusInfo: String = "T:0/2 S:0/2 C:0/2",
    val rawOcrDebugText: String = "",
    val cleanedOcrDebugText: String = "",
    val prediction: AiPredictionResult? = null,
    val councilSnapshot: CouncilAnalysisSnapshot? = null,
    val brainState: AiBrainState = AiBrainState(),
    val lastCaptureTimeFormatted: String? = null,
    val activeProviderBadge: String = "11-AI Council",
    val activeModelId: String = "Stacking Judge",
    val visionInsightText: String = "",
    val trackMixFormatted: String = "",
    val hiddenTrackSummary: String = "",
    val speedSignal: String = "",
    val speedStatusPill: String = "",
    val isSkipSignal: Boolean = false,
    val oddsByVehicle: Map<VehicleType, Double> = emptyMap(),
    val speedCarProbabilities: Map<VehicleType, Double> = emptyMap(),
    val speedScores: Map<VehicleType, Double> = emptyMap(),
    val hiddenTrackPrediction: com.chamet.autologger.ai.HiddenTrackPredictionResult? = null,
    val calibratedPrediction: com.chamet.autologger.ai.CalibratedPredictionResult? = null
)

object OverlayStateBus {
    private val _state = MutableStateFlow(OverlayServiceState())
    val state: StateFlow<OverlayServiceState> = _state.asStateFlow()

    fun update(transform: (OverlayServiceState) -> OverlayServiceState) {
        _state.value = transform(_state.value)
    }

    fun reset() {
        _state.value = OverlayServiceState()
    }
}
