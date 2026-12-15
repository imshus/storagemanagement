package com.sift.clean

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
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
        nm.createNotificationChannel(NotificationChannel("clean", "Sift Clean", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "clean")
            .setContentTitle("Sift Clean is running")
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
                if (Backend.isConnected(this)) {
                    // AI mode: label new photos first (bounded in time), then apply the rules.
                    val wifiOnly = getSharedPreferences("clean", Context.MODE_PRIVATE).getBoolean("wifi_only", true)
                    try {
                        val deadline = System.currentTimeMillis() + 10 * 60_000L
                        CleanLog.add(Sync.run(this, deadline, wifiOnly) { CleanLog.add(it) })
                    } catch (e: Exception) {
                        CleanLog.add("FAIL sync (cleaning with the labels already on the phone): ${e.javaClass.simpleName} ${e.message}")
                    }
                    CleanLog.add(Engine.cleanByRules(this))
                } else {
                    CleanLog.add(Engine.cleanTest(this))
                }
            } catch (e: Exception) {
                CleanLog.add("FAIL clean: ${e.javaClass.simpleName} ${e.message}")
            } finally {
                if (wl.isHeld) wl.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.start()
        return START_NOT_STICKY
    }
}
