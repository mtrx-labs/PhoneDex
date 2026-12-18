package com.phonedex.agent

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class PhoneDexApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_AGENT_SESSION,
                    "PhoneDex Live Session",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active voice and screen-control session status"
                    setShowBadge(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SCREEN_CAPTURE,
                    "Screen Visual Capture",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "MediaProjection screen capture when visual analysis is active"
                    setShowBadge(false)
                }
            )
        }
    }

    companion object {
        const val CHANNEL_AGENT_SESSION = "phonedex_agent_session"
        const val CHANNEL_SCREEN_CAPTURE = "phonedex_screen_capture"
    }
}
