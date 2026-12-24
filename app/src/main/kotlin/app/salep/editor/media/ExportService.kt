package app.salep.editor.media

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
import android.os.SystemClock
import app.salep.editor.MainActivity
import app.salep.editor.R
import kotlin.concurrent.thread

/** Keeps an export going while the person does something else. */
class ExportService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            Exporter.cancel()
            return START_NOT_STICKY
        }
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.export_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        try {
            startForeground(NOTIFICATION, notification(0, 0), type)
        } catch (e: IllegalStateException) {
            // The app has left the screen, or the time for today is used up.
            Exporter.refuse(e)
            stopSelf()
            return START_NOT_STICKY
        }
        thread(name = "export") {
            val awake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "salep:export").apply { acquire(LONGEST_MS) }
            var last = 0L
            try {
                Exporter.run(applicationContext) { progress ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - last >= 500) {
                        last = now
                        notifications.notify(NOTIFICATION, notification(progress.done, progress.total))
                    }
                }
            } finally {
                if (awake.isHeld) awake.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** The system allows this kind of work for a few hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Exporter.interrupt()
        stopSelf()
    }

    private fun notification(done: Long, total: Long): Notification {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val cancel = Intent(this, ExportService::class.java).setAction(CANCEL)
        val percent = if (total > 0) (done * 100 / total).toInt() else 0
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_export)
            .setContentTitle(getString(R.string.export_running))
            .setProgress(100, percent, total == 0L)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .addAction(
                Notification.Action.Builder(
                    null, getString(R.string.cancel),
                    PendingIntent.getService(this, 0, cancel, PendingIntent.FLAG_IMMUTABLE),
                ).build(),
            )
            .build()
    }

    private companion object {
        const val CHANNEL = "export"
        const val CANCEL = "cancel"
        const val NOTIFICATION = 1
        const val LONGEST_MS = 6 * 60 * 60 * 1000L
    }
}
