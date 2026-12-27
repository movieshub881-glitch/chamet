package com.chamet.autologger.service

import com.chamet.autologger.ai.AiPredictionResult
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
    val isScanning: Boolean = false,
    val status: FrameStatus = FrameStatus.NO_RACE_DETECTED,
    val statusMessage: String = "Overlay stopped",
    val activeTrack: TrackType? = null,
    val activeSlot: Int? = null,
    val activeLineup: List<VehicleType> = emptyList(),
    val detectedWinner: VehicleType? = null,
    val prediction: AiPredictionResult? = null,
    val lastCaptureTimeFormatted: String? = null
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
