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
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.databinding.FragmentDashboardBinding
import com.chamet.autologger.domain.model.AppGameMode
import com.chamet.autologger.domain.model.Lucky28FrameAnalysis
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.BitmapPreprocessor
import com.chamet.autologger.ocr.MlKitTextScanner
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
    private var l28Scanner: MlKitTextScanner? = null

    private var isUpdatingSwitches = false
    private var isUpdatingModeSpinner = false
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

    private val l28ScreenshotLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            analyzeLucky28StaticScreenshot(uri)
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
        l28Scanner = MlKitTextScanner()
        setupControls()
        setupTrackBarCalibration()
        setupAiSandbox()
        setupLucky28DashboardCard()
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
        l28Scanner?.close()
        l28Scanner = null
        _binding = null
        super.onDestroyView()
    }

    private fun setupControls() {
        val modes = AppGameMode.entries
        val modeLabels = modes.map { it.displayName }
        binding.spinnerGameMode.adapter =
            ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, modeLabels)
        isUpdatingModeSpinner = true
        binding.spinnerGameMode.setSelection(app.preferences.gameMode.ordinal)
        isUpdatingModeSpinner = false
        binding.spinnerGameMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                if (isUpdatingModeSpinner) return
                val selected = modes.getOrNull(position) ?: AppGameMode.AUTO
                app.preferences.gameMode = selected
                if (OverlayStateBus.state.value.isServiceRunning) {
                    OverlayCaptureService.setGameMode(requireContext(), selected)
                } else {
                    OverlayStateBus.update {
                        it.copy(
                            gameMode = selected,
                            resolvedActiveGameMode = if (selected == AppGameMode.LUCKY_28) AppGameMode.LUCKY_28 else AppGameMode.RACE
                        )
                    }
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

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
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.repository.observeLucky28BrainState().collect { l28 ->
                    binding.txtDashboardL28BrainStats.text = String.format(
                        Locale.US,
                        "Top-8 Hit: %.1f%% (%d/%d) | Top-1: %.1f%% | Streak: %d | Red Clean: %d",
                        l28.top8AccuracyPercent,
                        l28.top8HitCount,
                        l28.evaluatedCount,
                        l28.top1AccuracyPercent,
                        l28.currentStreak,
                        l28.redAvoidedSuccessCount
                    )
                    binding.txtDashboardL28Weights.text = l28.toWeightsSummary()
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
                        if (state.isAutoCaptureEnabled) {
                            append(if (state.resolvedActiveGameMode == AppGameMode.LUCKY_28) " • Auto 1.2s ON" else " • Auto 3s ON")
                        }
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

                    val expectedSpinnerIdx = state.gameMode.ordinal
                    if (binding.spinnerGameMode.selectedItemPosition != expectedSpinnerIdx) {
                        isUpdatingModeSpinner = true
                        binding.spinnerGameMode.setSelection(expectedSpinnerIdx)
                        isUpdatingModeSpinner = false
                    }

                    renderLucky28DashboardState(state)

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

    private fun renderLucky28DashboardState(state: com.chamet.autologger.service.OverlayServiceState) {
        val redNums = state.lucky28RoundRedNumbers
        binding.txtDashboardL28RedExcluded.text = if (redNums.isEmpty()) {
            "RED EXCLUDED (NEVER PREDICT): None yet"
        } else {
            "RED EXCLUDED (${redNums.size}): ${redNums.joinToString(", ")}"
        }

        val l28Pred = state.lucky28Prediction
        val logged = state.lucky28LastLoggedRound
        if (l28Pred != null && l28Pred.top8Predictions.isNotEmpty()) {
            binding.txtDashboardL28Top8Output.text = buildString {
                append("${l28Pred.summaryLine} (${l28Pred.confidenceLabel})\n")
                append("TOP 8: ${l28Pred.predictedNumbers.joinToString(", ")}\n")
                l28Pred.top8Predictions.forEachIndexed { idx, item ->
                    append(
                        String.format(
                            Locale.US,
                            "#%d [%2d] %5.1f%% (%s) • %s\n",
                            idx + 1,
                            item.number,
                            item.winProbabilityPercent,
                            item.tagLabel,
                            item.reasonTag
                        )
                    )
                }
                if (logged != null) {
                    append("LAST RESULT: ${logged.digitsEquation} -> ${logged.hitMissStatus}")
                }
            }.trim()
        } else if (logged != null) {
            binding.txtDashboardL28Top8Output.text =
                "RESULT LOGGED: ${logged.digitsEquation} (${logged.sideTag}/${logged.parityTag}) • ${logged.hitMissStatus}"
        } else {
            binding.txtDashboardL28Top8Output.text =
                "TOP 8 SAFE PREDICTIONS: Start overlay Auto 1.2s over Lucky 28 or pick a screenshot below."
        }
    }

    private fun setupLucky28DashboardCard() {
        binding.btnL28TestScreenshot.setOnClickListener {
            l28ScreenshotLauncher.launch("image/*")
        }

        binding.btnL28DashboardReset.setOnClickListener {
            synchronized(app.lucky28SessionTracker) {
                app.lucky28SessionTracker.resetRound()
            }
            OverlayStateBus.update {
                it.copy(
                    statusMessage = "L28 Round reset",
                    lucky28Prediction = null,
                    lucky28RoundRedNumbers = emptyList(),
                    lucky28LiveRedNumbers = emptyList(),
                    lucky28LastLoggedRound = null,
                    lucky28CapturedFramesInRound = 0
                )
            }
            Toast.makeText(requireContext(), "Lucky 28 round reset", Toast.LENGTH_SHORT).show()
        }

        binding.btnL28LogManual.setOnClickListener {
            val raw = binding.editL28ManualSum.text?.toString()?.trim().orEmpty()
            val sum = raw.toIntOrNull()
            if (sum == null || sum !in 0..27) {
                Toast.makeText(requireContext(), "Enter a valid winner number (0–27)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            viewLifecycleOwner.lifecycleScope.launch {
                val history = withContext(Dispatchers.IO) { app.repository.getLucky28RoundsOnce() }
                val brain = withContext(Dispatchers.IO) { app.repository.getLucky28BrainStateOnce() }
                val update = withContext(Dispatchers.Default) {
                    synchronized(app.lucky28SessionTracker) {
                        app.lucky28SessionTracker.logManualWinner(sum, history, brain)
                    }
                } ?: return@launch
                update.loggedRound?.let { round ->
                    withContext(Dispatchers.IO) { app.repository.insertLucky28Round(round) }
                }
                update.updatedBrainState?.let { updated ->
                    withContext(Dispatchers.IO) { app.repository.saveLucky28BrainState(updated) }
                }
                OverlayStateBus.update { prev ->
                    prev.copy(
                        resolvedActiveGameMode = AppGameMode.LUCKY_28,
                        statusMessage = update.statusMessage,
                        lucky28LastLoggedRound = update.loggedRound,
                        lucky28BrainState = update.updatedBrainState ?: prev.lucky28BrainState
                    )
                }
                binding.editL28ManualSum.text?.clear()
                Toast.makeText(requireContext(), update.statusMessage, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun analyzeLucky28StaticScreenshot(uri: Uri) {
        val scanner = l28Scanner ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val rawBitmap = withContext(Dispatchers.IO) {
                try {
                    requireContext().contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                } catch (_: Throwable) {
                    null
                }
            }
            if (rawBitmap == null) {
                Toast.makeText(requireContext(), "Could not load selected screenshot", Toast.LENGTH_SHORT).show()
                return@launch
            }

            var framePair: BitmapPreprocessor.PreparedFramePair? = null
            try {
                framePair = withContext(Dispatchers.Default) {
                    BitmapPreprocessor.prepareFrameBitmaps(
                        source = rawBitmap,
                        cropSystemBars = true,
                        enhanceContrast = app.preferences.contrastEnhancementEnabled
                    )
                }
                if (!rawBitmap.isRecycled) rawBitmap.recycle()

                val doc = scanner.recognizeDocument(framePair.ocrBitmap)
                val cachedGeom = synchronized(app.lucky28SessionTracker) {
                    app.lucky28SessionTracker.getCachedGeometryFor(framePair.colorBitmap.width, framePair.colorBitmap.height)
                }
                var meta = withContext(Dispatchers.Default) {
                    app.lucky28OcrParser.parse(doc, cachedGeom)
                }
                if (framePair.ocrBitmap !== framePair.colorBitmap &&
                    (!meta.isBettingGridVisible && !meta.isResultScreenVisible)
                ) {
                    val rawDoc = scanner.recognizeDocument(framePair.colorBitmap)
                    val rawMeta = withContext(Dispatchers.Default) {
                        app.lucky28OcrParser.parse(rawDoc, cachedGeom)
                    }
                    if (rawMeta.isResultScreenVisible || rawMeta.isBettingGridVisible) {
                        meta = rawMeta
                    }
                }

                val gridScan = if (meta.isBettingGridVisible && meta.gridGeometry != null) {
                    withContext(Dispatchers.Default) {
                        app.lucky28GridAnalyzer.analyzeBitmap(
                            bitmap = framePair.colorBitmap,
                            geometry = meta.gridGeometry!!
                        )
                    }
                } else {
                    null
                }

                val frameAnalysis = Lucky28FrameAnalysis(
                    isLucky28Screen = meta.isLucky28Screen,
                    isBettingGridVisible = meta.isBettingGridVisible,
                    isResultScreenVisible = meta.isResultScreenVisible,
                    countdownSeconds = meta.countdownSeconds,
                    playerCount = meta.playerCount,
                    poolDiamonds = meta.poolDiamonds,
                    roomTier = meta.roomTier,
                    cells = gridScan?.cells.orEmpty(),
                    liveRedNumbers = gridScan?.liveRedNumbers.orEmpty(),
                    resultDigits = meta.resultDigits,
                    resultSum = meta.resultSum,
                    resultTags = meta.resultTags,
                    winnersCount = meta.winnersCount,
                    gridConfidencePercent = meta.gridConfidencePercent,
                    gridGeometry = meta.gridGeometry,
                    diagnosticSummary = meta.debugSummary,
                    rawOcrText = meta.rawText
                )

                val history = withContext(Dispatchers.IO) { app.repository.getLucky28RoundsOnce() }
                val brain = withContext(Dispatchers.IO) { app.repository.getLucky28BrainStateOnce() }
                val update = withContext(Dispatchers.Default) {
                    synchronized(app.lucky28SessionTracker) {
                        app.lucky28SessionTracker.processFrame(
                            frame = frameAnalysis,
                            frameWidth = framePair.colorBitmap.width,
                            frameHeight = framePair.colorBitmap.height,
                            history = history,
                            brainState = brain
                        )
                    }
                }
                update.loggedRound?.let { round ->
                    withContext(Dispatchers.IO) { app.repository.insertLucky28Round(round) }
                }
                update.updatedBrainState?.let { updated ->
                    withContext(Dispatchers.IO) { app.repository.saveLucky28BrainState(updated) }
                }

                OverlayStateBus.update { prev ->
                    prev.copy(
                        resolvedActiveGameMode = AppGameMode.LUCKY_28,
                        statusMessage = update.statusMessage,
                        lucky28Frame = update.frameAnalysis,
                        lucky28Prediction = update.prediction ?: prev.lucky28Prediction,
                        lucky28RoundRedNumbers = update.roundRedNumbers,
                        lucky28LiveRedNumbers = update.liveRedNumbers,
                        lucky28LastLoggedRound = update.loggedRound ?: prev.lucky28LastLoggedRound,
                        lucky28BrainState = update.updatedBrainState ?: prev.lucky28BrainState,
                        lucky28CapturedFramesInRound = update.capturedFramesInRound
                    )
                }
            } finally {
                if (!rawBitmap.isRecycled) rawBitmap.recycle()
                framePair?.let { pair ->
                    if (!pair.ocrBitmap.isRecycled) pair.ocrBitmap.recycle()
                    if (pair.colorBitmap !== pair.ocrBitmap && !pair.colorBitmap.isRecycled) {
                        pair.colorBitmap.recycle()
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
