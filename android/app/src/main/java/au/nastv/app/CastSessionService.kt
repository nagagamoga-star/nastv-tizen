package au.nastv.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Keeps play, pause, and stop reachable while the phone is locked or in another app.
 * It does not open the file, hold a wake lock, or talk to the share.
 */
class CastSessionService : Service() {
    private var state: CastNotice.State? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val incoming = if (action == CastNotice.ACTION_SHOW) {
            CastNotice.State(
                title = intent.getStringExtra(CastNotice.EXTRA_TITLE).orEmpty(),
                target = intent.getStringExtra(CastNotice.EXTRA_TARGET).orEmpty(),
                playing = intent.getBooleanExtra(CastNotice.EXTRA_PLAYING, true),
            )
        } else {
            state
        }
        val result = CastNotice.onAction(action, incoming)
        state = result.state
        when (result.effect) {
            CastNotice.Effect.Show -> show(result.state)
            CastNotice.Effect.BroadcastPlayPause -> broadcast(CastNotice.ACTION_PLAY_PAUSE)
            CastNotice.Effect.BroadcastStop -> broadcast(CastNotice.ACTION_STOP)
            CastNotice.Effect.Dismiss -> teardown()
            CastNotice.Effect.Ignore -> if (state == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun show(next: CastNotice.State?) {
        if (!CastNotice.active(next) || next == null) {
            teardown()
            return
        }
        val notification = build(next)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTE_ID, notification)
            }
        } catch (_: Exception) {
            // A denied notification must not stop the cast the activity already started.
            stopSelf()
        }
    }

    private fun build(next: CastNotice.State): Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && mgr.getNotificationChannel(CastNotice.CHANNEL) == null) {
            val channel = NotificationChannel(CastNotice.CHANNEL, "Casting", NotificationManager.IMPORTANCE_LOW)
            channel.setSound(null, null)
            mgr.createNotificationChannel(channel)
        }
        val view = CastNotice.model(next)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CastNotice.CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(view.title)
            .setContentText(view.text)
            .setOngoing(view.ongoing)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(action(if (next.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, view.playPause, CastNotice.ACTION_PLAY_PAUSE, 1))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Stop", CastNotice.ACTION_STOP, 2))
            .build()
    }

    private fun action(icon: Int, label: String, action: String, request: Int): Notification.Action {
        val pending = PendingIntent.getService(
            this, request,
            Intent(this, CastSessionService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(icon, label, pending).build()
    }

    private fun broadcast(action: String) {
        sendBroadcast(Intent(action).setPackage(packageName))
    }

    private fun teardown() {
        state = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    companion object {
        private const val NOTE_ID = 41

        fun show(context: Context, title: String, target: String, playing: Boolean) {
            val intent = Intent(context, CastSessionService::class.java)
                .setAction(CastNotice.ACTION_SHOW)
                .putExtra(CastNotice.EXTRA_TITLE, title)
                .putExtra(CastNotice.EXTRA_TARGET, target)
                .putExtra(CastNotice.EXTRA_PLAYING, playing)
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            } catch (_: Exception) {
                // Casting continues even when the notification cannot be posted.
            }
        }

        fun dismiss(context: Context) {
            try {
                context.startService(Intent(context, CastSessionService::class.java).setAction(CastNotice.ACTION_DISMISS))
            } catch (_: Exception) {
                // The service may already be gone.
            }
        }
    }
}
