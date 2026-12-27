package com.chamet.autologger.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.ocr.FrameStatus
import com.chamet.autologger.ocr.MlKitTextScanner
import com.chamet.autologger.ocr.RaceSessionTracker
import com.chamet.autologger.ocr.SessionFrameUpdate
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
import kotlin.math.abs

class OverlayCaptureService : LifecycleService() {

    private val app: ChametAutoLoggerApp by lazy { application as ChametAutoLoggerApp }
    private lateinit var windowManager: WindowManager
    private lateinit var screenCaptureController: ScreenCaptureController
    private lateinit var textScanner: MlKitTextScanner

    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isExpanded: Boolean = false

    private var autoCaptureJob: Job? = null
    private val captureMutex = Mutex()
    private var isUpdatingSwitchProgrammatically = false

    // Overlay views
    private var bubbleContainer: View? = null
    private var bubbleBadgeText: TextView? = null
    private var bubbleStatusDot: View? = null
    private var hudContainer: View? = null
    private var hudDragHandle: View? = null
    private var btnMinimize: ImageButton? = null
    private var btnCloseOverlay: ImageButton? = null
    private var txtStatusBadge: TextView? = null
    private var txtTrackSlot: TextView? = null
    private var txtLineup: TextView? = null
    private var txtWinnerBanner: TextView? = null
    private var txtConfidenceBadge: TextView? = null
    private var predictionContainer: LinearLayout? = null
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
    private var btnCaptureNow: MaterialButton? = null
    private var btnOpenHistory: MaterialButton? = null
    private var switchAutoCapture: SwitchMaterial? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        screenCaptureController = ScreenCaptureController()
        textScanner = MlKitTextScanner()

