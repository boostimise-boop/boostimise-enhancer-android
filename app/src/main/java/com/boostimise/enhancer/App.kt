package com.boostimise.enhancer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(WORK_CHANNEL, "Enhancing photos", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while photos are being enhanced or the necessary files are downloading"
                setShowBadge(false)
            },
        )
        graph = Graph(this)
    }

    companion object {
        const val WORK_CHANNEL = "work"
    }
}
