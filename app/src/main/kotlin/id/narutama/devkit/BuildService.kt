package id.narutama.devkit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal class BuildService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val coordinator get() = (application as NarutamaApplication).container.builds
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var work: Job? = null
    private var newestStart = 0
    private var resultId = System.currentTimeMillis().toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        newestStart = startId
        if (work?.isActive == true) return START_STICKY
        notifications.createNotificationChannels(listOf(
            NotificationChannel(RUNNING, "Build progress", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(RESULT, "Build results", NotificationManager.IMPORTANCE_DEFAULT)
        ))
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, PROGRESS_ID, progress("Preparing Gradle"), type)
        work = scope.launch {
            val wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:gradle")
            wakeLock.acquire()
            try {
                coordinator.drain(
                    onStarted = { notifications.notify(PROGRESS_ID, progress(it)) },
                    onFinished = { project, result ->
                        if (notifications.areNotificationsEnabled()) {
                            notifications.notify(++resultId, notice(RESULT, result, project)
                                .setAutoCancel(true).build())
                        }
                    }
                )
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
                coordinator.serviceStopped()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(newestStart)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        coordinator.serviceStopped()
        super.onDestroy()
    }

    private fun progress(project: String): Notification = notice(RUNNING, "Building on this device", project)
        .setOngoing(true).setOnlyAlertOnce(true).setProgress(0, 0, true).build()

    private fun notice(channel: String, title: String, text: String): NotificationCompat.Builder {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
    }

    private companion object {
        const val RUNNING = "narutama_build_progress"
        const val RESULT = "narutama_build_result"
        const val PROGRESS_ID = 8200
    }
}
