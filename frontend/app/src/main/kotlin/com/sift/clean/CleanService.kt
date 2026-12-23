package com.sift.clean

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

class CleanService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        CleanLog.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("clean", "Swift", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "clean")
            .setContentTitle("Swift is running")
            .setSmallIcon(android.R.drawable.ic_menu_delete)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(1, n)
            }
        } catch (e: Exception) {
            CleanLog.add("FAIL startForeground: ${e.javaClass.simpleName} ${e.message}")
        }

        val wl = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sift:clean")
        wl.acquire(15 * 60_000L)
        Thread {
            try {
                // Label new photos first (bounded in time, any network), then apply the rules.
                try {
                    val deadline = System.currentTimeMillis() + 10 * 60_000L
                    CleanLog.add(Sync.run(this, deadline) { CleanLog.add(it) })
                } catch (e: Exception) {
                    CleanLog.add("FAIL sync (cleaning with the labels already on the phone): ${e.javaClass.simpleName} ${e.message}")
                }
                val t = Engine.Tally()
                CleanLog.add(Engine.cleanAll(this, t))
                val p = getSharedPreferences("clean", MODE_PRIVATE)
                val missed = p.getBoolean("missed", false)
                p.edit().remove("missed").apply()
                Feed.add(
                    this, "clock", if (missed) "Scheduled cleanup missed" else "Scheduled cleanup completed",
                    if (Rules.dryRun(this)) "Test mode: nothing was moved" else if (missed) "Phone was switched off. It ran after restart." else "",
                    listOf(String.format(java.util.Locale.US, "%,d", t.scanned) to "Scanned", String.format(java.util.Locale.US, "%,d", t.moved) to "Moved", Ui.size(t.bytes) to "To Trash"),
                )
            } catch (e: Exception) {
                CleanLog.add("FAIL clean: ${e.javaClass.simpleName} ${e.message}")
                Feed.add(this, "clock", "Scheduled cleanup did not finish", "Details are in Settings, Developer tools")
            } finally {
                if (wl.isHeld) wl.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.start()
        return START_NOT_STICKY
    }
}
