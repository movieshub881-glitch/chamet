package com.chamet.autologger.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.databinding.FragmentDashboardBinding
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.service.OverlayCaptureService
import com.chamet.autologger.service.OverlayStateBus
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class DashboardFragment : Fragment() {

    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!

    private val app: ChametAutoLoggerApp
        get() = requireActivity().application as ChametAutoLoggerApp

    private var isUpdatingSwitches = false
    private var pendingProjectionRequestAfterNotification = false

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionLabels()
        if (Settings.canDrawOverlays(requireContext())) {
            Snackbar.make(binding.root, "Overlay permission granted", Snackbar.LENGTH_SHORT).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updatePermissionLabels()
        if (pendingProjectionRequestAfterNotification) {
            pendingProjectionRequestAfterNotification = false
            launchMediaProjectionConsent()
        }
    }

    private val projectionConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            OverlayCaptureService.startWithProjection(
                context = requireContext(),
                resultCode = result.resultCode,
                data = data,
                triggerImmediateCapture = false
            )
        } else {
            Snackbar.make(
                binding.root,
                R.string.projection_permission_denied,
                Snackbar.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupControls()
        setupAiSandbox()
        observeOverlayState()
        observeBrainState()
        updatePermissionLabels()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionLabels()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun setupControls() {
        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${requireContext().packageName}")
            )
            overlayPermissionLauncher.launch(intent)
        }

        binding.btnToggleOverlay.setOnClickListener {
            val state = OverlayStateBus.state.value
            if (state.isServiceRunning) {
                OverlayCaptureService.stop(requireContext())
            } else {
                startOverlayFlow()
            }
        }

        binding.btnCaptureNow.setOnClickListener {
            val state = OverlayStateBus.state.value
            if (!state.isServiceRunning) {
                startOverlayFlow()
            } else {
                OverlayCaptureService.triggerCaptureNow(requireContext())
            }
        }

        binding.switchAutoCapture.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitches) return@setOnCheckedChangeListener
            val state = OverlayStateBus.state.value
            app.preferences.autoCaptureEnabled = isChecked
            if (state.isServiceRunning) {
                OverlayCaptureService.setAutoCapture(requireContext(), isChecked)
            } else if (isChecked) {
                startOverlayFlow()
            }
        }

        binding.switchDebugOcr.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitches) return@setOnCheckedChangeListener
            app.preferences.debugOcrOverlayEnabled = isChecked
            if (OverlayStateBus.state.value.isServiceRunning) {
                OverlayCaptureService.setDebugOcr(requireContext(), isChecked)
            }
        }

        binding.switchContrastPreprocess.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitches) return@setOnCheckedChangeListener
            app.preferences.contrastEnhancementEnabled = isChecked
        }

        binding.btnDashboardOpenCouncil.setOnClickListener {
            (activity as? MainActivity)?.openTab(R.id.nav_council)
        }
    }

    private fun startOverlayFlow() {
        if (!Settings.canDrawOverlays(requireContext())) {
            Snackbar.make(
                binding.root,
                "Please allow 'Display over other apps' first",
                Snackbar.LENGTH_SHORT
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${requireContext().packageName}")
            )
            overlayPermissionLauncher.launch(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingProjectionRequestAfterNotification = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        launchMediaProjectionConsent()
    }

    private fun launchMediaProjectionConsent() {
        val manager = requireContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as MediaProjectionManager
        projectionConsentLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun updatePermissionLabels() {
        val hasOverlay = Settings.canDrawOverlays(requireContext())
        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        binding.btnGrantOverlay.visibility = if (hasOverlay) View.GONE else View.VISIBLE
        binding.txtPermissionsStatus.text = buildString {
            append("Overlay (SYSTEM_ALERT_WINDOW): ")
            append(if (hasOverlay) "GRANTED" else "REQUIRED")
            append("\nNotifications: ")
            append(if (hasNotif) "GRANTED" else "OPTIONAL / PROMPTED")
        }
    }

    private fun observeBrainState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.repository.observeAiBrainState().collect { brain ->
                    binding.txtDashboardBrainStats.text = String.format(
                        Locale.US,
                        "AI Accuracy: %.1f%% (%d/%d)  |  Streak: %d",
                        brain.accuracyPercent,
                        brain.correctCount,
                        brain.evaluatedCount,
                        brain.currentStreak
                    )
                    binding.txtSandboxWeightsSubtitle.text =
                        "Learned Weights: ${brain.toWeightsSummary()}"
                }
            }
        }
    }

    private fun observeOverlayState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                OverlayStateBus.state.collect { state ->
                    binding.txtServiceStatus.text = buildString {
                        append("Service: ")
                        append(if (state.isServiceRunning) "RUNNING" else "STOPPED")
                        if (state.hasMediaProjection) append(" • Capture Active")
                        if (state.isAutoCaptureEnabled) append(" • Auto 3s ON")
                    }

                    binding.btnToggleOverlay.text = if (state.isServiceRunning) {
                        getString(R.string.btn_stop_overlay)
                    } else {
                        getString(R.string.btn_start_overlay)
                    }

                    binding.btnCaptureNow.isEnabled = state.isServiceRunning

                    isUpdatingSwitches = true
                    binding.switchAutoCapture.isChecked = if (state.isServiceRunning) {
                        state.isAutoCaptureEnabled
                    } else {
                        app.preferences.autoCaptureEnabled
                    }
                    binding.switchDebugOcr.isChecked = if (state.isServiceRunning) {
                        state.isDebugOcrEnabled
                    } else {
                        app.preferences.debugOcrOverlayEnabled
                    }
                    binding.switchContrastPreprocess.isChecked =
                        app.preferences.contrastEnhancementEnabled
                    isUpdatingSwitches = false

                    val trackSlotStr = if (state.activeTrack != null) {
                        "${state.activeTrack.name} Slot ${state.activeSlot ?: "?"}"
                    } else {
                        "--"
                    }
                    val carsStr = if (state.activeLineup.isNotEmpty()) {
                        state.activeLineup.joinToString(", ") { it.name }
                    } else {
                        "--"
                    }
                    val winnerStr = state.detectedWinner?.name ?: "--"
                    binding.txtLiveRaceMeta.text = buildString {
                        append("Status: ${state.statusMessage}\n")
                        append("OCR Confidence: ${state.ocrConfidencePercent}% (${state.consensusInfo})\n")
                        append("Track: $trackSlotStr  |  Cars: $carsStr\n")
                        append("Winner: $winnerStr")
                        state.lastCaptureTimeFormatted?.let { append("  |  Scan: $it") }
                    }

                    val pred = state.prediction
                    val council = state.councilSnapshot
                    if (pred != null) {
                        binding.txtLivePredictionSummary.text = buildString {
                            if (council != null) {
                                append("Council Consensus: ${council.consensus.consensusBadge}\n")
                                append("${council.consensus.summaryLine}\n")
                                val seatLine = council.members
                                    .filter {
                                        it.status != com.chamet.autologger.ai.council.CouncilMemberStatus.DISABLED &&
                                            it.status != com.chamet.autologger.ai.council.CouncilMemberStatus.UNCONFIGURED
                                    }
                                    .joinToString(" | ") { m ->
                                        when (m.status) {
                                            com.chamet.autologger.ai.council.CouncilMemberStatus.ACTIVE ->
                                                "${m.provider.shortCode}:${m.topPick?.name ?: "--"}"
                                            com.chamet.autologger.ai.council.CouncilMemberStatus.THINKING ->
                                                "${m.provider.shortCode}:..."
                                            else -> "${m.provider.shortCode}:Off"
                                        }
                                    }
                                if (seatLine.isNotBlank()) {
                                    append("AIs: $seatLine\n")
                                }
                            } else {
                                val engineLabel = if (pred.providerModel.isNotBlank()) {
                                    "${pred.providerName} (${pred.providerModel})"
                                } else {
                                    state.activeProviderBadge
                                }
                                append("Engine: $engineLabel | AI Confidence: ${pred.confidenceLabel} (${pred.totalHistoryCount} rounds)\n")
                                if (pred.visionReason.isNotBlank()) {
                                    append("Verdict: ${pred.visionReason}\n")
                                }
                            }
                            pred.predictions.forEachIndexed { idx, p ->
                                append(
                                    String.format(
                                        Locale.US,
                                        "#%d %s: %.1f%% (%s)\n",
                                        idx + 1,
                                        p.vehicle.name,
                                        p.winProbabilityPercent,
                                        p.reasonTag
                                    )
                                )
                            }
                        }.trim()
                    } else {
                        binding.txtLivePredictionSummary.text =
                            "AI Prediction will appear here when a track and 3 vehicles are detected."
                    }
                }
            }
        }
    }

    private fun setupAiSandbox() {
        val tracks = TrackType.entries.map { it.name }
        val slots = listOf("Slot 1", "Slot 2", "Slot 3")
        val vehicles = VehicleType.entries.map { it.name }

        val ctx = requireContext()
        binding.spinnerTrack.adapter =
            ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, tracks)
        binding.spinnerSlot.adapter =
            ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, slots)
        binding.spinnerCar1.adapter =
            ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, vehicles)
        binding.spinnerCar2.adapter =
            ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, vehicles)
        binding.spinnerCar3.adapter =
            ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, vehicles)

        binding.spinnerCar1.setSelection(VehicleType.SPORT.ordinal)
        binding.spinnerCar2.setSelection(VehicleType.SUPER.ordinal)
        binding.spinnerCar3.setSelection(VehicleType.MONSTER.ordinal)

        binding.btnRunAiSandbox.setOnClickListener {
            runSandboxPrediction()
        }
        runSandboxPrediction()
    }

    private fun runSandboxPrediction() {
        val track = TrackType.entries[binding.spinnerTrack.selectedItemPosition]
        val slot = binding.spinnerSlot.selectedItemPosition + 1
        val car1 = VehicleType.entries[binding.spinnerCar1.selectedItemPosition]
        val car2 = VehicleType.entries[binding.spinnerCar2.selectedItemPosition]
        val car3 = VehicleType.entries[binding.spinnerCar3.selectedItemPosition]

        val candidates = listOf(car1, car2, car3).distinct()
        if (candidates.size < 3) {
            binding.txtSandboxOutput.text = "Select 3 distinct vehicles to evaluate lineup."
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val history = withContext(Dispatchers.IO) {
                app.repository.getAllRoundsOnce()
            }
            val brain = withContext(Dispatchers.IO) {
                app.repository.getAiBrainStateOnce()
            }
            val result = withContext(Dispatchers.Default) {
                app.aiScoringEngine.predict(track, slot, candidates, history, brain)
            }
            binding.txtSandboxOutput.text = buildString {
                append("${track.name} Slot $slot • ${result.confidenceLabel} (${result.totalHistoryCount} logged)\n")
                result.predictions.forEachIndexed { idx, p ->
                    append(
                        String.format(
                            Locale.US,
                            "#%d %-8s %5.1f%% | %s\n",
                            idx + 1,
                            p.vehicle.name,
                            p.winProbabilityPercent,
                            p.reasonTag
                        )
                    )
                }
            }.trim()
        }
    }
}
