package com.boostimise.enhancer

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the app's process (and so the enhancer) running, with a notification, while photos are being enhanced or
 * the necessary files are downloading and the app is not on the screen. Started and stopped by [Graph].
 */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun build(w: WorkInfo): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, App.WORK_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(w.title.ifEmpty { "Boostimise Enhancer" })
            .setContentText(w.text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply { if (w.progress >= 0) setProgress(100, w.progress, false) else setProgress(0, 0, true) }
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = (application as App).graph
        startForeground(NOTIFICATION_ID, build(graph.work.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        job?.cancel()
        job = scope.launch {
            graph.work.collect { w ->
                if (!w.active) {
                    stopSelf()
                } else {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build(w))
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15 limits how long a data-sync service may run in a day: stop quietly (the work goes on while the app is open). */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val NOTIFICATION_ID = 41
    }
}
