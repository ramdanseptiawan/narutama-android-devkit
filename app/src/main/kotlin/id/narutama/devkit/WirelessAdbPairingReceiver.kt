package id.narutama.devkit

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import id.narutama.devkit.core.runtimetermux.adb.PairingInputParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles Direct-Reply notification input for Android 11+ Wireless Debugging pairing
 * so the developer can enter the 6-digit pairing code while staying in Developer Options.
 */
class WirelessAdbPairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PAIR_REPLY) return
        val remoteResults = RemoteInput.getResultsFromIntent(intent) ?: return
        val rawInput = remoteResults.getCharSequence(KEY_PAIRING_INPUT)?.toString().orEmpty()
        val app = context.applicationContext as? NarutamaApplication ?: return
        val adbManager = app.container.wirelessAdbManager

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val discoveredPort = adbManager.state.value.discoveredPairingPort
                val parsed = PairingInputParser.parse(rawInput, fallbackPort = discoveredPort)
                if (parsed == null) {
                    WirelessAdbPairingNotification.showStatus(
                        context = context,
                        title = "Invalid pairing input",
                        message = "Enter a 6-digit code (or code:port like 123456:37123).",
                        includeReplyAction = true
                    )
                    return@launch
                }
                val result = adbManager.pair(parsed.pairingCode, parsed.port)
                if (result.isSuccess) {
                    WirelessAdbPairingNotification.showStatus(
                        context = context,
                        title = "Wireless ADB Paired",
                        message = result.getOrNull() ?: "Connected to localhost Wireless Debugging.",
                        includeReplyAction = false
                    )
                } else {
                    WirelessAdbPairingNotification.showStatus(
                        context = context,
                        title = "Wireless ADB Pairing Failed",
                        message = result.exceptionOrNull()?.message ?: "Check pairing code and port.",
                        includeReplyAction = true
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_PAIR_REPLY = "id.narutama.devkit.action.WIRELESS_ADB_PAIR_REPLY"
        const val KEY_PAIRING_INPUT = "narutama_wireless_adb_pairing_input"
    }
}

object WirelessAdbPairingNotification {
    private const val CHANNEL_ID = "narutama_wireless_adb_pairing"
    private const val NOTIFICATION_ID = 4202

    fun showPairingPromptAndOpenDevOptions(context: Context, discoveredPort: Int?) {
        val portHint = discoveredPort?.let { " (port $it detected)" } ?: " (or code:port)"
        showStatus(
            context = context,
            title = "Pair Wireless Debugging",
            message = "Open Wireless Debugging -> Pair with code, then reply here with the 6-digit code$portHint.",
            includeReplyAction = true
        )
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun showStatus(context: Context, title: String, message: String, includeReplyAction: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Wireless ADB Pairing",
                NotificationManager.IMPORTANCE_HIGH
            )
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_narutama_launcher_mono)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setOngoing(includeReplyAction)
            .setAutoCancel(!includeReplyAction)

        if (includeReplyAction) {
            val remoteInput = RemoteInput.Builder(WirelessAdbPairingReceiver.KEY_PAIRING_INPUT)
                .setLabel("6-digit code (or code:port)")
                .build()
            val replyIntent = Intent(context, WirelessAdbPairingReceiver::class.java).apply {
                action = WirelessAdbPairingReceiver.ACTION_PAIR_REPLY
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                NOTIFICATION_ID,
                replyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            val action = NotificationCompat.Action.Builder(
                R.drawable.ic_narutama_launcher_mono,
                "Enter Pairing Code",
                pendingIntent
            ).addRemoteInput(remoteInput).build()
            builder.addAction(action)
        }

        manager.notify(NOTIFICATION_ID, builder.build())
    }
}
