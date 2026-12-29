package com.chamet.autologger.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.cloud.HybridVisionPromptPayload
import com.chamet.autologger.ai.cloud.VisionAiPromptBuilder
import com.chamet.autologger.ai.council.CouncilAnalysisSnapshot
import com.chamet.autologger.ai.council.CouncilMemberResult
import com.chamet.autologger.ai.council.CouncilMemberStatus
import com.chamet.autologger.data.local.LoggerPreferences
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.BitmapPreprocessor
import com.chamet.autologger.ocr.FrameStatus
import com.chamet.autologger.ocr.MlKitTextScanner
import com.chamet.autologger.ocr.ParsedOcrFrame
import com.chamet.autologger.ocr.PodiumWinnerMatcher
import com.chamet.autologger.ocr.RaceSessionTracker
import com.chamet.autologger.ocr.SessionFrameUpdate
import com.chamet.autologger.ui.MainActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

class OverlayCaptureService : LifecycleService() {

    private val app: ChametAutoLoggerApp by lazy { application as ChametAutoLoggerApp }
    private lateinit var windowManager: WindowManager
    private lateinit var screenCaptureController: ScreenCaptureController
    private lateinit var textScanner: MlKitTextScanner

    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isExpanded: Boolean = false
    private var isCouncilPeekExpanded: Boolean = false

    private var autoCaptureJob: Job? = null
    private var cloudAnalysisJob: Job? = null
    private var lastCloudAnalyzedSignature: String? = null
    private var lastCloudAttemptAtMillis: Long = 0L
    private var activeRoundGeneration: Long = 0L
    private val captureMutex = Mutex()
    private var isUpdatingSwitchesProgrammatically = false
    private var lastNotificationSummary: String? = null
    private var lastStatusDotResId: Int = 0
    private val lastBgResByViewId = HashMap<Int, Int>()

    // Overlay views
    private var bubbleContainer: View? = null
    private var bubbleBadgeText: TextView? = null
    private var bubbleStatusDot: View? = null
    private var hudContainer: View? = null
    private var hudDragHandle: View? = null
    private var resizeGripHandle: View? = null
    private var btnMinimize: ImageButton? = null
    private var btnCloseOverlay: ImageButton? = null
    private var txtBrainStats: TextView? = null
    private var txtStatusBadge: TextView? = null
    private var btnChipTrack: MaterialButton? = null
    private var btnChipSlot: MaterialButton? = null
    private var txtOcrConfidenceBadge: TextView? = null
    private var btnChipCar1: MaterialButton? = null
    private var btnChipCar2: MaterialButton? = null
    private var btnChipCar3: MaterialButton? = null
    private var txtWinnerBanner: TextView? = null
    private var txtTopPickBadge: TextView? = null
    private var txtConfidenceBadge: TextView? = null
    private var councilStatusBar: View? = null
    private var txtCouncilBadgeL: TextView? = null
    private var txtCouncilBadgeG: TextView? = null
    private var txtCouncilBadgeO: TextView? = null
    private var txtCouncilBadgeQ: TextView? = null
    private var txtCouncilPeekToggle: TextView? = null
    private var councilPeekContainer: View? = null
    private var txtCouncilPeekL: TextView? = null
    private var txtCouncilPeekG: TextView? = null
    private var txtCouncilPeekO: TextView? = null
    private var txtCouncilPeekQ: TextView? = null
    private var txtVisionReason: TextView? = null
    private var txtPredEmpty: TextView? = null
    private var predRow1: View? = null
    private var predRow2: View? = null
    private var predRow3: View? = null
    private var txtPredName1: TextView? = null
    private var txtPredPct1: TextView? = null
    private var txtPredReason1: TextView? = null
    private var barPred1: ProgressBar? = null
    private var txtPredName2: TextView? = null
    private var txtPredPct2: TextView? = null
    private var txtPredReason2: TextView? = null
    private var barPred2: ProgressBar? = null
    private var txtPredName3: TextView? = null
    private var txtPredPct3: TextView? = null
    private var txtPredReason3: TextView? = null
    private var barPred3: ProgressBar? = null
    private var btnQuickWinCar1: MaterialButton? = null
    private var btnQuickWinCar2: MaterialButton? = null
    private var btnQuickWinCar3: MaterialButton? = null
    private var debugOcrPanel: View? = null
    private var btnCopyDebugOcr: MaterialButton? = null
    private var txtDebugMatched: TextView? = null
    private var txtDebugRawOcr: TextView? = null
    private var btnCaptureNow: MaterialButton? = null
    private var btnOpenHistory: MaterialButton? = null
    private var switchAutoCapture: SwitchMaterial? = null
    private var switchDebugOcr: SwitchMaterial? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        screenCaptureController = ScreenCaptureController()
        textScanner = MlKitTextScanner()

        val configuredChain = if (app.preferences.hybridCloudAiEnabled && app.preferences.hasAnyConfiguredCloudProvider()) {
            app.multiProviderAiManager.resolveOrderedCloudChain(
                configs = app.multiProviderAiManager.buildConfigsFromPreferences(app.preferences),
                primaryProvider = AiProvider.fromId(app.preferences.primaryAiProviderId)
            )
        } else {
            emptyList()
        }
        val initialConfig = configuredChain.firstOrNull()
        val initialProviderBadge = if (configuredChain.isNotEmpty()) {
            "Council (${configuredChain.size + 1}/4)"
        } else {
            AiProvider.LOCAL_AI.badgeName
        }
        val initialModelId = initialConfig?.model.orEmpty()

        OverlayStateBus.update {
            it.copy(
                isServiceRunning = true,
                isDebugOcrEnabled = app.preferences.debugOcrOverlayEnabled,
                statusMessage = "Overlay active",
                activeProviderBadge = initialProviderBadge,
                activeModelId = initialModelId
            )
        }

        observeBrainState()
        observeProviderPillUpdates()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val action = intent?.action ?: ACTION_START_OVERLAY

