package `in`.pranavakshit.easyssh.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import `in`.pranavakshit.easyssh.MainActivity

/**
 * Foreground Service keeping active SSH terminals and port-forwards alive
 * when the user switches apps or locks the screen.
 */
class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            onDisconnectRequested?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }
        val label = intent?.getStringExtra(EXTRA_HOST_LABEL) ?: "Active SSH session"
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification(label))
        return START_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Active SSH Sessions",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Keeps active EasySSH sessions alive in the background"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(hostLabel: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val discIntent = Intent(this, KeepAliveService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val discPending = PendingIntent.getService(
            this,
            1,
            discIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(`in`.pranavakshit.easyssh.R.drawable.ic_stat_easyssh)
            .setContentTitle("EasySSH Connected")
            .setContentText("Connected to $hostLabel")
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "Disconnect", discPending)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "easyssh_keepalive"
        const val NOTIFICATION_ID = 1001
        const val ACTION_DISCONNECT = "in.pranavakshit.easyssh.DISCONNECT"
        const val EXTRA_HOST_LABEL = "host_label"

        @Volatile
        var onDisconnectRequested: (() -> Unit)? = null

        fun start(context: Context, hostLabel: String) {
            val intent = Intent(context, KeepAliveService::class.java).apply {
                putExtra(EXTRA_HOST_LABEL, hostLabel)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, KeepAliveService::class.java))
        }
    }
}
