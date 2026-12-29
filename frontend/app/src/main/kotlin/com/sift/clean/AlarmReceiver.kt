package com.sift.clean

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

/** The alarm of the scheduled clean: plans the next one, then starts this one. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        CleanLog.init(ctx)
        val pm = ctx.getSystemService(PowerManager::class.java)
        val km = ctx.getSystemService(KeyguardManager::class.java)
        CleanLog.add("ALARM fired. screenOn=${pm.isInteractive} locked=${km.isKeyguardLocked}")
        val late = RunTimes.missed(Scheduler.nextAt(ctx), System.currentTimeMillis())
        if (late) ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putBoolean("strong_alarm", true).apply()
        Cleaner.start(ctx, late)
    }
}
