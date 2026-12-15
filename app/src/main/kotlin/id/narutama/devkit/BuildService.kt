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
        if (intent?.action == ACTION_CANCEL_BUILD) {
            scope.launch { coordinator.cancelActive() }
            return START_NOT_STICKY
        }
        newestStart = startId
        if (work?.isActive == true) return START_STICKY
        notifications.createNotificationChannels(listOf(
            NotificationChannel(RUNNING, "Build progress", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(RESULT, "Build results", NotificationManager.IMPORTANCE_DEFAULT)
        ))
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, PROGRESS_ID, progress("Preparing Gradle", null), type)
        work = scope.launch {
            val wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:gradle")
            // Bounded WakeLock timeout (30 min max) prevents indefinite battery drain (RT-06)
            wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
            try {
                coordinator.drain(
                    onStarted = { notifications.notify(PROGRESS_ID, progress(it, "Starting Gradle…")) },
                    onProgressUpdate = { project, taskLabel ->
                        notifications.notify(PROGRESS_ID, progress(project, taskLabel))
                    },
                    onFinished = { project, result, hasInstallableApk ->
                        if (notifications.areNotificationsEnabled()) {
                            val builder = notice(RESULT, result, project).setAutoCancel(true)
                            if (hasInstallableApk) {
                                val installIntent = Intent(this@BuildService, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    putExtra(EXTRA_OPEN_BUILD_CONSOLE, true)
                                }
                                val installPending = PendingIntent.getActivity(
                                    this@BuildService,
                                    resultId + 1,
                                    installIntent,
                                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                                )
                                builder.addAction(
                                    R.drawable.ic_narutama_launcher_mono,
                                    "Install APK",
                                    installPending
                                )
                            }
                            notifications.notify(++resultId, builder.build())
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

    private fun progress(project: String, activeTask: String?): Notification {
        val cancelIntent = Intent(this, BuildService::class.java).apply {
            action = ACTION_CANCEL_BUILD
        }
        val cancelPending = PendingIntent.getService(
            this,
            PROGRESS_ID + 1,
            cancelIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val contentText = if (activeTask.isNullOrBlank()) project else "$project · $activeTask"
        return notice(RUNNING, "Building on this device", contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .addAction(R.drawable.ic_narutama_launcher_mono, "Cancel Build", cancelPending)
            .build()
    }

    private fun notice(channel: String, title: String, text: String): NotificationCompat.Builder {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_narutama_launcher_mono)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
    }

    companion object {
        const val ACTION_CANCEL_BUILD = "id.narutama.devkit.action.CANCEL_BUILD"
        const val EXTRA_OPEN_BUILD_CONSOLE = "narutama_open_build_console"
        private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L
        private const val RUNNING = "narutama_build_progress"
        private const val RESULT = "narutama_build_result"
        private const val PROGRESS_ID = 8200
    }
}
