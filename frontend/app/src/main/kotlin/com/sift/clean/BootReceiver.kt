package com.sift.clean

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Puts the alarm of the clean back after a restart, after an update of the app and when "Alarms &
 * reminders" is allowed (then it becomes an exact one). A run missed meanwhile starts at once.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val what = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> "BOOT"
            Intent.ACTION_MY_PACKAGE_REPLACED -> "UPDATED"
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> "EXACT ALARMS"
            else -> return
        }
        CleanLog.init(ctx)
        val missed = Scheduler.ensure(ctx)
        CleanLog.add("$what: schedule ${Scheduler.freq(ctx)}, ${if (missed) "a run was missed, starting it now" else "alarm set again"}")
        CleanJob.tidy(ctx)
        if (missed) Cleaner.start(ctx, late = true)
    }
}
