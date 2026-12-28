package com.sift.clean

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/** Keeps "Move to cloud" going while the app is not on screen, with a notification that shows how far it is. */
class CloudService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val nm by lazy { getSystemService(NotificationManager::class.java) }
    private val tick = object : Runnable {
        override fun run() {
            if (!Cloud.running) return
            nm.notify(ID, notification())
            main.postDelayed(this, 1500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        CleanLog.init(this)
        if (intent?.action == STOP) {
            Cloud.stop()
            if (!Cloud.running) stopSelf()
            return START_NOT_STICKY
        }
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Move to cloud", NotificationManager.IMPORTANCE_LOW))
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, notification())
        } catch (e: Exception) { // it goes on while the app is open
            CleanLog.add("cloud: no foreground service (${e.javaClass.simpleName})")
        }
        work()
        return START_NOT_STICKY
    }

    private fun work() {
        if (!Cloud.begin()) return // it runs already and takes the new files too
        val app = applicationContext
        val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sift:cloud")
        awake.acquire(6 * 3600_000L)
        Thread {
            try { Cloud.run(app) } finally {
                if (awake.isHeld) awake.release()
                main.post { if (!Cloud.running) { if (Cloud.again(app)) work() else end() } }
            }
        }.start()
        main.removeCallbacks(tick)
        main.postDelayed(tick, 500)
    }

    private fun end() {
        main.removeCallbacks(tick)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android 15 and later: six hours a day are the most. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Cloud.stop("Android paused it after some hours")
        end()
    }

    private fun notification(): Notification {
        val p = Cloud.now
        val open = PendingIntent.getActivity(this, 0, Intent(this, CloudActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, CloudService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cloud)
            .setContentTitle(when (p?.doing) { Cloud.Doing.BACK -> "Moving files back to the phone"; Cloud.Doing.COPY -> "Copying files to the cloud"; else -> "Moving files to the cloud" })
            .setContentText(if (p == null) "Starting…" else "${p.at} of ${p.of} · ${p.percent}%")
            .setProgress(100, p?.percent ?: 0, p == null)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_cloud), "Pause", stop).build())
            .build()
    }

    companion object {
        private const val ID = 2
        private const val CHANNEL = "cloud"
        private const val STOP = "stop"

        /** Always from a page of the app that is on screen, so a plain start is allowed. */
        fun start(ctx: Context) {
            try { ctx.startService(Intent(ctx, CloudService::class.java)) } catch (e: Exception) {
                CleanLog.add("cloud: could not start (${e.javaClass.simpleName})")
                Cloud.stuck("Open Swift and tap Go on")
            }
        }
    }
}
