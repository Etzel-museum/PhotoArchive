package com.davidlevi.photoarchive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps a long job (a backup, a move, an import…) running when the app is left or the screen turns off:
 * a foreground service with a notification that shows the progress and can stop the job, plus locks
 * that keep the phone and its WiFi awake. The job itself runs in [MainActivity.job]; this only keeps
 * Android from pausing or closing the app meanwhile.
 */
class JobService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_JOB) {
            cancel?.set(true)
            if (running) {
                text = tr("עוצר…", "Stopping…")
                notifyNow(this)
            } else {
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        startForeground(ID, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        started = true
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhotoArchive:job")
                .apply { setReferenceCounted(false); acquire(MAX_MS) }
        }
        if (wifi == null) {
            @Suppress("DEPRECATION")
            wifi = runCatching {
                getSystemService(WifiManager::class.java)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PhotoArchive:job")
                    .apply { setReferenceCounted(false); acquire() }
            }.getOrNull()
        }
        // The job ended before the service got going ([stop] leaves it to be closed here).
        if (!running) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        started = false
        runCatching { wake?.release() }
        runCatching { wifi?.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "jobs"
        private const val CHANNEL_DONE = "jobs-done"
        private const val CHANNEL_LATE = "backup-late"
        private const val ID = 1
        private const val ID_DONE = 2
        private const val ID_LATE = 3
        private const val ACTION_STOP_JOB = "stop"
        /** Longest time a job keeps the phone awake, so a job that hangs can't drain the battery forever. */
        private const val MAX_MS = 12 * 3_600_000L

        /** A job is going on. */
        @Volatile private var running = false
        /** The service showed its notification. Before that it must not be stopped: Android closes the app for it. */
        @Volatile private var started = false
        @Volatile private var title = ""
        @Volatile private var text = ""
        @Volatile private var done = 0
        @Volatile private var total = 0
        @Volatile private var cancel: AtomicBoolean? = null
        @Volatile private var lastShown = 0L

        private fun channels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, tr("פעולות ברקע", "Background activity"), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, tr("סיום פעולה", "Finished activity"), NotificationManager.IMPORTANCE_DEFAULT))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_LATE, tr("תזכורות גיבוי", "Backup reminders"), NotificationManager.IMPORTANCE_DEFAULT))
        }

        /** A reminder that opens the app. False if notifications are turned off for it. */
        fun remind(ctx: Context, title: String, text: String): Boolean {
            channels(ctx)
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (!nm.areNotificationsEnabled()) return false
            nm.notify(
                ID_LATE,
                Notification.Builder(ctx, CHANNEL_LATE)
                    .setSmallIcon(R.drawable.ic_photos)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setContentIntent(openApp(ctx))
                    .build()
            )
            return true
        }

        private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        private fun build(ctx: Context): Notification {
            val b = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_photos)
                .setContentTitle(title)
                .setContentText(if (total > 0) tr("$text: ${fmtCount(done)} מתוך ${fmtCount(total)}", "$text: ${fmtCount(done)} of ${fmtCount(total)}") else text)
                .setProgress(total, done, total == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp(ctx))
            if (cancel != null) {
                val stop = PendingIntent.getService(
                    ctx, 1, Intent(ctx, JobService::class.java).setAction(ACTION_STOP_JOB),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                b.addAction(Notification.Action.Builder(null, tr("עצירה", "Stop"), stop).build())
            }
            return b.build()
        }

        private fun notifyNow(ctx: Context) {
            lastShown = System.currentTimeMillis()
            if (running) runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID, build(ctx)) }
        }

        /** Called when a job with a progress window starts (from the screen, while the app is in front). */
        fun start(ctx: Context, jobTitle: String, stop: AtomicBoolean?) {
            title = jobTitle
            text = tr("מתחיל…", "Starting…")
            done = 0
            total = 0
            cancel = stop
            started = false
            running = true
            runCatching {
                channels(ctx)
                ctx.startForegroundService(Intent(ctx, JobService::class.java))
            }
        }

        /** Progress, from any thread; the notification is refreshed at most once a second. */
        fun update(ctx: Context, what: String, d: Int, t: Int) {
            text = what
            done = d
            total = t
            if (System.currentTimeMillis() - lastShown >= 1000) notifyNow(ctx)
        }

        /**
         * The job ended. If the app isn't on the screen, a notification says so: with the [error] if it failed,
         * and an invitation to open the summary if the screen that holds it is still there ([hasSummary]).
         */
        fun stop(ctx: Context, appVisible: Boolean, error: String?, hasSummary: Boolean) {
            if (!running) return
            running = false
            cancel = null
            if (started) runCatching { ctx.stopService(Intent(ctx, JobService::class.java)) }
            // The service may also have been refused; then only the notification is there.
            else runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(ID) }
            if (!appVisible) runCatching {
                ctx.getSystemService(NotificationManager::class.java).notify(
                    ID_DONE,
                    Notification.Builder(ctx, CHANNEL_DONE)
                        .setSmallIcon(R.drawable.ic_photos)
                        .setContentTitle(if (error == null) tr("$title: הסתיים", "$title: done") else tr("$title: לא הושלם", "$title: not completed"))
                        .setContentText(error ?: if (hasSummary) tr("לחיצה פותחת את הסיכום", "Tap to see the summary") else tr("לחיצה פותחת את האפליקציה", "Tap to open the app"))
                        .setAutoCancel(true)
                        .setContentIntent(openApp(ctx))
                        .build()
                )
            }
        }
    }
}
