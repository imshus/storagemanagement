package com.sift.clean

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        CleanLog.init(ctx)
        val pm = ctx.getSystemService(PowerManager::class.java)
        val km = ctx.getSystemService(KeyguardManager::class.java)
        CleanLog.add("ALARM fired. screenOn=${pm.isInteractive} locked=${km.isKeyguardLocked}")

        val repeat = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).getInt("repeat_min", 0)
        if (repeat == 0) {
            ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).edit().remove("next_at").apply()
        } else {
            val ok = Scheduler.arm(ctx, repeat * 60_000L)
            CleanLog.add("next alarm in $repeat min armed=$ok")
        }
        try {
            ctx.startForegroundService(Intent(ctx, CleanService::class.java))
        } catch (e: Exception) {
            CleanLog.add("FAIL start service: ${e.javaClass.simpleName} ${e.message}")
        }
    }
}
