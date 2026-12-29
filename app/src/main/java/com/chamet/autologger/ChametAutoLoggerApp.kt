package com.chamet.autologger

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.chamet.autologger.ai.AiScoringEngine
import com.chamet.autologger.ai.cloud.MultiProviderAiManager
import com.chamet.autologger.ai.council.MultiAICouncilManager
import com.chamet.autologger.data.local.AppDatabase
import com.chamet.autologger.data.local.LoggerPreferences
import com.chamet.autologger.data.repository.RaceRepository
import com.chamet.autologger.ocr.RaceOcrParser
import com.chamet.autologger.ocr.RaceSessionTracker

class ChametAutoLoggerApp : Application() {

    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val repository: RaceRepository by lazy {
        RaceRepository(database.raceRoundDao(), database.aiBrainDao())
    }
    val preferences: LoggerPreferences by lazy { LoggerPreferences(this) }
    val ocrParser: RaceOcrParser by lazy { RaceOcrParser() }
    val aiScoringEngine: AiScoringEngine by lazy { AiScoringEngine() }
    val multiProviderAiManager: MultiProviderAiManager by lazy { MultiProviderAiManager() }
    val multiAICouncilManager: MultiAICouncilManager by lazy {
        MultiAICouncilManager(multiProviderAiManager)
    }
    val sessionTracker: RaceSessionTracker by lazy { RaceSessionTracker(aiScoringEngine) }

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
