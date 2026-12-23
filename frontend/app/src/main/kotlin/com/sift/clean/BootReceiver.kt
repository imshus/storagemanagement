package com.sift.clean

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Re-arms the saved alarm after a reboot (alarms are wiped on reboot). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        CleanLog.init(ctx)
        val nextAt = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).getLong("next_at", 0L)
        if (nextAt <= 0L) {
            CleanLog.add("BOOT: no saved schedule")
            return
        }
        if (nextAt < System.currentTimeMillis()) ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putBoolean("missed", true).apply()
        val delay = maxOf(nextAt - System.currentTimeMillis(), 15_000L)
        val ok = Scheduler.arm(ctx, delay)
        CleanLog.add("BOOT: alarm re-armed in ${delay / 1000}s, armed=$ok")
    }
}
