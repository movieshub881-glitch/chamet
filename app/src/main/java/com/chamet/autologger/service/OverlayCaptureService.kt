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
import com.chamet.autologger.ai.SpeedSignal
import com.chamet.autologger.ai.council.CouncilAnalysisSnapshot
import com.chamet.autologger.ai.council.LocalAiModelId
import com.chamet.autologger.ai.council.LocalModelPrediction
import com.chamet.autologger.data.local.LoggerPreferences
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.AppGameMode
import com.chamet.autologger.domain.model.Lucky28BrainState
import com.chamet.autologger.domain.model.Lucky28FrameAnalysis
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.BitmapPreprocessor
import com.chamet.autologger.ocr.FrameStatus
import com.chamet.autologger.ocr.Lucky28SessionUpdate
import com.chamet.autologger.ocr.MlKitTextScanner
import com.chamet.autologger.ocr.NormalizedXSpan
import com.chamet.autologger.ocr.ParsedOcrFrame
import com.chamet.autologger.ocr.PodiumWinnerMatcher
import com.chamet.autologger.ocr.RaceSessionTracker
import com.chamet.autologger.ocr.SessionFrameUpdate
import com.chamet.autologger.ocr.TrackBarAnalyzer
import com.chamet.autologger.ui.MainActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private val trackBarAnalyzer: TrackBarAnalyzer by lazy { TrackBarAnalyzer() }
    private val trackBarCalibrationStore: TrackBarAnalyzer.CalibrationStore by lazy {
        TrackBarAnalyzer.CalibrationStore(this)
    }

    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isExpanded: Boolean = false
    private var isCouncilPeekExpanded: Boolean = false

    private var autoCaptureJob: Job? = null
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
    private var btnOverlayModeToggle: MaterialButton? = null
    private var btnMinimize: ImageButton? = null
    private var btnCloseOverlay: ImageButton? = null
    private var txtBrainStats: TextView? = null
    private var txtStatusBadge: TextView? = null
    private var raceHudSection: View? = null
    private var raceQuickSaveSection: View? = null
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
    private var txtCouncilBadgeP: TextView? = null
    private var txtCouncilBadgeA: TextView? = null
    private var txtCouncilBadgeE: TextView? = null
    private var txtCouncilBadgeT: TextView? = null
    private var txtCouncilBadgeB: TextView? = null
    private var txtCouncilBadgePh: TextView? = null
    private var txtCouncilBadgeF: TextView? = null
    private var txtCouncilBadgeGb: TextView? = null
    private var txtCouncilBadgeTh: TextView? = null
    private var txtCouncilBadgePL: TextView? = null
    private var txtCouncilBadgeM: TextView? = null
    private var txtCouncilJudgeTag: TextView? = null
    private var txtCouncilPeekToggle: TextView? = null
    private var councilPeekContainer: View? = null
    private var txtCouncilPeekP: TextView? = null
    private var txtCouncilPeekA: TextView? = null
    private var txtCouncilPeekE: TextView? = null
    private var txtCouncilPeekT: TextView? = null
    private var txtCouncilPeekB: TextView? = null
    private var txtCouncilPeekPh: TextView? = null
    private var txtCouncilPeekF: TextView? = null
    private var txtCouncilPeekGb: TextView? = null
    private var txtCouncilPeekTh: TextView? = null
    private var txtCouncilPeekPL: TextView? = null
    private var txtCouncilPeekM: TextView? = null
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

    // Lucky 28 overlay views
    private var lucky28HudSection: View? = null
    private var lucky28QuickFooter: View? = null
    private var txtL28Meta: TextView? = null
    private var btnL28ResetRound: MaterialButton? = null
    private var txtL28RedNumbers: TextView? = null
    private var txtL28ConfidenceEdge: TextView? = null
    private var txtL28EdgeSummary: TextView? = null
    private var l28Top8Grid: View? = null
    private var l28PickViews: List<TextView?> = emptyList()
    private var txtL28ResultBanner: TextView? = null
    private var btnL28CopyTop8: MaterialButton? = null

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

        val initialMode = app.preferences.gameMode
        val initialResolved = if (initialMode == AppGameMode.LUCKY_28) AppGameMode.LUCKY_28 else AppGameMode.RACE
        OverlayStateBus.update {
            it.copy(
                isServiceRunning = true,
                isDebugOcrEnabled = app.preferences.debugOcrOverlayEnabled,
                gameMode = initialMode,
                resolvedActiveGameMode = initialResolved,
                statusMessage = if (initialResolved == AppGameMode.LUCKY_28) {
                    "Lucky 28 (0-27) Ready — red-line exclusion ON"
                } else {
                    "11-AI Stacking Judge active"
                },
                activeProviderBadge = "11-AI Council",
                activeModelId = "Stacking Judge"
            )
        }

        observeBrainState()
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

            ACTION_SET_GAME_MODE -> {
                val modeName = intent?.getStringExtra(EXTRA_GAME_MODE)
                val mode = AppGameMode.entries.firstOrNull { it.name == modeName } ?: AppGameMode.AUTO
                setGameMode(mode)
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
        lifecycleScope.launch {
            app.repository.observeLucky28BrainState().collect { l28Brain ->
                OverlayStateBus.update { it.copy(lucky28BrainState = l28Brain) }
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
        if (state.resolvedActiveGameMode == AppGameMode.LUCKY_28) {
            append(if (state.isAutoCaptureEnabled) "L28 Auto 1.2s ON" else "L28 Tap bubble")
            append(
                String.format(
                    Locale.US,
                    " • Top8 %.1f%%",
                    state.lucky28BrainState.top8AccuracyPercent
                )
            )
            state.lucky28Prediction?.let { pred ->
                val topNums = pred.predictedNumbers.take(4).joinToString(",")
                append(" • [$topNums] • R:${pred.roundRedExcluded.size}")
            }
            return@buildString
        }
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
                    statusMessage = "Ready — tap bubble or enable Auto"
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

    private fun setGameMode(mode: AppGameMode) {
        app.preferences.gameMode = mode
        OverlayStateBus.update { prev ->
            val resolved = when (mode) {
                AppGameMode.RACE -> AppGameMode.RACE
                AppGameMode.LUCKY_28 -> AppGameMode.LUCKY_28
                AppGameMode.AUTO -> prev.resolvedActiveGameMode
            }
            prev.copy(
                gameMode = mode,
                resolvedActiveGameMode = resolved,
                statusMessage = "Mode: ${mode.displayName}"
            )
        }
        refreshOverlayUi()
        updateNotification()
    }

    private fun cycleGameMode() {
        val next = app.preferences.gameMode.next()
        setGameMode(next)
    }

    private fun setAutoCaptureEnabled(enabled: Boolean) {
        if (enabled && !screenCaptureController.isActive) {
            app.preferences.autoCaptureEnabled = false
            OverlayStateBus.update {
                it.copy(
                    isAutoCaptureEnabled = false,
                    statusMessage = "Grant screen capture to enable Auto"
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
                statusMessage = if (enabled) "Auto-capture active" else "Auto-capture paused"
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
                    val isLucky28Active = st.gameMode == AppGameMode.LUCKY_28 ||
                        st.resolvedActiveGameMode == AppGameMode.LUCKY_28
                    val isWaitingForRaceEnd = st.activeTrack != null &&
                        st.activeLineup.size == 3 &&
                        st.detectedWinner == null &&
                        st.status != FrameStatus.ROUND_LOGGED &&
                        st.status != FrameStatus.ALREADY_LOGGED_DUPLICATE
                    val targetCadenceMs = when {
                        isLucky28Active -> minOf(baseIntervalMs, ACTIVE_LUCKY28_POLL_MS)
                        isWaitingForRaceEnd -> minOf(baseIntervalMs, ACTIVE_RACE_POLL_MS)
                        else -> baseIntervalMs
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

    private sealed class PipelineOutcome {
        data class Race(val update: SessionFrameUpdate) : PipelineOutcome()
        data class Lucky28(val update: Lucky28SessionUpdate) : PipelineOutcome()
    }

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
                var lastOutcome: PipelineOutcome? = null

                for (pass in 1..framesToScan) {
                    val overlayBounds = withContext(Dispatchers.Main) {
                        getVisibleOverlayScreenRect()
                    }
                    val rawBitmap = screenCaptureController.captureBitmap(timeoutMs = 750L)

                    if (rawBitmap == null) {
                        if (!isAutoCapture && pass == 1 && lastOutcome == null) {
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

                    val outcome = processSingleBitmapInMemory(
                        rawBitmap = rawBitmap,
                        isAutoCapture = isAutoCapture,
                        overlayBoundsInScreen = overlayBounds
                    )
                    lastOutcome = outcome

                    val shouldBreakEarly = when (outcome) {
                        is PipelineOutcome.Race -> outcome.update.status == FrameStatus.ROUND_LOGGED
                        is PipelineOutcome.Lucky28 -> outcome.update.loggedRound != null
                    }
                    if (shouldBreakEarly) {
                        break
                    }

                    if (pass < framesToScan) {
                        delay(110L)
                    }
                }

                lastOutcome?.let { outcome ->
                    val nowMillis = System.currentTimeMillis()
                    val timeStr = RaceSessionTracker.formatTimestamp(nowMillis)
                    when (outcome) {
                        is PipelineOutcome.Race -> applySessionUpdate(outcome.update, timeStr)
                        is PipelineOutcome.Lucky28 -> applyLucky28SessionUpdate(outcome.update, timeStr)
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
    ): PipelineOutcome {
        var framePair: BitmapPreprocessor.PreparedFramePair? = null
        try {
            val rawHeight = rawBitmap.height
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
            val selectedMode = app.preferences.gameMode

            val document = textScanner.recognizeDocument(ocrBitmap)

            // Check Lucky 28 mode (explicit or auto-detected)
            if (selectedMode != AppGameMode.RACE) {
                val cachedL28Geom = synchronized(app.lucky28SessionTracker) {
                    app.lucky28SessionTracker.getCachedGeometryFor(colorBitmap.width, colorBitmap.height)
                }
                var l28Meta = withContext(Dispatchers.Default) {
                    app.lucky28OcrParser.parse(document, cachedL28Geom)
                }

                // Fallback OCR on raw un-contrasted bitmap if result banner or grid was missed
                if (useContrast && ocrBitmap !== colorBitmap &&
                    (!l28Meta.isLucky28Screen || (l28Meta.isLucky28Screen && !l28Meta.isResultScreenVisible && !l28Meta.isBettingGridVisible))
                ) {
                    val rawDoc = textScanner.recognizeDocument(colorBitmap)
                    val rawL28 = withContext(Dispatchers.Default) {
                        app.lucky28OcrParser.parse(rawDoc, cachedL28Geom)
                    }
                    if (rawL28.isResultScreenVisible ||
                        (rawL28.isBettingGridVisible && !l28Meta.isBettingGridVisible) ||
                        (rawL28.gridConfidencePercent > l28Meta.gridConfidencePercent)
                    ) {
                        l28Meta = rawL28
                    }
                }

                val shouldRunLucky28 = selectedMode == AppGameMode.LUCKY_28 ||
                    l28Meta.isLucky28Screen ||
                    (selectedMode == AppGameMode.AUTO &&
                        OverlayStateBus.state.value.resolvedActiveGameMode == AppGameMode.LUCKY_28 &&
                        document.blocks.isEmpty())

                if (shouldRunLucky28) {
                    val gridScan = if (l28Meta.isBettingGridVisible && l28Meta.gridGeometry != null && !colorBitmap.isRecycled) {
                        withContext(Dispatchers.Default) {
                            app.lucky28GridAnalyzer.analyzeBitmap(
                                bitmap = colorBitmap,
                                geometry = l28Meta.gridGeometry!!,
                                maskedRect = maskedBounds
                            )
                        }
                    } else {
                        null
                    }

                    val frameAnalysis = Lucky28FrameAnalysis(
                        isLucky28Screen = l28Meta.isLucky28Screen,
                        isBettingGridVisible = l28Meta.isBettingGridVisible,
                        isResultScreenVisible = l28Meta.isResultScreenVisible,
                        countdownSeconds = l28Meta.countdownSeconds,
                        playerCount = l28Meta.playerCount,
                        poolDiamonds = l28Meta.poolDiamonds,
                        roomTier = l28Meta.roomTier,
                        cells = gridScan?.cells.orEmpty(),
                        liveRedNumbers = gridScan?.liveRedNumbers.orEmpty(),
                        resultDigits = l28Meta.resultDigits,
                        resultSum = l28Meta.resultSum,
                        resultTags = l28Meta.resultTags,
                        winnersCount = l28Meta.winnersCount,
                        gridConfidencePercent = l28Meta.gridConfidencePercent,
                        gridGeometry = l28Meta.gridGeometry,
                        diagnosticSummary = buildString {
                            append(l28Meta.debugSummary)
                            if (gridScan != null) {
                                append(" | Bars=${gridScan.visibleBarCount} LiveRed=${gridScan.liveRedNumbers.sorted()}")
                            }
                        },
                        rawOcrText = l28Meta.rawText
                    )

                    val l28History = withContext(Dispatchers.IO) {
                        app.repository.getLucky28RoundsOnce()
                    }
                    val l28Brain = withContext(Dispatchers.IO) {
                        app.repository.getLucky28BrainStateOnce()
                    }
                    val now = System.currentTimeMillis()
                    val l28Update = withContext(Dispatchers.Default) {
                        synchronized(app.lucky28SessionTracker) {
                            app.lucky28SessionTracker.processFrame(
                                frame = frameAnalysis,
                                frameWidth = colorBitmap.width,
                                frameHeight = colorBitmap.height,
                                history = l28History,
                                brainState = l28Brain,
                                nowMillis = now
                            )
                        }
                    }
                    if (l28Update.loggedRound != null) {
                        withContext(Dispatchers.IO) {
                            app.repository.insertLucky28Round(l28Update.loggedRound)
                        }
                    }
                    if (l28Update.updatedBrainState != null) {
                        withContext(Dispatchers.IO) {
                            app.repository.saveLucky28BrainState(l28Update.updatedBrainState)
                        }
                    }
                    return PipelineOutcome.Lucky28(l28Update)
                }
            }

            // Race Mode Pipeline (existing)
            val knownLineupForParse = synchronized(app.sessionTracker) {
                app.sessionTracker.getLineupForWinnerResolution()
            }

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

            // Analyze track progress bar on colorBitmap in memory (analyzeBitmap immediately recycles colorBitmap)
            val trackBarResult = withContext(Dispatchers.Default) {
                if (colorBitmap.isRecycled) {
                    null
                } else {
                    val rawCal = trackBarCalibrationStore.load()
                    val topCropRatio = if (rawHeight >= 400) 0.02f else 0f
                    val remainingRatio = (1f - topCropRatio).coerceAtLeast(0.5f)
                    val adjTop = ((rawCal.topYFraction - topCropRatio) / remainingRatio).coerceIn(0f, 0.90f)
                    val adjBot = ((rawCal.bottomYFraction - topCropRatio) / remainingRatio)
                        .coerceIn(adjTop + 0.01f, 1f)
                    val adjustedCal = rawCal.copy(topYFraction = adjTop, bottomYFraction = adjBot).sanitized
                    val calSpanW = (adjustedCal.rightXFraction - adjustedCal.leftXFraction).coerceAtLeast(0.05f)
                    val localUnknownSpans = parsed.trackBarUnknownSpans.mapNotNull { span ->
                        val s = ((span.startFraction - adjustedCal.leftXFraction) / calSpanW).coerceIn(0f, 1f)
                        val e = ((span.endFraction - adjustedCal.leftXFraction) / calSpanW).coerceIn(0f, 1f)
                        if (e - s > 0.01f) NormalizedXSpan(s, e) else null
                    }
                    val maskRect = maskedBounds?.let { Rect(it.left, it.top, it.right, it.bottom) }
                    trackBarAnalyzer.analyzeBitmap(
                        bitmap = colorBitmap,
                        calibration = adjustedCal,
                        unknownOcrSpans = localUnknownSpans,
                        ocrContainsUnknownText = parsed.ocrContainsUnknownQuestionMarks,
                        maskedRectInBitmap = maskRect
                    )
                }
            }

            if (trackBarResult != null && !trackBarResult.isDiscarded) {
                parsed = parsed.copy(
                    debugSummary = "${parsed.debugSummary} | Bar=${trackBarResult.toFormattedSummary()}"
                )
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
            val speedMatrix = withContext(Dispatchers.IO) {
                app.repository.getSpeedMatrixOnce()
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
                        nowMillis = now,
                        trackBarAnalysis = trackBarResult,
                        speedMatrix = speedMatrix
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

            return PipelineOutcome.Race(update)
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
        lifecycleScope.launch {
            val history = withContext(Dispatchers.IO) { app.repository.getAllRoundsOnce() }
            val brain = withContext(Dispatchers.IO) { app.repository.getAiBrainStateOnce() }
            val speedMatrix = withContext(Dispatchers.IO) { app.repository.getSpeedMatrixOnce() }
            val update = withContext(Dispatchers.Default) {
                synchronized(app.sessionTracker) {
                    app.sessionTracker.applyManualOverride(
                        track = track,
                        slot = slot,
                        lineup = lineup,
                        history = history,
                        brainState = brain,
                        speedMatrix = speedMatrix
                    )
                }
            }
            applySessionUpdate(update, RaceSessionTracker.formatTimestamp(System.currentTimeMillis()))
        }
    }

    private fun quickSaveWinner(carIndex: Int) {
        val lineup = OverlayStateBus.state.value.activeLineup
        val winner = lineup.getOrNull(carIndex) ?: return

        lifecycleScope.launch {
            val history = withContext(Dispatchers.IO) { app.repository.getAllRoundsOnce() }
            val brain = withContext(Dispatchers.IO) { app.repository.getAiBrainStateOnce() }
            val speedMatrix = withContext(Dispatchers.IO) { app.repository.getSpeedMatrixOnce() }
            val update = withContext(Dispatchers.Default) {
                synchronized(app.sessionTracker) {
                    app.sessionTracker.logManualWinner(
                        winner = winner,
                        history = history,
                        brainState = brain,
                        speedMatrix = speedMatrix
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
            val resolvedProvider = update.prediction?.providerName ?: "11-AI Council"
            val resolvedModel = update.prediction?.providerModel?.takeIf { it.isNotBlank() } ?: "Stacking Judge"
            val nextCouncil = when {
                update.councilSnapshot != null -> update.councilSnapshot
                update.status == FrameStatus.PENDING_CONSENSUS -> null
                else -> prev.councilSnapshot?.takeIf {
                    update.activeTrack != null &&
                        it.trackType == update.activeTrack &&
                        it.trackSlot == (update.activeSlot ?: 1) &&
                        it.lineup.toSet() == update.activeLineup.toSet()
                }
            }
            val calPred = update.calibratedPrediction
            val hiddenPred = update.hiddenTrackPrediction
            val barMixText = update.trackBarAnalysis
                ?.takeUnless { it.isDiscarded }
                ?.toFormattedSummary()
                .orEmpty()
            val speedProbs = calPred?.carEvaluations?.associate { it.vehicle to it.speedProbPercent }
                ?: emptyMap()
            val speedScoreMap = calPred?.carEvaluations?.associate { it.vehicle to it.effectiveSpeed }
                ?: emptyMap()

            prev.copy(
                isScanning = false,
                resolvedActiveGameMode = AppGameMode.RACE,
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
                visionInsightText = calPred?.reason?.ifBlank { null }
                    ?: update.prediction?.visionReason.orEmpty(),
                trackMixFormatted = barMixText,
                hiddenTrackSummary = hiddenPred?.dominantScenarioLabel.orEmpty(),
                speedSignal = calPred?.confidenceLabel.orEmpty(),
                speedStatusPill = calPred?.shortStatusPill.orEmpty(),
                isSkipSignal = calPred?.signal == SpeedSignal.SKIP,
                oddsByVehicle = update.oddsByVehicle,
                speedCarProbabilities = speedProbs,
                speedScores = speedScoreMap,
                hiddenTrackPrediction = hiddenPred,
                calibratedPrediction = calPred
            )
        }
        refreshOverlayUi()
        updateNotification()
    }

    private fun applyLucky28SessionUpdate(update: Lucky28SessionUpdate, timeStr: String) {
        OverlayStateBus.update { prev ->
            prev.copy(
                isScanning = false,
                resolvedActiveGameMode = AppGameMode.LUCKY_28,
                statusMessage = update.statusMessage,
                lucky28Frame = update.frameAnalysis,
                lucky28Prediction = update.prediction ?: prev.lucky28Prediction.takeIf { !update.isRoundCompleted },
                lucky28RoundRedNumbers = update.roundRedNumbers,
                lucky28LiveRedNumbers = update.liveRedNumbers,
                lucky28LastLoggedRound = update.loggedRound ?: prev.lucky28LastLoggedRound.takeIf { update.isRoundCompleted },
                lucky28BrainState = update.updatedBrainState ?: prev.lucky28BrainState,
                lucky28CapturedFramesInRound = update.capturedFramesInRound,
                ocrConfidencePercent = update.frameAnalysis.gridConfidencePercent,
                rawOcrDebugText = update.frameAnalysis.rawOcrText,
                cleanedOcrDebugText = update.frameAnalysis.diagnosticSummary,
                lastCaptureTimeFormatted = timeStr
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
        btnOverlayModeToggle = view.findViewById(R.id.btnOverlayModeToggle)
        btnMinimize = view.findViewById(R.id.btnOverlayMinimize)
        btnCloseOverlay = view.findViewById(R.id.btnOverlayClose)
        txtBrainStats = view.findViewById(R.id.txtOverlayBrainStats)
        txtStatusBadge = view.findViewById(R.id.txtOverlayStatus)
        raceHudSection = view.findViewById(R.id.raceHudSection)
        raceQuickSaveSection = view.findViewById(R.id.raceQuickSaveSection)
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
        txtCouncilBadgeP = view.findViewById(R.id.txtCouncilBadgeP)
        txtCouncilBadgeA = view.findViewById(R.id.txtCouncilBadgeA)
        txtCouncilBadgeE = view.findViewById(R.id.txtCouncilBadgeE)
        txtCouncilBadgeT = view.findViewById(R.id.txtCouncilBadgeT)
        txtCouncilBadgeB = view.findViewById(R.id.txtCouncilBadgeB)
        txtCouncilBadgePh = view.findViewById(R.id.txtCouncilBadgePh)
        txtCouncilBadgeF = view.findViewById(R.id.txtCouncilBadgeF)
        txtCouncilBadgeGb = view.findViewById(R.id.txtCouncilBadgeGb)
        txtCouncilBadgeTh = view.findViewById(R.id.txtCouncilBadgeTh)
        txtCouncilBadgePL = view.findViewById(R.id.txtCouncilBadgePL)
        txtCouncilBadgeM = view.findViewById(R.id.txtCouncilBadgeM)
        txtCouncilJudgeTag = view.findViewById(R.id.txtCouncilJudgeTag)
        txtCouncilPeekToggle = view.findViewById(R.id.txtCouncilPeekToggle)
        councilPeekContainer = view.findViewById(R.id.councilPeekContainer)
        txtCouncilPeekP = view.findViewById(R.id.txtCouncilPeekP)
        txtCouncilPeekA = view.findViewById(R.id.txtCouncilPeekA)
        txtCouncilPeekE = view.findViewById(R.id.txtCouncilPeekE)
        txtCouncilPeekT = view.findViewById(R.id.txtCouncilPeekT)
        txtCouncilPeekB = view.findViewById(R.id.txtCouncilPeekB)
        txtCouncilPeekPh = view.findViewById(R.id.txtCouncilPeekPh)
        txtCouncilPeekF = view.findViewById(R.id.txtCouncilPeekF)
        txtCouncilPeekGb = view.findViewById(R.id.txtCouncilPeekGb)
        txtCouncilPeekTh = view.findViewById(R.id.txtCouncilPeekTh)
        txtCouncilPeekPL = view.findViewById(R.id.txtCouncilPeekPL)
        txtCouncilPeekM = view.findViewById(R.id.txtCouncilPeekM)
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

        // Lucky 28 bindings
        lucky28HudSection = view.findViewById(R.id.lucky28HudSection)
        lucky28QuickFooter = view.findViewById(R.id.lucky28QuickFooter)
        txtL28Meta = view.findViewById(R.id.txtL28Meta)
        btnL28ResetRound = view.findViewById(R.id.btnL28ResetRound)
        txtL28RedNumbers = view.findViewById(R.id.txtL28RedNumbers)
        txtL28ConfidenceEdge = view.findViewById(R.id.txtL28ConfidenceEdge)
        txtL28EdgeSummary = view.findViewById(R.id.txtL28EdgeSummary)
        l28Top8Grid = view.findViewById(R.id.l28Top8Grid)
        l28PickViews = listOf(
            view.findViewById(R.id.txtL28Pick1),
            view.findViewById(R.id.txtL28Pick2),
            view.findViewById(R.id.txtL28Pick3),
            view.findViewById(R.id.txtL28Pick4),
            view.findViewById(R.id.txtL28Pick5),
            view.findViewById(R.id.txtL28Pick6),
            view.findViewById(R.id.txtL28Pick7),
            view.findViewById(R.id.txtL28Pick8)
        )
        txtL28ResultBanner = view.findViewById(R.id.txtL28ResultBanner)
        btnL28CopyTop8 = view.findViewById(R.id.btnL28CopyTop8)

        btnOverlayModeToggle?.setOnClickListener { cycleGameMode() }
        btnL28ResetRound?.setOnClickListener {
            synchronized(app.lucky28SessionTracker) {
                app.lucky28SessionTracker.resetRound()
            }
            OverlayStateBus.update {
                it.copy(
                    statusMessage = "L28 Round reset — scanning fresh red marks",
                    lucky28Prediction = null,
                    lucky28RoundRedNumbers = emptyList(),
                    lucky28LiveRedNumbers = emptyList(),
                    lucky28LastLoggedRound = null,
                    lucky28CapturedFramesInRound = 0
                )
            }
            refreshOverlayUi()
            updateNotification()
        }
        btnL28CopyTop8?.setOnClickListener {
            val st = OverlayStateBus.state.value
            val pred = st.lucky28Prediction
            val text = if (pred != null) {
                "Top 8: ${pred.predictedNumbers.joinToString(", ")}\nExcluded Red: ${pred.roundRedExcluded.joinToString(", ")}"
            } else {
                "No Lucky 28 predictions yet"
            }
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Lucky28Top8", text))
                Toast.makeText(this, "Copied Lucky 28 Top 8", Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
        }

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
        val isLucky28Mode = state.resolvedActiveGameMode == AppGameMode.LUCKY_28

        setVisibilityIfChanged(bubbleContainer, if (isExpanded) View.GONE else View.VISIBLE)
        setVisibilityIfChanged(hudContainer, if (isExpanded) View.VISIBLE else View.GONE)

        val modeLabel = when (state.gameMode) {
            AppGameMode.AUTO -> if (isLucky28Mode) "AUTO:L28" else "AUTO"
            AppGameMode.RACE -> "RACE"
            AppGameMode.LUCKY_28 -> "L28"
        }
        setButtonTextIfChanged(btnOverlayModeToggle, modeLabel)

        val calPred = state.calibratedPrediction
        val topPick = state.prediction?.topPick
        val l28Pred = state.lucky28Prediction
        val bubbleText = when {
            isLucky28Mode && l28Pred != null && l28Pred.top8Predictions.isNotEmpty() -> {
                val p1 = l28Pred.top8Predictions.getOrNull(0)?.number?.toString() ?: "-"
                val p2 = l28Pred.top8Predictions.getOrNull(1)?.number?.toString() ?: "-"
                "$p1•$p2\nR:${l28Pred.roundRedExcluded.size}"
            }
            isLucky28Mode && state.isAutoCaptureEnabled -> "L28\n1.2s"
            isLucky28Mode -> "L28\n0-27"
            calPred != null && calPred.signal == SpeedSignal.SKIP -> "SKIP\nBET"
            calPred != null && calPred.recommendedPick != null -> String.format(
                Locale.US,
                "%s\n%.0f%%",
                calPred.recommendedPick.name.take(5),
                calPred.probabilityFor(calPred.recommendedPick)
            )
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

        val brainStatsStr = if (isLucky28Mode) {
            val l28B = state.lucky28BrainState
            String.format(
                Locale.US,
                "L28 Top8: %.1f%% (%d/%d) | Top1: %.1f%% | Stk: %d",
                l28B.top8AccuracyPercent,
                l28B.top8HitCount,
                l28B.evaluatedCount,
                l28B.top1AccuracyPercent,
                l28B.currentStreak
            )
        } else {
            String.format(
                Locale.US,
                "Acc: %.1f%%  |  Streak: %d  |  Eval: %d",
                brain.accuracyPercent,
                brain.currentStreak,
                brain.evaluatedCount
            )
        }
        setTextIfChanged(txtBrainStats, brainStatsStr)
        setTextIfChanged(txtStatusBadge, state.statusMessage)

        setVisibilityIfChanged(raceHudSection, if (isLucky28Mode) View.GONE else View.VISIBLE)
        setVisibilityIfChanged(raceQuickSaveSection, if (isLucky28Mode) View.GONE else View.VISIBLE)
        setVisibilityIfChanged(lucky28HudSection, if (isLucky28Mode) View.VISIBLE else View.GONE)
        setVisibilityIfChanged(lucky28QuickFooter, if (isLucky28Mode) View.VISIBLE else View.GONE)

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

        if (isLucky28Mode) {
            bindLucky28HudSection(state)
            return
        }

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

        bindPredictionRows(
            state = state,
            prediction = state.prediction,
            councilSnapshot = state.councilSnapshot,
            visionInsight = state.visionInsightText
        )
    }

    private fun bindLucky28HudSection(state: OverlayServiceState) {
        val frame = state.lucky28Frame
        val pred = state.lucky28Prediction
        val redList = state.lucky28RoundRedNumbers

        val timerStr = frame?.countdownSeconds?.let { "${it}s" } ?: "--"
        val poolStr = frame?.poolDiamonds?.let { formatCompactPool(it) } ?: "--"
        setTextIfChanged(
            txtL28Meta,
            "Timer: $timerStr | Pool: $poolStr | Frames: ${state.lucky28CapturedFramesInRound}"
        )

        val redDisplay = if (redList.isEmpty()) {
            "None detected yet (0 excluded)"
        } else {
            "Round Red (${redList.size}): ${redList.joinToString(", ")}"
        }
        setTextIfChanged(txtL28RedNumbers, redDisplay)

        if (pred != null && pred.top8Predictions.isNotEmpty()) {
            setTextIfChanged(txtL28ConfidenceEdge, "${pred.confidenceLabel} • ${pred.top8Predictions.size} picks")
            setTextIfChanged(txtL28EdgeSummary, pred.summaryLine)
            setVisibilityIfChanged(l28Top8Grid, View.VISIBLE)
            l28PickViews.forEachIndexed { idx, tv ->
                val item = pred.top8Predictions.getOrNull(idx)
                if (item != null) {
                    setVisibilityIfChanged(tv, View.VISIBLE)
                    setTextIfChanged(
                        tv,
                        String.format(Locale.US, "#%d [%d]", idx + 1, item.number)
                    )
                } else {
                    setVisibilityIfChanged(tv, View.INVISIBLE)
                }
            }
        } else {
            setTextIfChanged(txtL28ConfidenceEdge, "IDLE")
            setTextIfChanged(
                txtL28EdgeSummary,
                "Open Lucky 28 game (0-27) & tap Capture or enable Auto 1.2s."
            )
            setVisibilityIfChanged(l28Top8Grid, View.GONE)
        }

        val lastLogged = state.lucky28LastLoggedRound
        if (lastLogged != null) {
            setVisibilityIfChanged(txtL28ResultBanner, View.VISIBLE)
            setTextIfChanged(
                txtL28ResultBanner,
                "RESULT: ${lastLogged.digitsEquation} (${lastLogged.sideTag}/${lastLogged.parityTag}) • ${lastLogged.hitMissStatus}"
            )
        } else {
            setVisibilityIfChanged(txtL28ResultBanner, View.GONE)
        }
    }

    private fun formatCompactPool(pool: Long): String = when {
        pool >= 1_000_000L -> String.format(Locale.US, "%.1fM", pool / 1_000_000.0)
        pool >= 1_000L -> String.format(Locale.US, "%.0fK", pool / 1_000.0)
        else -> pool.toString()
    }

    private fun bindPredictionRows(
        state: OverlayServiceState,
        prediction: AiPredictionResult?,
        councilSnapshot: CouncilAnalysisSnapshot?,
        visionInsight: String
    ) {
        bindCouncilHudStrip(councilSnapshot)

        val calPred = state.calibratedPrediction
        if (calPred != null && calPred.carEvaluations.isNotEmpty()) {
            val pickBadgeText = if (calPred.signal == SpeedSignal.SKIP || calPred.recommendedPick == null) {
                "SKIP • Tight / Low Edge"
            } else {
                String.format(
                    Locale.US,
                    "★ Pick: %s (%.0f%% • Spd %.0f)",
                    calPred.recommendedPick.name,
                    calPred.probabilityFor(calPred.recommendedPick),
                    calPred.carEvaluations.first().effectiveSpeed
                )
            }
            val pickBadgeColorRes = when (calPred.signal) {
                SpeedSignal.HIGH_CONFIDENCE -> R.color.accent_emerald
                SpeedSignal.UPSET_ALERT -> R.color.accent_amber
                SpeedSignal.SKIP -> R.color.accent_rose
            }
            setTextIfChanged(txtTopPickBadge, pickBadgeText)
            setTextColorIfChanged(
                txtTopPickBadge,
                androidx.core.content.ContextCompat.getColor(this, pickBadgeColorRes)
            )
            setTextIfChanged(txtConfidenceBadge, calPred.shortStatusPill)
            setTextColorIfChanged(
                txtConfidenceBadge,
                androidx.core.content.ContextCompat.getColor(this, pickBadgeColorRes)
            )

            val trackHint = state.hiddenTrackSummary.ifBlank { state.trackMixFormatted }
            val reasonLine = buildString {
                if (trackHint.isNotBlank()) {
                    append(trackHint)
                    append(" • ")
                }
                append(calPred.reason.ifBlank { visionInsight })
            }.trim()
            if (reasonLine.isNotBlank()) {
                setVisibilityIfChanged(txtVisionReason, View.VISIBLE)
                setTextIfChanged(txtVisionReason, reasonLine)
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
                val eval = calPred.carEvaluations.getOrNull(index)
                if (eval == null) {
                    setVisibilityIfChanged(holder.row, View.GONE)
                } else {
                    setVisibilityIfChanged(holder.row, View.VISIBLE)
                    setTextIfChanged(holder.name, "#${index + 1} ${eval.vehicle.name}")
                    setTextIfChanged(
                        holder.pct,
                        String.format(Locale.US, "%.1f%%", eval.speedProbPercent)
                    )
                    val oddsPart = eval.ocrOdds?.let {
                        String.format(Locale.US, " | %.2fx (%+.0f%%)", it, eval.edgePercent ?: 0.0)
                    }.orEmpty()
                    setTextIfChanged(
                        holder.reason,
                        String.format(
                            Locale.US,
                            "Spd %.0f • Cal %.0f%%%s",
                            eval.effectiveSpeed,
                            eval.calibratedProbPercent,
                            oddsPart
                        )
                    )
                    setProgressIfChanged(holder.bar, eval.speedProbPercent.toInt().coerceIn(0, 100))
                }
            }
            return
        }

        if (prediction == null || prediction.predictions.isEmpty()) {
            setTextIfChanged(txtTopPickBadge, "AI Prediction")
            setTextColorIfChanged(
                txtTopPickBadge,
                androidx.core.content.ContextCompat.getColor(this, R.color.accent_emerald)
            )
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
        setTextColorIfChanged(
            txtTopPickBadge,
            androidx.core.content.ContextCompat.getColor(this, R.color.accent_emerald)
        )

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
        val modelsById = snapshot?.models?.associateBy { it.modelId }
        val finalPick = snapshot?.consensus?.finalPick

        val badgeSlots = listOf(
            LocalAiModelId.PATTERN_BOT to txtCouncilBadgeP,
            LocalAiModelId.ADAPT_BOT to txtCouncilBadgeA,
            LocalAiModelId.ELO_BOT to txtCouncilBadgeE,
            LocalAiModelId.TREND_BOT to txtCouncilBadgeT,
            LocalAiModelId.BAYES_BOT to txtCouncilBadgeB,
            LocalAiModelId.PHYSICS_BOT to txtCouncilBadgePh,
            LocalAiModelId.FOREST_BOT to txtCouncilBadgeF,
            LocalAiModelId.BOOST_BOT to txtCouncilBadgeGb,
            LocalAiModelId.THOMPSON_BOT to txtCouncilBadgeTh,
            LocalAiModelId.PLACKETT_BOT to txtCouncilBadgePL,
            LocalAiModelId.MARKOV_BOT to txtCouncilBadgeM
        )

        for ((modelId, badgeView) in badgeSlots) {
            val modelPred = modelsById?.get(modelId)
            val (bgRes, colorRes) = when {
                modelPred == null -> R.drawable.bg_council_pill_muted to R.color.text_muted
                finalPick != null && modelPred.topPick == finalPick ->
                    R.drawable.bg_council_pill_green to R.color.accent_emerald
                else -> R.drawable.bg_council_pill_amber to R.color.accent_amber
            }
            setBackgroundResourceIfChanged(badgeView, bgRes)
            setTextColorIfChanged(
                badgeView,
                androidx.core.content.ContextCompat.getColor(this, colorRes)
            )
        }

        val toggleLabel = when {
            isCouncilPeekExpanded -> "▴ Hide"
            snapshot != null -> "▾ (${snapshot.consensus.agreementShortLabel})"
            else -> "▾ 11-AI"
        }
        setTextIfChanged(txtCouncilPeekToggle, toggleLabel)

        val judgeLabel = snapshot?.consensus?.stackingJudgeNote?.takeIf { it.isNotBlank() }
            ?: "Stacking Judge"
        setTextIfChanged(txtCouncilJudgeTag, judgeLabel)

        setVisibilityIfChanged(
            councilPeekContainer,
            if (isCouncilPeekExpanded) View.VISIBLE else View.GONE
        )
        if (!isCouncilPeekExpanded) return

        val peekRows = listOf(
            LocalAiModelId.PATTERN_BOT to txtCouncilPeekP,
            LocalAiModelId.ADAPT_BOT to txtCouncilPeekA,
            LocalAiModelId.ELO_BOT to txtCouncilPeekE,
            LocalAiModelId.TREND_BOT to txtCouncilPeekT,
            LocalAiModelId.BAYES_BOT to txtCouncilPeekB,
            LocalAiModelId.PHYSICS_BOT to txtCouncilPeekPh,
            LocalAiModelId.FOREST_BOT to txtCouncilPeekF,
            LocalAiModelId.BOOST_BOT to txtCouncilPeekGb,
            LocalAiModelId.THOMPSON_BOT to txtCouncilPeekTh,
            LocalAiModelId.PLACKETT_BOT to txtCouncilPeekPL,
            LocalAiModelId.MARKOV_BOT to txtCouncilPeekM
        )

        for ((modelId, peekView) in peekRows) {
            setVisibilityIfChanged(peekView, View.VISIBLE)
            val modelPred = modelsById?.get(modelId)
            val (rowText, colorRes) = formatPeekLine(modelId, modelPred, finalPick)
            setTextIfChanged(peekView, rowText)
            setTextColorIfChanged(
                peekView,
                androidx.core.content.ContextCompat.getColor(this, colorRes)
            )
        }
    }

    private fun formatPeekLine(
        modelId: LocalAiModelId,
        modelPred: LocalModelPrediction?,
        finalPick: VehicleType?
    ): Pair<String, Int> {
        if (modelPred == null) {
            return "${modelId.shortCode} • ${modelId.displayName}: Standby (${modelId.specialty})" to R.color.text_muted
        }
        val pct = modelPred.probabilities[modelPred.topPick] ?: 0.0
        val msLabel = if (modelPred.computeTimeMs <= 0L) "<1ms" else "${modelPred.computeTimeMs}ms"
        val accPart = if (modelPred.historicalEvaluated > 0 && modelPred.historicalAccuracyPercent != null) {
            String.format(Locale.US, " [%.0f%%]", modelPred.historicalAccuracyPercent)
        } else {
            ""
        }
        val line = String.format(
            Locale.US,
            "%s • %s (%s%s): %s %.0f%% • %s",
            modelId.shortCode,
            modelId.displayName,
            msLabel,
            accPart,
            modelPred.topPick.name,
            pct,
            modelPred.reason
        )
        val colorRes = if (finalPick != null && modelPred.topPick == finalPick) {
            R.color.accent_emerald
        } else {
            R.color.accent_amber
        }
        return line to colorRes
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
        private const val ACTIVE_LUCKY28_POLL_MS = 1200L

        const val ACTION_START_OVERLAY = "com.chamet.autologger.action.START_OVERLAY"
        const val ACTION_START_PROJECTION = "com.chamet.autologger.action.START_PROJECTION"
        const val ACTION_CAPTURE_NOW = "com.chamet.autologger.action.CAPTURE_NOW"
        const val ACTION_SET_AUTO_CAPTURE = "com.chamet.autologger.action.SET_AUTO_CAPTURE"
        const val ACTION_SET_DEBUG_OCR = "com.chamet.autologger.action.SET_DEBUG_OCR"
        const val ACTION_SET_GAME_MODE = "com.chamet.autologger.action.SET_GAME_MODE"
        const val ACTION_STOP_SERVICE = "com.chamet.autologger.action.STOP_SERVICE"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_PROJECTION_DATA = "extra_projection_data"
        private const val EXTRA_TRIGGER_CAPTURE = "extra_trigger_capture"
        private const val EXTRA_AUTO_ENABLED = "extra_auto_enabled"
        private const val EXTRA_DEBUG_ENABLED = "extra_debug_enabled"
        private const val EXTRA_GAME_MODE = "extra_game_mode"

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

        fun setGameMode(context: Context, mode: AppGameMode) {
            val intent = Intent(context, OverlayCaptureService::class.java).apply {
                action = ACTION_SET_GAME_MODE
                putExtra(EXTRA_GAME_MODE, mode.name)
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