        when (action) {
            ACTION_STOP_SERVICE -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START_OVERLAY -> {
                startForegroundCompatible(useMediaProjectionType = false)
                ensureOverlayAttached()
                syncAutoCaptureFromPrefs()
            }

            ACTION_START_PROJECTION -> {
                startForegroundCompatible(useMediaProjectionType = true)
                ensureOverlayAttached()

                val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                    ?: Activity.RESULT_CANCELED
                val data = extractProjectionIntent(intent)
                val triggerNow = intent?.getBooleanExtra(EXTRA_TRIGGER_CAPTURE, false) ?: false

                if (resultCode == Activity.RESULT_OK && data != null) {
                    initializeMediaProjection(resultCode, data)
                    syncAutoCaptureFromPrefs()
                    if (triggerNow) {
                        lifecycleScope.launch {
                            delay(180L)
                            performCaptureAndAnalyze(isAutoCapture = false)
                        }
                    }
                } else {
                    OverlayStateBus.update {
                        it.copy(
                            hasMediaProjection = false,
                            statusMessage = "Projection permission required"
                        )
                    }
                    refreshOverlayUi()
                }
            }

            ACTION_CAPTURE_NOW -> {
                ensureOverlayAttached()
                lifecycleScope.launch {
                    performCaptureAndAnalyze(isAutoCapture = false)
                }
            }

            ACTION_SET_AUTO_CAPTURE -> {
                val enabled = intent?.getBooleanExtra(EXTRA_AUTO_ENABLED, false) ?: false
                setAutoCaptureEnabled(enabled)
            }

            ACTION_SET_DEBUG_OCR -> {
                val enabled = intent?.getBooleanExtra(EXTRA_DEBUG_ENABLED, false) ?: false
                setDebugOcrEnabled(enabled)
            }
        }

        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val metrics = getCurrentScreenMetrics()
        if (screenCaptureController.isActive) {
            screenCaptureController.updateDisplayMetrics(metrics.width, metrics.height, metrics.densityDpi)
        }
        applyWindowDimensionsAndClamp(metrics)
    }

    override fun onDestroy() {
        autoCaptureJob?.cancel()
        autoCaptureJob = null
        cloudAnalysisJob?.cancel()
        cloudAnalysisJob = null
        screenCaptureController.stop()
        textScanner.close()
        removeOverlayView()
        OverlayStateBus.reset()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    private fun observeBrainState() {
        lifecycleScope.launch {
            app.repository.observeAiBrainState().collect { brain ->
                OverlayStateBus.update { it.copy(brainState = brain) }
                refreshOverlayUi()
            }
        }
    }

    private fun observeProviderPillUpdates() {
        lifecycleScope.launch {
            OverlayStateBus.state
                .map { it.activeProviderBadge to it.activeModelId }
                .distinctUntilChanged()
                .collect {
                    refreshOverlayUi()
                }
        }
    }

    private fun startForegroundCompatible(useMediaProjectionType: Boolean) {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val fgsType = if (useMediaProjectionType) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (useMediaProjectionType) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.e(TAG_OCR, "startForeground failed", t)
        }
    }

    private fun buildNotification(): Notification {
        val currentState = OverlayStateBus.state.value
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val captureIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayCaptureService::class.java).apply { action = ACTION_CAPTURE_NOW },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, OverlayCaptureService::class.java).apply { action = ACTION_STOP_SERVICE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusSummary = buildNotificationSummary(currentState)

        return NotificationCompat.Builder(this, ChametAutoLoggerApp.CHANNEL_ID_OVERLAY)
            .setSmallIcon(R.drawable.ic_radar_bubble)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusSummary)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.action_capture), captureIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    private fun buildNotificationSummary(state: OverlayServiceState): String = buildString {
        append(if (state.isAutoCaptureEnabled) "Auto 3s ON" else "Tap bubble to scan")
        append(
            String.format(
                Locale.US,
                " • AI %.1f%%",
                state.brainState.accuracyPercent
            )
        )
        state.prediction?.topPick?.let { top ->
            append(
                String.format(
                    Locale.US,
                    " • %s %.1f%%",
                    top.vehicle.name,
                    top.winProbabilityPercent
                )
            )
        }
    }

    private fun updateNotification() {
        val summary = buildNotificationSummary(OverlayStateBus.state.value)
        if (summary == lastNotificationSummary) return
        lastNotificationSummary = summary
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Throwable) {
        }
    }

    private fun initializeMediaProjection(resultCode: Int, data: Intent) {
        try {
            val projectionManager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                    ?: return
            val projection = projectionManager.getMediaProjection(resultCode, data) ?: return
            val metrics = getCurrentScreenMetrics()

            screenCaptureController.start(
                projection = projection,
                width = metrics.width,
                height = metrics.height,
                densityDpi = metrics.densityDpi,
                onProjectionStopped = {
                    lifecycleScope.launch(Dispatchers.Main) {
                        autoCaptureJob?.cancel()
                        app.preferences.autoCaptureEnabled = false
                        OverlayStateBus.update {
                            it.copy(
                                hasMediaProjection = false,
                                isAutoCaptureEnabled = false,
                                statusMessage = "Screen capture stopped"
                            )
                        }
                        refreshOverlayUi()
                        updateNotification()
                    }
                }
            )

            OverlayStateBus.update {
                it.copy(
                    hasMediaProjection = true,
                    statusMessage = "Ready — tap bubble or enable Auto 3s"
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG_OCR, "Failed to initialize MediaProjection", t)
            OverlayStateBus.update {
                it.copy(
                    hasMediaProjection = false,
                    isAutoCaptureEnabled = false,
                    statusMessage = "Projection unavailable — tap Capture to retry"
                )
            }
        }
        refreshOverlayUi()
        updateNotification()
    }

    private fun syncAutoCaptureFromPrefs() {
        val shouldAuto = app.preferences.autoCaptureEnabled && screenCaptureController.isActive
        setAutoCaptureEnabled(shouldAuto)
    }

    private fun setAutoCaptureEnabled(enabled: Boolean) {
        if (enabled && !screenCaptureController.isActive) {
            app.preferences.autoCaptureEnabled = false
            OverlayStateBus.update {
                it.copy(
                    isAutoCaptureEnabled = false,
                    statusMessage = "Grant screen capture to enable Auto 3s"
                )
            }
            refreshOverlayUi()
            try {
                startActivity(
                    MediaProjectionPermissionActivity.createIntent(this, triggerImmediateCapture = true)
                )
            } catch (_: Throwable) {
            }
            return
        }

        app.preferences.autoCaptureEnabled = enabled
        autoCaptureJob?.cancel()
        autoCaptureJob = null

        OverlayStateBus.update {
            it.copy(
                isAutoCaptureEnabled = enabled,
                statusMessage = if (enabled) "Auto-capture every 3s active" else "Auto-capture paused"
            )
        }
        refreshOverlayUi()
        updateNotification()

        if (enabled) {
            autoCaptureJob = lifecycleScope.launch {
                val baseIntervalMs = app.preferences.autoCaptureIntervalMs
                while (isActive) {
                    val loopStart = SystemClock.elapsedRealtime()
                    performCaptureAndAnalyze(isAutoCapture = true)
                    val st = OverlayStateBus.state.value
                    val isWaitingForRaceEnd = st.activeTrack != null &&
                        st.activeLineup.size == 3 &&
                        st.detectedWinner == null &&
                        st.status != FrameStatus.ROUND_LOGGED &&
                        st.status != FrameStatus.ALREADY_LOGGED_DUPLICATE
                    val targetCadenceMs = if (isWaitingForRaceEnd) {
                        minOf(baseIntervalMs, ACTIVE_RACE_POLL_MS)
                    } else {
                        baseIntervalMs
                    }
                    val elapsedMs = SystemClock.elapsedRealtime() - loopStart
                    delay((targetCadenceMs - elapsedMs).coerceAtLeast(350L))
                }
            }
        }
    }

    private fun setDebugOcrEnabled(enabled: Boolean) {
        app.preferences.debugOcrOverlayEnabled = enabled
        OverlayStateBus.update { it.copy(isDebugOcrEnabled = enabled) }
        refreshOverlayUi()
    }

    private data class PendingCloudRequest(
        val signature: String,
        val generation: Long,
        val prompts: HybridVisionPromptPayload,
        val imageBase64Jpeg: String?,
        val fallbackTrack: TrackType?,
        val fallbackSlot: Int?,
        val fallbackLineup: List<VehicleType>,
        val localPrediction: AiPredictionResult?
    )

    private data class ProcessedFrameBundle(
        val update: SessionFrameUpdate,
        val cloudRequest: PendingCloudRequest?
    )

    private suspend fun performCaptureAndAnalyze(isAutoCapture: Boolean) {
        if (!screenCaptureController.isActive) {
            if (!isAutoCapture) {
                try {
                    startActivity(
                        MediaProjectionPermissionActivity.createIntent(
                            context = this,
                            triggerImmediateCapture = true
                        )
                    )
                } catch (_: Throwable) {
                }
            }
            return
        }

        captureMutex.withLock {
            try {
                val framesToScan = if (isAutoCapture) 1 else 2
                var lastBundle: ProcessedFrameBundle? = null

                for (pass in 1..framesToScan) {
                    val overlayBounds = withContext(Dispatchers.Main) {
                        getVisibleOverlayScreenRect()
                    }
                    val rawBitmap = screenCaptureController.captureBitmap(timeoutMs = 750L)

                    if (rawBitmap == null) {
                        if (!isAutoCapture && pass == 1 && lastBundle == null) {
                            OverlayStateBus.update {
                                it.copy(
                                    isScanning = false,
                                    statusMessage = "No frame available yet — retry"
                                )
                            }
                            refreshOverlayUi()
                            return@withLock
                        }
                        continue
                    }

                    val bundle = processSingleBitmapInMemory(
                        rawBitmap = rawBitmap,
                        isAutoCapture = isAutoCapture,
                        overlayBoundsInScreen = overlayBounds
                    )
                    lastBundle = bundle

                    if (bundle.update.status == FrameStatus.ROUND_LOGGED) {
                        break
                    }

                    if (pass < framesToScan) {
                        delay(110L)
                    }
                }

                lastBundle?.let { bundle ->
                    val timeStr = RaceSessionTracker.formatTimestamp(System.currentTimeMillis())
                    applySessionUpdate(bundle.update, timeStr)
                    bundle.cloudRequest?.let { req ->
                        launchCloudVisionAnalysis(req)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG_OCR, "Capture pipeline error", t)
                if (!isAutoCapture) {
                    OverlayStateBus.update {
                        it.copy(
                            isScanning = false,
                            statusMessage = "OCR error: ${t.message ?: "unknown"}"
                        )
                    }
                    refreshOverlayUi()
                }
            }
        }
    }

    private fun getVisibleOverlayScreenRect(): Rect? {
        val view = overlayView ?: return null
        val params = layoutParams ?: return null
        if (!view.isAttachedToWindow || view.visibility != View.VISIBLE) return null
        val activeContainer = if (isExpanded) hudContainer else bubbleContainer
        val targetView = if (activeContainer != null && activeContainer.visibility == View.VISIBLE) {
            activeContainer
        } else {
            view
        }
        val w = targetView.width.takeIf { it > 0 } ?: effectiveOverlayWidth(view, params)
        val h = targetView.height.takeIf { it > 0 } ?: effectiveOverlayHeight(view, params)
        if (w <= 0 || h <= 0) return null
        val location = IntArray(2)
        targetView.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + w, location[1] + h)
    }

    private suspend fun processSingleBitmapInMemory(
        rawBitmap: Bitmap,
        isAutoCapture: Boolean,
        overlayBoundsInScreen: Rect?
    ): ProcessedFrameBundle {
        var framePair: BitmapPreprocessor.PreparedFramePair? = null
        try {
            val useContrast = app.preferences.contrastEnhancementEnabled
            framePair = withContext(Dispatchers.Default) {
                BitmapPreprocessor.prepareFrameBitmaps(
                    source = rawBitmap,
                    cropSystemBars = true,
                    enhanceContrast = useContrast,
                    overlayBoundsInScreen = overlayBoundsInScreen
                )
            }

            if (!rawBitmap.isRecycled) {
                rawBitmap.recycle()
            }

            val ocrBitmap = framePair.ocrBitmap
            val colorBitmap = framePair.colorBitmap
            val maskedBounds = framePair.maskedOutputBounds
            val knownLineupForParse = synchronized(app.sessionTracker) {
                app.sessionTracker.getLineupForWinnerResolution()
            }

            val document = textScanner.recognizeDocument(ocrBitmap)
            var parsed = withContext(Dispatchers.Default) {
                app.ocrParser.parse(
                    document = document,
                    knownLineup = knownLineupForParse
                )
            }

            // Un-contrasted OCR pass if contrasted OCR missed winner text on stylized outcome banners
            if (useContrast &&
                ocrBitmap !== colorBitmap &&
                parsed.winner == null &&
                (parsed.hasOutcomeBanner || (parsed.trackType == null && parsed.vehicles.size < 3))
            ) {
                val rawDoc = textScanner.recognizeDocument(colorBitmap)
                val rawParsed = withContext(Dispatchers.Default) {
                    app.ocrParser.parse(
                        document = rawDoc,
                        knownLineup = knownLineupForParse
                    )
                }
                if (rawParsed.winner != null ||
                    (rawParsed.hasOutcomeBanner && !parsed.hasOutcomeBanner) ||
                    (rawParsed.vehicles.size > parsed.vehicles.size && rawParsed.trackType != null)
                ) {
                    parsed = rawParsed
                }
            }

            // Visual podium-to-card winner resolution for "YOU WIN" (which displays no vehicle name
            // text) and as a backup when "YOU LOSE" or stylized banner text fails OCR completely.
            if (parsed.winner == null && knownLineupForParse.size == 3) {
                val strictMode = !parsed.hasOutcomeBanner
                val visualMatch = withContext(Dispatchers.Default) {
                    PodiumWinnerMatcher.matchWinningCard(
                        colorBitmap = colorBitmap,
                        outcomeAnchorTopY = parsed.outcomeAnchorTopY,
                        strictVisualOnly = strictMode,
                        maskedRect = maskedBounds
                    )
                }
                if (visualMatch != null) {
                    val matchedCar = knownLineupForParse.getOrNull(visualMatch.cardIndex)
                    if (matchedCar != null) {
                        val visualNote = String.format(
                            Locale.US,
                            "%s=C%d:%s(s=%.2f,m=%.2f)",
                            if (strictMode) "VisualPodiumStrict" else "VisualPodium",
                            visualMatch.cardIndex + 1,
                            matchedCar.name,
                            visualMatch.confidence,
                            visualMatch.marginOverSecond
                        )
                        parsed = parsed.copy(
                            winner = matchedCar,
                            debugSummary = "${parsed.debugSummary} | $visualNote"
                        )
                    }
                }
            }

            if (app.preferences.debugOcrOverlayEnabled) {
                Log.d(TAG_OCR, "CLEANED: ${parsed.debugSummary}")
                Log.d(TAG_OCR, "RAW: ${parsed.rawText.replace("\n", " | ")}")
            }

            val history = withContext(Dispatchers.IO) {
                app.repository.getAllRoundsOnce()
            }
            val brain = withContext(Dispatchers.IO) {
                app.repository.getAiBrainStateOnce()
            }
            val now = System.currentTimeMillis()
            val update = withContext(Dispatchers.Default) {
                synchronized(app.sessionTracker) {
                    app.sessionTracker.processFrame(
                        frame = parsed,
                        history = history,
                        brainState = brain,
                        isAutoCapture = isAutoCapture,
                        bypassDebounce = false,
                        nowMillis = now
                    )
                }
            }

            if (update.loggedRound != null) {
                withContext(Dispatchers.IO) {
                    app.repository.insertRound(update.loggedRound)
                }
            }
            if (update.updatedBrainState != null) {
                withContext(Dispatchers.IO) {
                    app.repository.saveAiBrainState(update.updatedBrainState)
                }
            }

            var cloudRequest: PendingCloudRequest? = null
            if (update.status == FrameStatus.ROUND_LOGGED || update.detectedWinner != null) {
                cloudAnalysisJob?.cancel()
                activeRoundGeneration++
                lastCloudAnalyzedSignature = null
            } else {
                cloudRequest = maybeBuildCloudRequest(
                    colorBitmap = colorBitmap,
                    update = update,
                    parsed = parsed,
                    history = history,
                    brain = brain,
                    isAutoCapture = isAutoCapture,
                    nowMillis = now
                )
            }

            return ProcessedFrameBundle(
                update = update,
                cloudRequest = cloudRequest
            )
        } finally {
            if (!rawBitmap.isRecycled) {
                rawBitmap.recycle()
            }
            framePair?.let { pair ->
                if (!pair.ocrBitmap.isRecycled) {
                    pair.ocrBitmap.recycle()
                }
                if (pair.colorBitmap !== pair.ocrBitmap && !pair.colorBitmap.isRecycled) {
                    pair.colorBitmap.recycle()
                }
            }
        }
    }

    private suspend fun maybeBuildCloudRequest(
        colorBitmap: Bitmap,
        update: SessionFrameUpdate,
        parsed: ParsedOcrFrame,
        history: List<com.chamet.autologger.domain.model.RaceRound>,
        brain: AiBrainState,
        isAutoCapture: Boolean,
        nowMillis: Long
    ): PendingCloudRequest? {
        if (update.detectedWinner != null) return null

        val cloudAllowed = app.preferences.hybridCloudAiEnabled &&
            AiProvider.fromId(app.preferences.primaryAiProviderId) != AiProvider.LOCAL_AI &&
            app.preferences.hasAnyConfiguredCloudProvider()

        val hasCompleteRace = update.activeTrack != null && update.activeLineup.size == 3
        val hasCandidateSignals = parsed.trackType != null || parsed.vehicles.size >= 2

        if (!cloudAllowed && !hasCompleteRace) {
            return null
        }

        if (!isAutoCapture) {
            if (!hasCompleteRace && !hasCandidateSignals && parsed.rawText.isBlank()) return null
        } else {
            if (!hasCompleteRace && !hasCandidateSignals) return null
        }

        val signature = buildString {
            append(update.activeTrack?.name ?: parsed.trackType?.name ?: "?")
            append("-")
            append(update.activeSlot ?: parsed.trackSlot ?: "?")
            append("-")
            val cars = update.activeLineup.takeIf { it.size == 3 } ?: parsed.vehicles
            append(cars.joinToString(",") { it.name })
        }

        if (isAutoCapture) {
            if (signature == lastCloudAnalyzedSignature) return null
            if (!hasCompleteRace && (nowMillis - lastCloudAttemptAtMillis) < IDLE_CLOUD_PROBE_INTERVAL_MS) {
                return null
            }
        }

        val jpegBase64 = if (cloudAllowed) {
            withContext(Dispatchers.Default) {
                BitmapPreprocessor.encodeMaskedJpegBase64(
                    maskedColorBitmap = colorBitmap,
                    maxDimensionPx = BitmapPreprocessor.DEFAULT_VISION_MAX_DIM_PX,
                    jpegQuality = BitmapPreprocessor.DEFAULT_VISION_JPEG_QUALITY
                )
            }
        } else {
            null
        }

        val prompts = withContext(Dispatchers.Default) {
            VisionAiPromptBuilder.buildPrompts(
                ocrTrack = update.activeTrack ?: parsed.trackType,
                ocrSlot = update.activeSlot ?: parsed.trackSlot,
                ocrLineup = update.activeLineup.takeIf { it.size == 3 } ?: parsed.vehicles,
                rawOcrText = parsed.rawText,
                history = history,
                brainState = brain,
                localPrediction = update.prediction
            )
        }

        return PendingCloudRequest(
            signature = signature,
            generation = activeRoundGeneration,
            prompts = prompts,
            imageBase64Jpeg = jpegBase64,
            fallbackTrack = update.activeTrack ?: parsed.trackType,
            fallbackSlot = update.activeSlot ?: parsed.trackSlot,
            fallbackLineup = update.activeLineup.takeIf { it.size == 3 } ?: parsed.vehicles,
            localPrediction = update.prediction
        )
    }

    private fun launchCloudVisionAnalysis(request: PendingCloudRequest) {
        cloudAnalysisJob?.cancel()
        lastCloudAttemptAtMillis = System.currentTimeMillis()
        lastCloudAnalyzedSignature = request.signature
        cloudAnalysisJob = lifecycleScope.launch {
            val configs = app.multiProviderAiManager.buildConfigsFromPreferences(app.preferences)
            val primary = AiProvider.fromId(app.preferences.primaryAiProviderId)
            val cloudEnabled = app.preferences.hybridCloudAiEnabled
            val history = withContext(Dispatchers.IO) {
                app.repository.getAllRoundsOnce()
            }
            val brain = withContext(Dispatchers.IO) {
                app.repository.getAiBrainStateOnce()
            }

            if (request.generation != activeRoundGeneration) return@launch
            if (OverlayStateBus.state.value.detectedWinner != null) return@launch

            app.multiAICouncilManager.runCouncilParallel(
                roundSignature = request.signature,
                prompts = request.prompts,
                imageBase64Jpeg = request.imageBase64Jpeg,
                configs = configs,
                cloudEnabled = cloudEnabled,
                primaryMode = primary,
                fallbackTrack = request.fallbackTrack,
                fallbackSlot = request.fallbackSlot,
                fallbackLineup = request.fallbackLineup,
                history = history,
                brainState = brain,
                localPrediction = request.localPrediction,
                aiEngine = app.aiScoringEngine,
                onModelAutoHealed = { provider, healedModel ->
                    app.preferences.updateModelForProvider(provider, healedModel)
                },
                onSnapshotUpdate = { snapshot ->
                    if (request.generation != activeRoundGeneration) return@runCouncilParallel
                    if (OverlayStateBus.state.value.detectedWinner != null) return@runCouncilParallel

                    val mergedUpdate = withContext(Dispatchers.Default) {
                        synchronized(app.sessionTracker) {
                            app.sessionTracker.applyCouncilSnapshot(
                                snapshot = snapshot,
                                statusNote = snapshot.members
                                    .firstOrNull { !it.autoHealedFromModel.isNullOrBlank() }
                                    ?.statusDetail
                            )
                        }
                    }
                    if (mergedUpdate != null &&
                        request.generation == activeRoundGeneration &&
                        OverlayStateBus.state.value.detectedWinner == null
                    ) {
                        withContext(Dispatchers.Main) {
                            applySessionUpdate(
                                mergedUpdate,
                                RaceSessionTracker.formatTimestamp(System.currentTimeMillis())
                            )
                        }
                    }
                }
            )
        }
    }

    private fun cycleTrackOverride() {
        val tracks = TrackType.entries
        val current = OverlayStateBus.state.value.activeTrack
        val next = if (current == null) tracks.first() else tracks[(current.ordinal + 1) % tracks.size]
        applyOverride(track = next)
    }

    private fun cycleSlotOverride() {
        val current = OverlayStateBus.state.value.activeSlot ?: 0
        val next = (current % 3) + 1
        applyOverride(slot = next)
    }

    private fun cycleVehicleOverride(positionIndex: Int) {
        val currentLineup = OverlayStateBus.state.value.activeLineup.toMutableList()
        val allVehicles = VehicleType.entries
        while (currentLineup.size < 3) {
            val nextUnused = allVehicles.first { it !in currentLineup }
            currentLineup.add(nextUnused)
        }
        val currentCar = currentLineup[positionIndex]
        val otherTwo = currentLineup.filterIndexed { idx, _ -> idx != positionIndex }.toSet()
        var candidateIdx = (currentCar.ordinal + 1) % allVehicles.size
        while (allVehicles[candidateIdx] in otherTwo) {
            candidateIdx = (candidateIdx + 1) % allVehicles.size
        }
        currentLineup[positionIndex] = allVehicles[candidateIdx]
        applyOverride(lineup = currentLineup)
    }

    private fun applyOverride(
        track: TrackType? = null,
        slot: Int? = null,
        lineup: List<VehicleType>? = null
    ) {
        cloudAnalysisJob?.cancel()
        activeRoundGeneration++
        lastCloudAnalyzedSignature = null
        lifecycleScope.launch {
            val history = withContext(Dispatchers.IO) { app.repository.getAllRoundsOnce() }
            val brain = withContext(Dispatchers.IO) { app.repository.getAiBrainStateOnce() }
            val update = withContext(Dispatchers.Default) {
                synchronized(app.sessionTracker) {
                    app.sessionTracker.applyManualOverride(
                        track = track,
                        slot = slot,
                        lineup = lineup,
                        history = history,
                        brainState = brain
                    )
                }
            }
            applySessionUpdate(update, RaceSessionTracker.formatTimestamp(System.currentTimeMillis()))

            if (update.activeTrack != null && update.activeLineup.size == 3 && update.prediction != null) {
                val sig = "${update.activeTrack.name}-${update.activeSlot ?: 1}-${update.activeLineup.joinToString(",") { it.name }}"
                val prompts = withContext(Dispatchers.Default) {
                    VisionAiPromptBuilder.buildPrompts(
                        ocrTrack = update.activeTrack,
                        ocrSlot = update.activeSlot ?: 1,
                        ocrLineup = update.activeLineup,
                        rawOcrText = "",
                        history = history,
                        brainState = brain,
                        localPrediction = update.prediction
                    )
                }
                launchCloudVisionAnalysis(
                    PendingCloudRequest(
                        signature = sig,
                        generation = activeRoundGeneration,
                        prompts = prompts,
                        imageBase64Jpeg = null,
                        fallbackTrack = update.activeTrack,
                        fallbackSlot = update.activeSlot ?: 1,
                        fallbackLineup = update.activeLineup,
                        localPrediction = update.prediction
                    )
                )
            }
        }
    }

    private fun quickSaveWinner(carIndex: Int) {
        val lineup = OverlayStateBus.state.value.activeLineup
        val winner = lineup.getOrNull(carIndex) ?: return

        cloudAnalysisJob?.cancel()
        activeRoundGeneration++
        lastCloudAnalyzedSignature = null

        lifecycleScope.launch {
            val history = withContext(Dispatchers.IO) { app.repository.getAllRoundsOnce() }
            val brain = withContext(Dispatchers.IO) { app.repository.getAiBrainStateOnce() }
            val update = withContext(Dispatchers.Default) {
                synchronized(app.sessionTracker) {
                    app.sessionTracker.logManualWinner(
                        winner = winner,
                        history = history,
                        brainState = brain
                    )
                }
            } ?: return@launch

            if (update.loggedRound != null) {
                withContext(Dispatchers.IO) {
                    app.repository.insertRound(update.loggedRound)
                }
            }
            if (update.updatedBrainState != null) {
                withContext(Dispatchers.IO) {
                    app.repository.saveAiBrainState(update.updatedBrainState)
                }
            }

            applySessionUpdate(update, RaceSessionTracker.formatTimestamp(System.currentTimeMillis()))
        }
    }

    private fun applySessionUpdate(update: SessionFrameUpdate, timeStr: String) {
        OverlayStateBus.update { prev ->
            val resolvedProvider = update.prediction?.providerName
                ?: prev.activeProviderBadge.takeIf { it.isNotBlank() }
                ?: AiProvider.LOCAL_AI.badgeName
            val resolvedModel = when {
                update.prediction == null -> prev.activeModelId
                update.prediction.providerModel.isNotBlank() -> update.prediction.providerModel
                resolvedProvider == AiProvider.LOCAL_AI.badgeName -> ""
                else -> prev.activeModelId
            }
            val nextCouncil = when {
                update.councilSnapshot != null -> update.councilSnapshot
                update.consensusInfo == "MANUAL" || update.status == FrameStatus.PENDING_CONSENSUS -> null
                else -> update.councilSnapshot
            }
            prev.copy(
                isScanning = false,
                status = update.status,
                statusMessage = update.statusMessage,
                activeTrack = update.activeTrack,
                activeSlot = update.activeSlot,
                activeLineup = update.activeLineup,
                detectedWinner = update.detectedWinner,
                prediction = update.prediction,
                councilSnapshot = nextCouncil,
                brainState = update.updatedBrainState ?: prev.brainState,
                ocrConfidencePercent = update.ocrConfidencePercent,
                consensusInfo = update.consensusInfo,
                rawOcrDebugText = update.rawOcrDebugText,
                cleanedOcrDebugText = update.cleanedOcrDebugText,
                lastCaptureTimeFormatted = timeStr,
                activeProviderBadge = resolvedProvider,
                activeModelId = resolvedModel,
                visionInsightText = update.prediction?.visionReason.orEmpty()
            )
        }
        refreshOverlayUi()
        updateNotification()
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun ensureOverlayAttached() {
        if (overlayView != null) return

        val themedContext = android.view.ContextThemeWrapper(this, R.style.Theme_ChametAutoLogger)
        val view = LayoutInflater.from(themedContext).inflate(R.layout.overlay_bubble_hud, null)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = app.preferences.overlayX
            y = app.preferences.overlayY
        }

        bindOverlayViews(view)
        attachDragResizeAndClickListeners(view, params)

        try {
            windowManager.addView(view, params)
            overlayView = view
            layoutParams = params
            applyWindowDimensionsAndClamp(getCurrentScreenMetrics())
            refreshOverlayUi()
        } catch (t: Throwable) {
            Log.e(TAG_OCR, "Failed to add overlay view", t)
            overlayView = null
            layoutParams = null
        }
    }

    private fun bindOverlayViews(view: View) {
        bubbleContainer = view.findViewById(R.id.bubbleContainer)
        bubbleBadgeText = view.findViewById(R.id.txtBubbleBadge)
        bubbleStatusDot = view.findViewById(R.id.viewBubbleStatusDot)
        hudContainer = view.findViewById(R.id.hudContainer)
        hudDragHandle = view.findViewById(R.id.hudDragHandle)
        resizeGripHandle = view.findViewById(R.id.resizeGripHandle)
        btnMinimize = view.findViewById(R.id.btnOverlayMinimize)
        btnCloseOverlay = view.findViewById(R.id.btnOverlayClose)
        txtBrainStats = view.findViewById(R.id.txtOverlayBrainStats)
        txtStatusBadge = view.findViewById(R.id.txtOverlayStatus)
        btnChipTrack = view.findViewById(R.id.btnChipTrack)
        btnChipSlot = view.findViewById(R.id.btnChipSlot)
        txtOcrConfidenceBadge = view.findViewById(R.id.txtOcrConfidenceBadge)
        btnChipCar1 = view.findViewById(R.id.btnChipCar1)
        btnChipCar2 = view.findViewById(R.id.btnChipCar2)
        btnChipCar3 = view.findViewById(R.id.btnChipCar3)
        txtWinnerBanner = view.findViewById(R.id.txtOverlayWinner)
        txtTopPickBadge = view.findViewById(R.id.txtOverlayTopPickBadge)
        txtConfidenceBadge = view.findViewById(R.id.txtOverlayConfidence)
        councilStatusBar = view.findViewById(R.id.councilStatusBar)
        txtCouncilBadgeL = view.findViewById(R.id.txtCouncilBadgeL)
        txtCouncilBadgeG = view.findViewById(R.id.txtCouncilBadgeG)
        txtCouncilBadgeO = view.findViewById(R.id.txtCouncilBadgeO)
        txtCouncilBadgeQ = view.findViewById(R.id.txtCouncilBadgeQ)
        txtCouncilPeekToggle = view.findViewById(R.id.txtCouncilPeekToggle)
        councilPeekContainer = view.findViewById(R.id.councilPeekContainer)
        txtCouncilPeekL = view.findViewById(R.id.txtCouncilPeekL)
        txtCouncilPeekG = view.findViewById(R.id.txtCouncilPeekG)
        txtCouncilPeekO = view.findViewById(R.id.txtCouncilPeekO)
        txtCouncilPeekQ = view.findViewById(R.id.txtCouncilPeekQ)
        txtVisionReason = view.findViewById(R.id.txtOverlayVisionReason)
        txtPredEmpty = view.findViewById(R.id.txtPredictionEmpty)

        councilStatusBar?.setOnClickListener {
            isCouncilPeekExpanded = !isCouncilPeekExpanded
            refreshOverlayUi()
        }

        predRow1 = view.findViewById(R.id.predRow1)
        predRow2 = view.findViewById(R.id.predRow2)
        predRow3 = view.findViewById(R.id.predRow3)

        txtPredName1 = view.findViewById(R.id.txtPredName1)
        txtPredPct1 = view.findViewById(R.id.txtPredPct1)
        txtPredReason1 = view.findViewById(R.id.txtPredReason1)
        barPred1 = view.findViewById(R.id.barPred1)

        txtPredName2 = view.findViewById(R.id.txtPredName2)
        txtPredPct2 = view.findViewById(R.id.txtPredPct2)
        txtPredReason2 = view.findViewById(R.id.txtPredReason2)
        barPred2 = view.findViewById(R.id.barPred2)

        txtPredName3 = view.findViewById(R.id.txtPredName3)
        txtPredPct3 = view.findViewById(R.id.txtPredPct3)
        txtPredReason3 = view.findViewById(R.id.txtPredReason3)
        barPred3 = view.findViewById(R.id.barPred3)

        btnQuickWinCar1 = view.findViewById(R.id.btnQuickWinCar1)
        btnQuickWinCar2 = view.findViewById(R.id.btnQuickWinCar2)
        btnQuickWinCar3 = view.findViewById(R.id.btnQuickWinCar3)

        debugOcrPanel = view.findViewById(R.id.debugOcrPanel)
        btnCopyDebugOcr = view.findViewById(R.id.btnCopyDebugOcr)
        txtDebugMatched = view.findViewById(R.id.txtDebugMatched)
        txtDebugRawOcr = view.findViewById(R.id.txtDebugRawOcr)

        btnCopyDebugOcr?.setOnClickListener {
            val st = OverlayStateBus.state.value
            val dump = buildString {
                appendLine("STATUS: ${st.statusMessage}")
                appendLine("MATCHED: ${st.cleanedOcrDebugText.ifBlank { "--" }}")
                appendLine("RAW:")
                append(st.rawOcrDebugText.ifBlank { "--" })
            }
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ChametOCRDebug", dump))
                Toast.makeText(this, "Copied OCR debug", Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
        }

        btnCaptureNow = view.findViewById(R.id.btnOverlayCapture)
        btnOpenHistory = view.findViewById(R.id.btnOverlayHistory)
        switchAutoCapture = view.findViewById(R.id.switchOverlayAuto)
        switchDebugOcr = view.findViewById(R.id.switchOverlayDebug)

        btnMinimize?.setOnClickListener { setExpandedState(false, snapToEdge = true) }
        btnCloseOverlay?.setOnClickListener { stopSelf() }
        btnCaptureNow?.setOnClickListener {
            lifecycleScope.launch { performCaptureAndAnalyze(isAutoCapture = false) }
        }
        txtTopPickBadge?.setOnClickListener {
            try {
                val intent = Intent(this, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_COUNCIL)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
            } catch (_: Throwable) {
            }
            setExpandedState(false, snapToEdge = true)
        }
        btnOpenHistory?.setOnClickListener {
            try {
                val intent = Intent(this, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_HISTORY)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
            } catch (_: Throwable) {
            }
            setExpandedState(false, snapToEdge = true)
        }

        switchAutoCapture?.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingSwitchesProgrammatically) {
                setAutoCaptureEnabled(isChecked)
            }
        }
        switchDebugOcr?.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingSwitchesProgrammatically) {
                setDebugOcrEnabled(isChecked)
            }
        }

        btnChipTrack?.setOnClickListener { cycleTrackOverride() }
        btnChipSlot?.setOnClickListener { cycleSlotOverride() }
        btnChipCar1?.setOnClickListener { cycleVehicleOverride(0) }
        btnChipCar2?.setOnClickListener { cycleVehicleOverride(1) }
        btnChipCar3?.setOnClickListener { cycleVehicleOverride(2) }

        btnQuickWinCar1?.setOnClickListener { quickSaveWinner(0) }
        btnQuickWinCar2?.setOnClickListener { quickSaveWinner(1) }
        btnQuickWinCar3?.setOnClickListener { quickSaveWinner(2) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragResizeAndClickListeners(root: View, params: WindowManager.LayoutParams) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        val makeMoveListener = { isBubbleTapTarget: Boolean ->
            var initialX = 0
            var initialY = 0
            var initialTouchX = 0f
            var initialTouchY = 0f
            var isDragging = false

            View.OnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isDragging = false
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                            isDragging = true
                        }
                        if (isDragging) {
                            val metrics = getCurrentScreenMetrics()
                            val activeW = effectiveOverlayWidth(root, params)
                            val activeH = effectiveOverlayHeight(root, params)
                            val maxX = (metrics.width - activeW).coerceAtLeast(0)
                            val maxY = (metrics.height - activeH).coerceAtLeast(0)
                            val newX = (initialX + dx).coerceIn(0, maxX)
                            val newY = (initialY + dy).coerceIn(0, maxY)
                            if (newX != params.x || newY != params.y) {
                                params.x = newX
                                params.y = newY
                                safeUpdateViewLayout(root, params)
                            }
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (isDragging) {
                            app.preferences.overlayX = params.x
                            app.preferences.overlayY = params.y
                        } else if (isBubbleTapTarget) {
                            setExpandedState(true, snapToEdge = false)
                            lifecycleScope.launch {
                                performCaptureAndAnalyze(isAutoCapture = false)
                            }
                        }
                        true
                    }

                    else -> false
                }
            }
        }

        bubbleContainer?.setOnTouchListener(makeMoveListener(true))
        hudDragHandle?.setOnTouchListener(makeMoveListener(false))

        // Drag-to-resize corner grip handle
        var startWidth = 0
        var startHeight = 0
        var resizeStartX = 0f
        var resizeStartY = 0f

        resizeGripHandle?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    val metrics = getCurrentScreenMetrics()
                    val bounds = computeResizeBounds(metrics)
                    startWidth = if (params.width > 0) params.width else {
                        root.width.takeIf { it > 0 } ?: bounds.defaultW
                    }
                    startHeight = if (params.height > 0) params.height else {
                        root.height.takeIf { it > 0 } ?: bounds.defaultH
                    }
                    resizeStartX = event.rawX
                    resizeStartY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val metrics = getCurrentScreenMetrics()
                    val bounds = computeResizeBounds(metrics)
                    val dx = (event.rawX - resizeStartX).toInt()
                    val dy = (event.rawY - resizeStartY).toInt()

                    val maxAvailW = minOf(bounds.maxW, (metrics.width - params.x).coerceAtLeast(bounds.minW))
                    val maxAvailH = minOf(bounds.maxH, (metrics.height - params.y).coerceAtLeast(bounds.minH))

                    val newW = (startWidth + dx).coerceIn(bounds.minW, maxAvailW.coerceAtLeast(bounds.minW))
                    val newH = (startHeight + dy).coerceIn(bounds.minH, maxAvailH.coerceAtLeast(bounds.minH))
                    if (newW != params.width || newH != params.height) {
                        params.width = newW
                        params.height = newH
                        safeUpdateViewLayout(root, params)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (params.width > 0 && params.height > 0) {
                        app.preferences.overlayWidthPx = params.width
                        app.preferences.overlayHeightPx = params.height
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun setExpandedState(expanded: Boolean, snapToEdge: Boolean) {
        isExpanded = expanded
        bubbleContainer?.visibility = if (expanded) View.GONE else View.VISIBLE
        hudContainer?.visibility = if (expanded) View.VISIBLE else View.GONE

        val metrics = getCurrentScreenMetrics()
        if (!expanded && snapToEdge) {
            val params = layoutParams
            if (params != null) {
                val bubbleSize = dpToPx(62)
                val edgeMargin = dpToPx(8)
                val centerX = params.x + bubbleSize / 2
                params.x = if (centerX < metrics.width / 2) {
                    edgeMargin
                } else {
                    (metrics.width - bubbleSize - edgeMargin).coerceAtLeast(0)
                }
                app.preferences.overlayX = params.x
            }
        }
        applyWindowDimensionsAndClamp(metrics)
    }

    private fun applyWindowDimensionsAndClamp(metrics: ScreenMetrics) {
        val view = overlayView ?: return
        val params = layoutParams ?: return

        if (isExpanded) {
            val bounds = computeResizeBounds(metrics)
            val savedW = app.preferences.overlayWidthPx
            val savedH = app.preferences.overlayHeightPx
            val targetW = if (savedW != LoggerPreferences.UNSET_DIMEN) savedW else bounds.defaultW
            val targetH = if (savedH != LoggerPreferences.UNSET_DIMEN) savedH else bounds.defaultH

            params.width = targetW.coerceIn(bounds.minW, bounds.maxW)
            params.height = targetH.coerceIn(bounds.minH, bounds.maxH)
            params.x = params.x.coerceIn(0, (metrics.width - params.width).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (metrics.height - params.height).coerceAtLeast(0))
        } else {
            params.width = WindowManager.LayoutParams.WRAP_CONTENT
            params.height = WindowManager.LayoutParams.WRAP_CONTENT
            val bubbleSize = dpToPx(64)
            params.x = params.x.coerceIn(0, (metrics.width - bubbleSize).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (metrics.height - bubbleSize).coerceAtLeast(0))
        }

        safeUpdateViewLayout(view, params)
    }

    private fun safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams) {
        if (!view.isAttachedToWindow) return
        try {
            windowManager.updateViewLayout(view, params)
        } catch (t: Throwable) {
            Log.w(TAG_OCR, "updateViewLayout ignored safely: ${t.message}")
        }
    }

    private fun refreshOverlayUi() {
        val state = OverlayStateBus.state.value
        val brain: AiBrainState = state.brainState

        setVisibilityIfChanged(bubbleContainer, if (isExpanded) View.GONE else View.VISIBLE)
        setVisibilityIfChanged(hudContainer, if (isExpanded) View.VISIBLE else View.GONE)

        val topPick = state.prediction?.topPick
        val bubbleText = when {
            topPick != null -> String.format(
                Locale.US,
                "%s\n%.0f%%",
                topPick.vehicle.name.take(5),
                topPick.winProbabilityPercent
            )
            state.isAutoCaptureEnabled -> "AUTO\n3s"
            else -> "AI\nLOG"
        }
        setTextIfChanged(bubbleBadgeText, bubbleText)

        // Static non-blinking status dot: never flash green/amber on auto-capture ticks
        val dotResId = when {
            state.isAutoCaptureEnabled -> R.drawable.bg_status_dot_green
            state.hasMediaProjection -> R.drawable.bg_status_dot_cyan
            else -> R.drawable.bg_status_dot_muted
        }
        if (dotResId != lastStatusDotResId) {
            lastStatusDotResId = dotResId
            bubbleStatusDot?.setBackgroundResource(dotResId)
        }

        val brainStatsStr = String.format(
            Locale.US,
            "Acc: %.1f%%  |  Streak: %d  |  Eval: %d",
            brain.accuracyPercent,
            brain.currentStreak,
            brain.evaluatedCount
        )
        setTextIfChanged(txtBrainStats, brainStatsStr)
        setTextIfChanged(txtStatusBadge, state.statusMessage)

        setButtonTextIfChanged(btnChipTrack, "TRK: ${state.activeTrack?.name ?: "--"}")
        setButtonTextIfChanged(btnChipSlot, "S: ${state.activeSlot ?: "--"}")
        setTextIfChanged(
            txtOcrConfidenceBadge,
            "OCR ${state.ocrConfidencePercent}% (${state.consensusInfo})"
        )

        val car1 = state.activeLineup.getOrNull(0)
        val car2 = state.activeLineup.getOrNull(1)
        val car3 = state.activeLineup.getOrNull(2)

        setButtonTextIfChanged(btnChipCar1, "C1: ${car1?.name ?: "--"}")
        setButtonTextIfChanged(btnChipCar2, "C2: ${car2?.name ?: "--"}")
        setButtonTextIfChanged(btnChipCar3, "C3: ${car3?.name ?: "--"}")

        val hasFullLineup = state.activeTrack != null && state.activeLineup.size == 3
        setEnabledIfChanged(btnQuickWinCar1, hasFullLineup)
        setEnabledIfChanged(btnQuickWinCar2, hasFullLineup)
        setEnabledIfChanged(btnQuickWinCar3, hasFullLineup)
        setButtonTextIfChanged(btnQuickWinCar1, if (car1 != null) "WIN ${car1.name}" else "CAR 1")
        setButtonTextIfChanged(btnQuickWinCar2, if (car2 != null) "WIN ${car2.name}" else "CAR 2")
        setButtonTextIfChanged(btnQuickWinCar3, if (car3 != null) "WIN ${car3.name}" else "CAR 3")

        if (state.detectedWinner != null) {
            setVisibilityIfChanged(txtWinnerBanner, View.VISIBLE)
            val suffix = if (state.status == FrameStatus.ROUND_LOGGED ||
                state.status == FrameStatus.ALREADY_LOGGED_DUPLICATE
            ) {
                " (Logged)"
            } else {
                ""
            }
            setTextIfChanged(txtWinnerBanner, "WINNER: ${state.detectedWinner.name}$suffix")
        } else {
            setVisibilityIfChanged(txtWinnerBanner, View.GONE)
        }

        if (switchAutoCapture?.isChecked != state.isAutoCaptureEnabled ||
            switchDebugOcr?.isChecked != state.isDebugOcrEnabled
        ) {
            isUpdatingSwitchesProgrammatically = true
            if (switchAutoCapture?.isChecked != state.isAutoCaptureEnabled) {
                switchAutoCapture?.isChecked = state.isAutoCaptureEnabled
            }
            if (switchDebugOcr?.isChecked != state.isDebugOcrEnabled) {
                switchDebugOcr?.isChecked = state.isDebugOcrEnabled
            }
            isUpdatingSwitchesProgrammatically = false
        }

        setVisibilityIfChanged(debugOcrPanel, if (state.isDebugOcrEnabled) View.VISIBLE else View.GONE)
        if (state.isDebugOcrEnabled) {
            setTextIfChanged(txtDebugMatched, "MATCHED: ${state.cleanedOcrDebugText.ifBlank { "--" }}")
            val compactRaw = state.rawOcrDebugText.replace("\n", " | ").ifBlank { "--" }
            setTextIfChanged(txtDebugRawOcr, "RAW: $compactRaw")
        }

        bindPredictionRows(
            prediction = state.prediction,
            councilSnapshot = state.councilSnapshot,
            visionInsight = state.visionInsightText
        )
    }

    private fun bindPredictionRows(
        prediction: AiPredictionResult?,
        councilSnapshot: CouncilAnalysisSnapshot?,
        visionInsight: String
    ) {
        bindCouncilHudStrip(councilSnapshot)

        if (prediction == null || prediction.predictions.isEmpty()) {
            setTextIfChanged(txtTopPickBadge, "AI Prediction")
            setTextIfChanged(txtConfidenceBadge, "IDLE")
            setTextColorIfChanged(
                txtConfidenceBadge,
                androidx.core.content.ContextCompat.getColor(this, R.color.accent_amber)
            )
            setVisibilityIfChanged(txtVisionReason, View.GONE)
            setVisibilityIfChanged(txtPredEmpty, View.VISIBLE)
            setVisibilityIfChanged(predRow1, View.GONE)
            setVisibilityIfChanged(predRow2, View.GONE)
            setVisibilityIfChanged(predRow3, View.GONE)
            return
        }

        val consensus = councilSnapshot?.consensus
        val top = prediction.topPick
        val pickText = when {
            consensus != null -> {
                val pct = consensus.blendedProbabilities[consensus.finalPick]
                    ?: top?.winProbabilityPercent ?: 0.0
                String.format(
                    Locale.US,
                    "Final: %s (%.0f%% • %s)",
                    consensus.finalPick.name,
                    pct,
                    consensus.agreementShortLabel
                )
            }
            top != null -> String.format(
                Locale.US,
                "★ Final: %s (%.1f%%)",
                top.vehicle.name,
                top.winProbabilityPercent
            )
            else -> "AI Prediction"
        }
        setTextIfChanged(txtTopPickBadge, pickText)

        val badgeText = when {
            consensus != null -> consensus.consensusBadge
            prediction.agreementBadge.isNotBlank() -> prediction.agreementBadge
            else -> "${prediction.confidenceLabel} (${prediction.totalHistoryCount})"
        }
        setTextIfChanged(txtConfidenceBadge, badgeText)

        val tierForColor = consensus?.confidenceTier ?: prediction.confidenceLabel
        val badgeColor = when {
            tierForColor.contains("HIGH", ignoreCase = true) ->
                androidx.core.content.ContextCompat.getColor(this, R.color.accent_emerald)
            tierForColor.contains("MED", ignoreCase = true) ->
                androidx.core.content.ContextCompat.getColor(this, R.color.accent_amber)
            else ->
                androidx.core.content.ContextCompat.getColor(this, R.color.accent_rose)
        }
        setTextColorIfChanged(txtConfidenceBadge, badgeColor)

        val reasonToShow = consensus?.summaryLine?.takeIf { it.isNotBlank() }
            ?: prediction.visionReason.ifBlank { visionInsight }
        if (reasonToShow.isNotBlank()) {
            setVisibilityIfChanged(txtVisionReason, View.VISIBLE)
            setTextIfChanged(txtVisionReason, reasonToShow)
        } else {
            setVisibilityIfChanged(txtVisionReason, View.GONE)
        }

        setVisibilityIfChanged(txtPredEmpty, View.GONE)

        val rows = listOf(
            Quad(predRow1, txtPredName1, txtPredPct1, txtPredReason1, barPred1),
            Quad(predRow2, txtPredName2, txtPredPct2, txtPredReason2, barPred2),
            Quad(predRow3, txtPredName3, txtPredPct3, txtPredReason3, barPred3)
        )

        rows.forEachIndexed { index, holder ->
            val item = prediction.predictions.getOrNull(index)
            if (item == null) {
                setVisibilityIfChanged(holder.row, View.GONE)
            } else {
                setVisibilityIfChanged(holder.row, View.VISIBLE)
                setTextIfChanged(holder.name, "#${index + 1} ${item.vehicle.name}")
                setTextIfChanged(
                    holder.pct,
                    String.format(Locale.US, "%.1f%%", item.winProbabilityPercent)
                )
                setTextIfChanged(holder.reason, item.reasonTag)
                setProgressIfChanged(holder.bar, item.winProbabilityPercent.toInt().coerceIn(0, 100))
            }
        }
    }

    private fun bindCouncilHudStrip(snapshot: CouncilAnalysisSnapshot?) {
        val prefs = app.preferences
        val cloudAllowed = prefs.hybridCloudAiEnabled &&
            AiProvider.fromId(prefs.primaryAiProviderId) != AiProvider.LOCAL_AI

        val membersByProvider = snapshot?.members?.associateBy { it.provider }

        fun fallbackStatusFor(provider: AiProvider): CouncilMemberStatus = when (provider) {
            AiProvider.LOCAL_AI -> CouncilMemberStatus.ACTIVE
            AiProvider.GEMINI -> when {
                !cloudAllowed || !prefs.geminiEnabled -> CouncilMemberStatus.DISABLED
                prefs.geminiApiKey.isBlank() -> CouncilMemberStatus.UNCONFIGURED
                app.multiProviderAiManager.isProviderInCooldown(provider) -> CouncilMemberStatus.RATE_LIMITED
                else -> CouncilMemberStatus.UNCONFIGURED
            }
            AiProvider.OPENROUTER -> when {
                !cloudAllowed || !prefs.openRouterEnabled -> CouncilMemberStatus.DISABLED
                prefs.openRouterApiKey.isBlank() -> CouncilMemberStatus.UNCONFIGURED
                app.multiProviderAiManager.isProviderInCooldown(provider) -> CouncilMemberStatus.RATE_LIMITED
                else -> CouncilMemberStatus.UNCONFIGURED
            }
            AiProvider.GROQ -> when {
                !cloudAllowed || !prefs.groqEnabled -> CouncilMemberStatus.DISABLED
                prefs.groqApiKey.isBlank() -> CouncilMemberStatus.UNCONFIGURED
                app.multiProviderAiManager.isProviderInCooldown(provider) -> CouncilMemberStatus.RATE_LIMITED
                else -> CouncilMemberStatus.UNCONFIGURED
            }
        }

        val dotSlots = listOf(
            AiProvider.LOCAL_AI to txtCouncilBadgeL,
            AiProvider.GEMINI to txtCouncilBadgeG,
            AiProvider.OPENROUTER to txtCouncilBadgeO,
            AiProvider.GROQ to txtCouncilBadgeQ
        )

        var activeCount = 0
        var enabledSeatCount = 0
        for ((provider, badgeView) in dotSlots) {
            val status = membersByProvider?.get(provider)?.status ?: fallbackStatusFor(provider)
            if (status != CouncilMemberStatus.DISABLED && status != CouncilMemberStatus.UNCONFIGURED) {
                enabledSeatCount++
            }
            if (status == CouncilMemberStatus.ACTIVE) {
                activeCount++
            }
            val (bgRes, colorRes) = when (status) {
                CouncilMemberStatus.ACTIVE -> R.drawable.bg_council_pill_green to R.color.accent_emerald
                CouncilMemberStatus.THINKING -> R.drawable.bg_council_pill_amber to R.color.accent_amber
                CouncilMemberStatus.RATE_LIMITED,
                CouncilMemberStatus.ERROR -> R.drawable.bg_council_pill_rose to R.color.accent_rose
                CouncilMemberStatus.UNCONFIGURED,
                CouncilMemberStatus.DISABLED -> R.drawable.bg_council_pill_muted to R.color.text_muted
            }
            setBackgroundResourceIfChanged(badgeView, bgRes)
            setTextColorIfChanged(
                badgeView,
                androidx.core.content.ContextCompat.getColor(this, colorRes)
            )
        }

        val toggleLabel = if (isCouncilPeekExpanded) {
            "▴ Hide"
        } else if (snapshot != null) {
            "▾ Peek ($activeCount/${enabledSeatCount.coerceAtLeast(1)})"
        } else {
            "▾ Peek Picks"
        }
        setTextIfChanged(txtCouncilPeekToggle, toggleLabel)

        setVisibilityIfChanged(
            councilPeekContainer,
            if (isCouncilPeekExpanded) View.VISIBLE else View.GONE
        )
        if (!isCouncilPeekExpanded) return

        val peekRows = listOf(
            AiProvider.LOCAL_AI to txtCouncilPeekL,
            AiProvider.GEMINI to txtCouncilPeekG,
            AiProvider.OPENROUTER to txtCouncilPeekO,
            AiProvider.GROQ to txtCouncilPeekQ
        )

        for ((provider, peekView) in peekRows) {
            val member: CouncilMemberResult? = membersByProvider?.get(provider)
            val status = member?.status ?: fallbackStatusFor(provider)
            if (status == CouncilMemberStatus.DISABLED && provider != AiProvider.LOCAL_AI) {
                setVisibilityIfChanged(peekView, View.GONE)
                continue
            }
            setVisibilityIfChanged(peekView, View.VISIBLE)
            val (rowText, colorRes) = formatPeekLine(provider, member, status)
            setTextIfChanged(peekView, rowText)
            setTextColorIfChanged(
                peekView,
                androidx.core.content.ContextCompat.getColor(this, colorRes)
            )
        }
    }

    private fun formatPeekLine(
        provider: AiProvider,
        member: CouncilMemberResult?,
        status: CouncilMemberStatus
    ): Pair<String, Int> {
        return when (status) {
            CouncilMemberStatus.ACTIVE -> {
                val pick = member?.topPick
                val pct = if (pick != null) member.probabilities[pick] ?: 0.0 else 0.0
                val latency = if (provider == AiProvider.LOCAL_AI) "<1ms" else "${member?.latencyMs ?: 0}ms"
                val pickStr = if (pick != null) {
                    String.format(Locale.US, "%s %.0f%%", pick.name, pct)
                } else {
                    "Ready"
                }
                val reasonPart = member?.reason?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                "${provider.shortCode} ${provider.shortLabel} ($latency): $pickStr$reasonPart" to R.color.accent_emerald
            }
            CouncilMemberStatus.THINKING -> {
                "${provider.shortCode} ${provider.shortLabel}: Thinking..." to R.color.accent_amber
            }
            CouncilMemberStatus.RATE_LIMITED,
            CouncilMemberStatus.ERROR -> {
                val detail = member?.statusDetail?.ifBlank { "Offline / Limit" } ?: "Offline / Limit"
                "${provider.shortCode} ${provider.shortLabel}: $detail" to R.color.accent_rose
            }
            CouncilMemberStatus.UNCONFIGURED -> {
                "${provider.shortCode} ${provider.shortLabel}: No API Key" to R.color.text_muted
            }
            CouncilMemberStatus.DISABLED -> {
                "${provider.shortCode} ${provider.shortLabel}: Disabled" to R.color.text_muted
            }
        }
    }

    private fun setBackgroundResourceIfChanged(view: View?, resId: Int) {
        if (view == null) return
        val prev = lastBgResByViewId[view.id]
        if (prev != resId) {
            lastBgResByViewId[view.id] = resId
            view.setBackgroundResource(resId)
        }
    }

    private fun setTextIfChanged(view: TextView?, newText: CharSequence) {
        if (view != null && view.text?.toString() != newText.toString()) {
            view.text = newText
        }
    }

    private fun setTextColorIfChanged(view: TextView?, newColor: Int) {
        if (view != null && view.currentTextColor != newColor) {
            view.setTextColor(newColor)
        }
    }

    private fun setButtonTextIfChanged(button: MaterialButton?, newText: CharSequence) {
        if (button != null && button.text?.toString() != newText.toString()) {
            button.text = newText
        }
    }

    private fun setVisibilityIfChanged(view: View?, newVisibility: Int) {
        if (view != null && view.visibility != newVisibility) {
            view.visibility = newVisibility
        }
    }

    private fun setEnabledIfChanged(view: View?, enabled: Boolean) {
        if (view != null && view.isEnabled != enabled) {
            view.isEnabled = enabled
        }
    }

    private fun setProgressIfChanged(bar: ProgressBar?, progress: Int) {
        if (bar != null && bar.progress != progress) {
            bar.progress = progress
        }
    }

    private fun removeOverlayView() {
        overlayView?.let { view ->
            try {
                if (view.isAttachedToWindow) {
                    windowManager.removeView(view)
                }
            } catch (_: Throwable) {
            }
        }
        overlayView = null
        layoutParams = null
        lastBgResByViewId.clear()
    }

    private fun extractProjectionIntent(intent: Intent?): Intent? {
        if (intent == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
        }
    }

    private fun effectiveOverlayWidth(root: View, params: WindowManager.LayoutParams): Int {
        return when {
            params.width > 0 -> params.width
            root.width > 0 -> root.width
            else -> dpToPx(64)
        }
    }

    private fun effectiveOverlayHeight(root: View, params: WindowManager.LayoutParams): Int {
        return when {
            params.height > 0 -> params.height
            root.height > 0 -> root.height
            else -> dpToPx(64)
        }
    }

    private data class ResizeBounds(
        val minW: Int,
        val maxW: Int,
        val minH: Int,
        val maxH: Int,
        val defaultW: Int,
        val defaultH: Int
    )

    private fun computeResizeBounds(metrics: ScreenMetrics): ResizeBounds {
        val minW = dpToPx(236).coerceAtMost((metrics.width - dpToPx(16)).coerceAtLeast(180))
        val maxW = dpToPx(460).coerceAtMost((metrics.width - dpToPx(12)).coerceAtLeast(minW))
        val minH = dpToPx(260).coerceAtMost((metrics.height - dpToPx(32)).coerceAtLeast(200))
        val maxH = dpToPx(680).coerceAtMost((metrics.height - dpToPx(32)).coerceAtLeast(minH))
        val defaultW = dpToPx(312).coerceIn(minW, maxW)
        val defaultH = dpToPx(430).coerceIn(minH, maxH)
        return ResizeBounds(minW, maxW, minH, maxH, defaultW, defaultH)
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private data class ScreenMetrics(val width: Int, val height: Int, val densityDpi: Int)

    private fun getCurrentScreenMetrics(): ScreenMetrics {
        val density = resources.configuration.densityDpi.takeIf { it > 0 }
            ?: resources.displayMetrics.densityDpi
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                ScreenMetrics(
                    bounds.width().coerceAtLeast(320),
                    bounds.height().coerceAtLeast(320),
                    density
                )
            } else {
                val size = Point()
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealSize(size)
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(dm)
                ScreenMetrics(
                    size.x.coerceAtLeast(320),
                    size.y.coerceAtLeast(320),
                    dm.densityDpi
                )
            }
        } catch (_: Throwable) {
            val dm = resources.displayMetrics
            ScreenMetrics(dm.widthPixels.coerceAtLeast(320), dm.heightPixels.coerceAtLeast(320), density)
        }
    }

    private data class Quad(
        val row: View?,
        val name: TextView?,
        val pct: TextView?,
        val reason: TextView?,
        val bar: ProgressBar?
    )

    companion object {
        private const val TAG_OCR = "ChametOCR"
        private const val NOTIFICATION_ID = 4107
        private const val ACTIVE_RACE_POLL_MS = 1500L
        private const val IDLE_CLOUD_PROBE_INTERVAL_MS = 9_000L

        const val ACTION_START_OVERLAY = "com.chamet.autologger.action.START_OVERLAY"
        const val ACTION_START_PROJECTION = "com.chamet.autologger.action.START_PROJECTION"
        const val ACTION_CAPTURE_NOW = "com.chamet.autologger.action.CAPTURE_NOW"
        const val ACTION_SET_AUTO_CAPTURE = "com.chamet.autologger.action.SET_AUTO_CAPTURE"
        const val ACTION_SET_DEBUG_OCR = "com.chamet.autologger.action.SET_DEBUG_OCR"
        const val ACTION_STOP_SERVICE = "com.chamet.autologger.action.STOP_SERVICE"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_PROJECTION_DATA = "extra_projection_data"
        private const val EXTRA_TRIGGER_CAPTURE = "extra_trigger_capture"
        private const val EXTRA_AUTO_ENABLED = "extra_auto_enabled"
        private const val EXTRA_DEBUG_ENABLED = "extra_debug_enabled"

        fun startOverlayOnly(context: Context) {
            val intent = Intent(context, OverlayCaptureService::class.java).apply {
                action = ACTION_START_OVERLAY
            }
            context.startForegroundService(intent)
        }

        fun startWithProjection(
            context: Context,
            resultCode: Int,
            data: Intent,
            triggerImmediateCapture: Boolean = false
        ) {
            val intent = Intent(context, OverlayCaptureService::class.java).apply {
                action = ACTION_START_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, data)
                putExtra(EXTRA_TRIGGER_CAPTURE, triggerImmediateCapture)
            }
            context.startForegroundService(intent)
        }

        fun setAutoCapture(context: Context, enabled: Boolean) {
            val intent = Intent(context, OverlayCaptureService::class.java).apply {
                action = ACTION_SET_AUTO_CAPTURE
                putExtra(EXTRA_AUTO_ENABLED, enabled)
            }
            context.startService(intent)
        }

        fun setDebugOcr(context: Context, enabled: Boolean) {
            val intent = Intent(context, OverlayCaptureService::class.java).apply {
                action = ACTION_SET_DEBUG_OCR
                putExtra(EXTRA_DEBUG_ENABLED, enabled)
            }
            context.startService(intent)
        }

        fun triggerCaptureNow(context: Context) {
            val intent = Intent(context, OverlayCaptureService::class.java).apply {
                action = ACTION_CAPTURE_NOW
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, OverlayCaptureService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            context.startService(intent)
        }
    }
}
