package com.sift.clean

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object Scheduler {
    private fun pi(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, AlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun canExact(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    /**
     * Sets the next clean. Exact when "Alarms & reminders" is allowed for Sift; otherwise an
     * inexact alarm, which Android may run a little later (it still runs while the phone sleeps).
     */
    fun arm(ctx: Context, delayMs: Long): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val at = System.currentTimeMillis() + delayMs
        if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
        ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putLong("next_at", at).apply()
        return true
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(pi(ctx))
        ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).edit().remove("next_at").apply()
    }

    /** How often the clean runs: off, daily, every 3 days, weekly or custom. */
    enum class Freq(val days: Int) { OFF(0), DAILY(1), EVERY_3_DAYS(3), WEEKLY(7), CUSTOM(0) }

    fun freq(ctx: Context): Freq = try {
        Freq.valueOf(ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).getString("freq", "OFF") ?: "OFF")
    } catch (_: Exception) {
        Freq.OFF
    }

    /** The next 2:00 AM from now. */
    fun nextNight(): Long {
        val c = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 2)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= System.currentTimeMillis()) c.add(java.util.Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    /**
     * Sets the schedule: first run at [firstAt], then every [repeatDays] days (0 = once).
     * OFF cancels it. Exact when allowed, else a little later (see arm).
     */
    fun plan(ctx: Context, freq: Freq, firstAt: Long = nextNight(), repeatDays: Int = freq.days): Boolean {
        val p = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)
        if (freq == Freq.OFF) {
            cancel(ctx)
            p.edit().putString("freq", freq.name).putInt("repeat_min", 0).apply()
            return true
        }
        p.edit().putString("freq", freq.name).putInt("repeat_min", repeatDays * 24 * 60).apply()
        return arm(ctx, (firstAt - System.currentTimeMillis()).coerceAtLeast(5_000))
    }
}
