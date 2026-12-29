package com.chamet.autologger.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.SeekBar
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
import com.chamet.autologger.ocr.TrackBarAnalyzer
import com.chamet.autologger.ocr.TrackBarCalibration
import com.chamet.autologger.ocr.TrackBarSegmentType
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

    private val trackBarAnalyzer = TrackBarAnalyzer()
    private val calibrationStore by lazy { TrackBarAnalyzer.CalibrationStore(requireContext()) }
    private var calibrationImageUri: Uri? = null
    private var calibrationStripBitmap: Bitmap? = null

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

    private val calibrationImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            calibrationImageUri = uri
            renderCalibrationStripPreview()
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
        setupTrackBarCalibration()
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
        _binding?.imgTrackBarPreview?.setImageDrawable(null)
        calibrationStripBitmap?.let { if (!it.isRecycled) it.recycle() }
        calibrationStripBitmap = null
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
                                append("11-AI Judge: ${council.consensus.consensusBadge} (${council.totalElapsedMs}ms)\n")
                                append("${council.consensus.summaryLine}\n")
                                val seatLine = council.models.joinToString(" | ") { m ->
                                    "${m.modelId.shortCode}:${m.topPick.name.take(3)}"
                                }
                                append("Models: $seatLine\n")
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTrackBarCalibration() {
        val ctx = requireContext()
        val trackLabels = TrackType.entries.map { TrackBarSegmentType.fromTrackType(it).displayName }
        binding.spinnerCalibrationTrack.adapter =
            ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, trackLabels)

        val enabled = calibrationStore.isEnabled()
        val cal = calibrationStore.load()
        binding.switchCalibrateTrackBar.isChecked = enabled
        binding.layoutTrackBarCalibration.visibility = if (enabled) View.VISIBLE else View.GONE

        val topPct = (cal.topYFraction * 100f).toInt().coerceIn(0, 40)
        val bottomPct = (cal.bottomYFraction * 100f).toInt().coerceIn(topPct + 1, 50)
        binding.seekCalibrationTopY.progress = topPct
        binding.seekCalibrationBottomY.progress = bottomPct
        binding.txtCalibrationTopY.text = "Top Y: $topPct%"
        binding.txtCalibrationBottomY.text = "Bottom Y: $bottomPct%"
        updateCalibrationStatusText(cal)

        binding.switchCalibrateTrackBar.setOnCheckedChangeListener { _, isChecked ->
            calibrationStore.setEnabled(isChecked)
            binding.layoutTrackBarCalibration.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        val boundsListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                var t = binding.seekCalibrationTopY.progress
                var b = binding.seekCalibrationBottomY.progress
                if (b <= t) {
                    if (seekBar === binding.seekCalibrationTopY) {
                        b = (t + 1).coerceAtMost(binding.seekCalibrationBottomY.max)
                        binding.seekCalibrationBottomY.progress = b
                    } else {
                        t = (b - 1).coerceAtLeast(0)
                        binding.seekCalibrationTopY.progress = t
                    }
                }
                binding.txtCalibrationTopY.text = "Top Y: $t%"
                binding.txtCalibrationBottomY.text = "Bottom Y: $b%"
                calibrationStore.saveBounds(t / 100f, b / 100f)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (calibrationImageUri != null) {
                    renderCalibrationStripPreview()
                }
            }
        }
        binding.seekCalibrationTopY.setOnSeekBarChangeListener(boundsListener)
        binding.seekCalibrationBottomY.setOnSeekBarChangeListener(boundsListener)

        binding.btnPickCalibrationImage.setOnClickListener {
            calibrationImageLauncher.launch("image/*")
        }

        binding.imgTrackBarPreview.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val strip = calibrationStripBitmap
                if (strip != null && !strip.isRecycled && v.width > 0 && v.height > 0) {
                    val normX = (event.x / v.width.toFloat()).coerceIn(0f, 1f)
                    val normY = (event.y / v.height.toFloat()).coerceIn(0f, 1f)
                    val track = TrackType.entries[binding.spinnerCalibrationTrack.selectedItemPosition]
                    val sig = trackBarAnalyzer.sampleSignatureFromStripBitmap(strip, track, normX, normY)
                    if (sig != null) {
                        calibrationStore.saveSignature(sig)
                        updateCalibrationStatusText(calibrationStore.load(), lastSaved = sig.toDisplayString())
                    }
                }
            }
            true
        }

        binding.btnResetCalibration.setOnClickListener {
            calibrationStore.reset()
            val resetCal = calibrationStore.load()
            val rTop = (resetCal.topYFraction * 100f).toInt()
            val rBottom = (resetCal.bottomYFraction * 100f).toInt()
            binding.seekCalibrationTopY.progress = rTop
            binding.seekCalibrationBottomY.progress = rBottom
            binding.txtCalibrationTopY.text = "Top Y: $rTop%"
            binding.txtCalibrationBottomY.text = "Bottom Y: $rBottom%"
            if (calibrationImageUri != null) {
                renderCalibrationStripPreview()
            }
            updateCalibrationStatusText(resetCal, lastSaved = "Calibration reset to defaults.")
        }
    }

    private fun renderCalibrationStripPreview() {
        val uri = calibrationImageUri ?: return
        val cal = calibrationStore.load()
        viewLifecycleOwner.lifecycleScope.launch {
            val cropped = withContext(Dispatchers.IO) {
                val full = try {
                    requireContext().contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                } catch (_: Exception) {
                    null
                } ?: return@withContext null

                try {
                    val left = (full.width * cal.leftXFraction).toInt().coerceIn(0, full.width - 1)
                    val right = (full.width * cal.rightXFraction).toInt().coerceIn(left + 1, full.width)
                    val top = (full.height * cal.topYFraction).toInt().coerceIn(0, full.height - 1)
                    val bottom = (full.height * cal.bottomYFraction).toInt().coerceIn(top + 1, full.height)
                    Bitmap.createBitmap(full, left, top, right - left, bottom - top)
                } finally {
                    if (!full.isRecycled) full.recycle()
                }
            }

            if (_binding == null) {
                cropped?.let { if (!it.isRecycled) it.recycle() }
                return@launch
            }

            if (cropped == null) {
                binding.txtCalibrationStatus.text = "Could not load selected screenshot."
                return@launch
            }

            binding.imgTrackBarPreview.setImageDrawable(null)
            calibrationStripBitmap?.let { if (!it.isRecycled) it.recycle() }
            calibrationStripBitmap = cropped
            binding.imgTrackBarPreview.setImageBitmap(cropped)
            binding.imgTrackBarPreview.visibility = View.VISIBLE
            updateCalibrationStatusText(cal, lastSaved = "Loaded strip. Tap any track segment to save.")
        }
    }

    private fun updateCalibrationStatusText(cal: TrackBarCalibration, lastSaved: String? = null) {
        val savedList = if (cal.signatures.isEmpty()) {
            "Saved: none (using built-in HSV + texture profiles)"
        } else {
            cal.signatures.values.joinToString("\n") { it.toDisplayString() }
        }
        binding.txtCalibrationStatus.text = if (lastSaved != null) {
            "$lastSaved\n$savedList"
        } else {
            "Pick a screenshot and tap a track segment to save its RGB/HSV signature.\n$savedList"
        }
    }
}