        OverlayStateBus.update {
            it.copy(
                isServiceRunning = true,
                statusMessage = "Overlay active"
            )
        }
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
        }

        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val metrics = getCurrentScreenMetrics()
        if (screenCaptureController.isActive) {
            screenCaptureController.updateDisplayMetrics(metrics.width, metrics.height, metrics.densityDpi)
        }
        clampOverlayPosition(metrics.width, metrics.height)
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

    override fun onBind(intent: Intent): IBinder? {
        return super.onBind(intent)
    }

    private fun startForegroundCompatible(useMediaProjectionType: Boolean) {
        val notification = buildNotification()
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

        val statusSummary = buildString {
            append(if (currentState.isAutoCaptureEnabled) "Auto-capture ON (3s)" else "Tap bubble to capture")
            currentState.prediction?.topPick?.let { top ->
                append(" • Top: ${top.vehicle.name} ${String.format("%.1f%%", top.winProbabilityPercent)}")
            }
        }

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

    private fun updateNotification() {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun initializeMediaProjection(resultCode: Int, data: Intent) {
        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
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
            startActivity(MediaProjectionPermissionActivity.createIntent(this, triggerImmediateCapture = true))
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
                val intervalMs = app.preferences.autoCaptureIntervalMs
                while (isActive) {
                    performCaptureAndAnalyze(isAutoCapture = true)
                    delay(intervalMs)
                }
            }
        }
    }

    private suspend fun performCaptureAndAnalyze(isAutoCapture: Boolean) {
        if (!screenCaptureController.isActive) {
            if (!isAutoCapture) {
                startActivity(
                    MediaProjectionPermissionActivity.createIntent(
                        context = this,
                        triggerImmediateCapture = true
                    )
                )
            }
            return
        }

        captureMutex.withLock {
            OverlayStateBus.update {
                it.copy(isScanning = true, statusMessage = "Scanning screen...")
            }
            refreshOverlayUi()

            val bitmap = try {
                // Temporarily hide overlay for ~50ms so OCR never reads its own HUD text
                withContext(Dispatchers.Main) {
                    overlayView?.visibility = View.INVISIBLE
                }
                delay(55L)
                screenCaptureController.captureBitmap()
            } finally {
                withContext(Dispatchers.Main) {
                    overlayView?.visibility = View.VISIBLE
                }
            }

            if (bitmap == null) {
                OverlayStateBus.update {
                    it.copy(
                        isScanning = false,
                        statusMessage = "No frame available yet — retry"
                    )
                }
                refreshOverlayUi()
                return@withLock
            }

            try {
                val ocrLines = textScanner.recognizeLines(bitmap)
                val parsed = withContext(Dispatchers.Default) {
                    app.ocrParser.parse(ocrLines)
                }
                val history = withContext(Dispatchers.IO) {
                    app.repository.getAllRoundsOnce()
                }
                val now = System.currentTimeMillis()
                val update = withContext(Dispatchers.Default) {
                    app.sessionTracker.processFrame(
                        frame = parsed,
                        history = history,
                        isAutoCapture = isAutoCapture,
                        nowMillis = now
                    )
                }

                if (update.loggedRound != null) {
                    withContext(Dispatchers.IO) {
                        app.repository.insertRound(update.loggedRound)
                    }
                }

                val timeStr = RaceSessionTracker.formatTimestamp(now)
                applySessionUpdate(update, timeStr)
            } catch (t: Throwable) {
                OverlayStateBus.update {
                    it.copy(
                        isScanning = false,
                        statusMessage = "OCR error: ${t.message ?: "unknown"}"
                    )
                }
                refreshOverlayUi()
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun applySessionUpdate(update: SessionFrameUpdate, timeStr: String) {
        OverlayStateBus.update { prev ->
            prev.copy(
                isScanning = false,
                status = update.status,
                statusMessage = update.statusMessage,
                activeTrack = update.activeTrack,
                activeSlot = update.activeSlot,
                activeLineup = update.activeLineup,
                detectedWinner = update.detectedWinner,
                prediction = update.prediction,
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
        attachDragAndClickListeners(view, params)

        overlayView = view
        layoutParams = params
        windowManager.addView(view, params)

        val metrics = getCurrentScreenMetrics()
        clampOverlayPosition(metrics.width, metrics.height)
        refreshOverlayUi()
    }

    private fun bindOverlayViews(view: View) {
        bubbleContainer = view.findViewById(R.id.bubbleContainer)
        bubbleBadgeText = view.findViewById(R.id.txtBubbleBadge)
        bubbleStatusDot = view.findViewById(R.id.viewBubbleStatusDot)
        hudContainer = view.findViewById(R.id.hudContainer)
        hudDragHandle = view.findViewById(R.id.hudDragHandle)
        btnMinimize = view.findViewById(R.id.btnOverlayMinimize)
        btnCloseOverlay = view.findViewById(R.id.btnOverlayClose)
        txtStatusBadge = view.findViewById(R.id.txtOverlayStatus)
        txtTrackSlot = view.findViewById(R.id.txtOverlayTrackSlot)
        txtLineup = view.findViewById(R.id.txtOverlayLineup)
        txtWinnerBanner = view.findViewById(R.id.txtOverlayWinner)
        txtConfidenceBadge = view.findViewById(R.id.txtOverlayConfidence)
        predictionContainer = view.findViewById(R.id.predictionListContainer)
        txtPredEmpty = view.findViewById(R.id.txtPredictionEmpty)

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

        btnCaptureNow = view.findViewById(R.id.btnOverlayCapture)
        btnOpenHistory = view.findViewById(R.id.btnOverlayHistory)
        switchAutoCapture = view.findViewById(R.id.switchOverlayAuto)

        btnMinimize?.setOnClickListener {
            setExpandedState(false)
        }
        btnCloseOverlay?.setOnClickListener {
            stopSelf()
        }
        btnCaptureNow?.setOnClickListener {
            lifecycleScope.launch {
                performCaptureAndAnalyze(isAutoCapture = false)
            }
        }
        btnOpenHistory?.setOnClickListener {
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_HISTORY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
            setExpandedState(false)
        }
        switchAutoCapture?.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingSwitchProgrammatically) {
                setAutoCaptureEnabled(isChecked)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragAndClickListeners(root: View, params: WindowManager.LayoutParams) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        val makeDragListener = { isBubbleTapTarget: Boolean ->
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
                            params.x = initialX + dx
                            params.y = initialY + dy
                            val metrics = getCurrentScreenMetrics()
                            val maxW = (metrics.width - root.width).coerceAtLeast(0)
                            val maxH = (metrics.height - root.height).coerceAtLeast(0)
                            params.x = params.x.coerceIn(0, maxW)
                            params.y = params.y.coerceIn(0, maxH)
                            windowManager.updateViewLayout(root, params)
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (isDragging) {
                            app.preferences.overlayX = params.x
                            app.preferences.overlayY = params.y
                        } else if (isBubbleTapTarget) {
                            setExpandedState(true)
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

        bubbleContainer?.setOnTouchListener(makeDragListener(true))
        hudDragHandle?.setOnTouchListener(makeDragListener(false))
    }

    private fun setExpandedState(expanded: Boolean) {
        isExpanded = expanded
        bubbleContainer?.visibility = if (expanded) View.GONE else View.VISIBLE
        hudContainer?.visibility = if (expanded) View.VISIBLE else View.GONE
        overlayView?.post {
            val metrics = getCurrentScreenMetrics()
            clampOverlayPosition(metrics.width, metrics.height)
        }
    }

    private fun refreshOverlayUi() {
        val state = OverlayStateBus.state.value

        bubbleContainer?.visibility = if (isExpanded) View.GONE else View.VISIBLE
        hudContainer?.visibility = if (isExpanded) View.VISIBLE else View.GONE

        // Update collapsed bubble badge
        val topPick = state.prediction?.topPick
        bubbleBadgeText?.text = when {
            state.isScanning -> "..."
            topPick != null -> "${topPick.vehicle.name.take(5)}\n${String.format("%.0f%%", topPick.winProbabilityPercent)}"
            state.isAutoCaptureEnabled -> "AUTO\n3s"
            else -> "AI\nLOG"
        }
        bubbleStatusDot?.setBackgroundResource(
            when {
                state.isScanning -> R.drawable.bg_status_dot_amber
                state.isAutoCaptureEnabled -> R.drawable.bg_status_dot_green
                state.hasMediaProjection -> R.drawable.bg_status_dot_cyan
                else -> R.drawable.bg_status_dot_muted
            }
        )

        // Update HUD status & fields
        txtStatusBadge?.text = state.statusMessage
        txtTrackSlot?.text = if (state.activeTrack != null) {
            "Track: ${state.activeTrack.name}  •  Slot ${state.activeSlot ?: "?"}"
        } else {
            "Track: --  •  Slot --"
        }

        txtLineup?.text = if (state.activeLineup.isNotEmpty()) {
            "Cars: ${state.activeLineup.joinToString("  |  ") { it.name }}"
        } else {
            "Cars: Waiting for 3 vehicles..."
        }

        if (state.detectedWinner != null) {
            txtWinnerBanner?.visibility = View.VISIBLE
            val suffix = if (state.status == FrameStatus.ROUND_LOGGED ||
                state.status == FrameStatus.ALREADY_LOGGED_DUPLICATE
            ) {
                " (Logged)"
            } else {
                ""
            }
            txtWinnerBanner?.text = "WINNER: ${state.detectedWinner.name}$suffix"
        } else {
            txtWinnerBanner?.visibility = View.GONE
        }

        isUpdatingSwitchProgrammatically = true
        switchAutoCapture?.isChecked = state.isAutoCaptureEnabled
        isUpdatingSwitchProgrammatically = false

        bindPredictionRows(state.prediction)
    }

    private fun bindPredictionRows(prediction: AiPredictionResult?) {
        if (prediction == null || prediction.predictions.isEmpty()) {
            txtConfidenceBadge?.text = "IDLE"
            txtPredEmpty?.visibility = View.VISIBLE
            predRow1?.visibility = View.GONE
            predRow2?.visibility = View.GONE
            predRow3?.visibility = View.GONE
            return
        }

        txtConfidenceBadge?.text = "${prediction.confidenceLabel} (${prediction.totalHistoryCount})"
        txtPredEmpty?.visibility = View.GONE

        val rows = listOf(
            Quad(predRow1, txtPredName1, txtPredPct1, txtPredReason1, barPred1),
            Quad(predRow2, txtPredName2, txtPredPct2, txtPredReason2, barPred2),
            Quad(predRow3, txtPredName3, txtPredPct3, txtPredReason3, barPred3)
        )

        rows.forEachIndexed { index, holder ->
            val item = prediction.predictions.getOrNull(index)
            if (item == null) {
                holder.row?.visibility = View.GONE
            } else {
                holder.row?.visibility = View.VISIBLE
                holder.name?.text = "#${index + 1} ${item.vehicle.name}"
                holder.pct?.text = String.format("%.1f%%", item.winProbabilityPercent)
                holder.reason?.text = item.reasonTag
                holder.bar?.progress = item.winProbabilityPercent.toInt().coerceIn(0, 100)
            }
        }
    }

    private fun clampOverlayPosition(screenWidth: Int, screenHeight: Int) {
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val viewW = view.width.takeIf { it > 0 } ?: 160
        val viewH = view.height.takeIf { it > 0 } ?: 160
        params.x = params.x.coerceIn(0, (screenWidth - viewW).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (screenHeight - viewH).coerceAtLeast(0))
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    private fun removeOverlayView() {
        overlayView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
        }
        overlayView = null
        layoutParams = null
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

    private data class ScreenMetrics(val width: Int, val height: Int, val densityDpi: Int)

    private fun getCurrentScreenMetrics(): ScreenMetrics {
        val density = resources.configuration.densityDpi.takeIf { it > 0 }
            ?: resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            ScreenMetrics(bounds.width(), bounds.height(), density)
        } else {
            val size = Point()
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealSize(size)
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            ScreenMetrics(size.x, size.y, dm.densityDpi)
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
        private const val NOTIFICATION_ID = 4107

        const val ACTION_START_OVERLAY = "com.chamet.autologger.action.START_OVERLAY"
        const val ACTION_START_PROJECTION = "com.chamet.autologger.action.START_PROJECTION"
        const val ACTION_CAPTURE_NOW = "com.chamet.autologger.action.CAPTURE_NOW"
        const val ACTION_SET_AUTO_CAPTURE = "com.chamet.autologger.action.SET_AUTO_CAPTURE"
        const val ACTION_STOP_SERVICE = "com.chamet.autologger.action.STOP_SERVICE"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_PROJECTION_DATA = "extra_projection_data"
        private const val EXTRA_TRIGGER_CAPTURE = "extra_trigger_capture"
        private const val EXTRA_AUTO_ENABLED = "extra_auto_enabled"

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
