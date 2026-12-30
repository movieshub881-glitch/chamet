package com.chamet.autologger

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.Lucky28PredictionEngine
import com.chamet.autologger.data.local.AppDatabase
import com.chamet.autologger.data.local.LoggerPreferences
import com.chamet.autologger.data.repository.RaceRepository
import com.chamet.autologger.ocr.Lucky28GridAnalyzer
import com.chamet.autologger.ocr.Lucky28OcrParser
import com.chamet.autologger.ocr.Lucky28SessionTracker
import com.chamet.autologger.ocr.RaceOcrParser
import com.chamet.autologger.ocr.RaceSessionTracker

class ChametAutoLoggerApp : Application() {

    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val repository: RaceRepository by lazy {
        RaceRepository(
            dao = database.raceRoundDao(),
            aiBrainDao = database.aiBrainDao(),
            speedMatrixDao = database.speedMatrixDao(),
            lucky28Dao = database.lucky28Dao()
        )
    }
    val preferences: LoggerPreferences by lazy { LoggerPreferences(this) }
    val ocrParser: RaceOcrParser by lazy { RaceOcrParser() }
    val aiScoringEngine: AiScoringEngine by lazy { AiScoringEngine() }
    val sessionTracker: RaceSessionTracker by lazy { RaceSessionTracker(aiScoringEngine) }

    val lucky28OcrParser: Lucky28OcrParser by lazy { Lucky28OcrParser() }
    val lucky28GridAnalyzer: Lucky28GridAnalyzer by lazy { Lucky28GridAnalyzer() }
    val lucky28PredictionEngine: Lucky28PredictionEngine by lazy { Lucky28PredictionEngine() }
    val lucky28SessionTracker: Lucky28SessionTracker by lazy { Lucky28SessionTracker(lucky28PredictionEngine) }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID_OVERLAY,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID_OVERLAY = "chamet_overlay_capture_channel"
    }
}
