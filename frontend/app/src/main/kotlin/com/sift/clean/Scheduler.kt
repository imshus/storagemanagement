package com.sift.clean

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object Scheduler {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)

    private fun pi(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, AlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** What the phone opens when its next alarm is tapped. */
    private fun open(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    fun canExact(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    /** The planned time of the next clean, 0 = none. */
    fun nextAt(ctx: Context): Long = prefs(ctx).getLong("next_at", 0L)

    /**
     * Sets the next clean. Exact when "Alarms & reminders" is allowed for Swift; otherwise an
     * inexact alarm, which Android may run a little later (it still runs while the phone sleeps).
     * A background job shortly after it takes over when the alarm never comes. On a phone that has
     * swallowed one before, it is set like the alarm of the clock app, which no battery saver holds back.
     */
    fun arm(ctx: Context, planned: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val at = maxOf(planned, System.currentTimeMillis() + 5_000)
        prefs(ctx).edit().putLong("next_at", planned).apply()
        try {
            if (canExact(ctx) && prefs(ctx).getBoolean("strong_alarm", false)) am.setAlarmClock(AlarmManager.AlarmClockInfo(at, open(ctx)), pi(ctx))
            else if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
        } catch (e: SecurityException) { // the permission was taken away a moment ago
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
        }
        CleanJob.backup(ctx, at)
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(pi(ctx))
        CleanJob.cancel(ctx)
        prefs(ctx).edit().remove("next_at").apply()
    }

    /** A run starts now: plans the one after it, at the same time of day. */
    fun started(ctx: Context) {
        val days = prefs(ctx).getInt("repeat_min", 0) / (24 * 60)
        val now = System.currentTimeMillis()
        if (days <= 0) {
            CleanJob.cancel(ctx)
            prefs(ctx).edit().remove("next_at").apply()
            return
        }
        val planned = nextAt(ctx).takeIf { it > 0 } ?: now
        // Never earlier than what is planned already: two wake-ups for one run count once.
        arm(ctx, if (planned > now) planned else RunTimes.following(planned, days, now))
    }

    /**
     * Puts the alarm back. A force stop, a battery saver, an app update or taking away "Alarms &
     * reminders" removes it, and Android says nothing: so this runs each time the app or the phone
     * starts, and once a day. True when a planned run was missed or cut off, and is to start now.
     */
    fun ensure(ctx: Context): Boolean {
        if (freq(ctx) == Freq.OFF) return false
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        if (!Cleaner.running && RunTimes.cut(p.getLong("run_open", 0L), p.getInt("run_tries", 0), now)) return true
        val next = nextAt(ctx)
        if (next <= 0) {
            if (prefs(ctx).getInt("repeat_min", 0) > 0) arm(ctx, RunTimes.nextAt(minute(ctx), now))
            return false // a clean planned once is done
        }
        if (RunTimes.missed(next, now)) return true
        arm(ctx, next)
        return false
    }

    /** How often the clean runs: off, daily, every 3 days, weekly or custom. */
    enum class Freq(val days: Int) { OFF(0), DAILY(1), EVERY_3_DAYS(3), WEEKLY(7), CUSTOM(0) }

    fun freq(ctx: Context): Freq = try {
        Freq.valueOf(prefs(ctx).getString("freq", "OFF") ?: "OFF")
    } catch (_: Exception) {
        Freq.OFF
    }

    /** The time of day of the clean, in minutes after midnight; 2:00 AM until another is chosen. */
    fun minute(ctx: Context): Int = prefs(ctx).getInt("run_minute", 2 * 60).coerceIn(0, 24 * 60 - 1)

    /** The first run for [freq] at the chosen time of day: tomorrow, or after 3 or 7 days. */
    fun firstRun(ctx: Context, freq: Freq, minute: Int = minute(ctx)): Long =
        RunTimes.nextAt(minute, System.currentTimeMillis(), maxOf(0, freq.days - 1))

    /**
     * Sets the schedule: first run at [firstAt], then every [repeatDays] days (0 = once).
     * OFF cancels it. Exact when allowed, else a little later (see arm).
     */
    fun plan(ctx: Context, freq: Freq, firstAt: Long = firstRun(ctx, freq), repeatDays: Int = freq.days) {
        if (freq == Freq.OFF) {
            cancel(ctx)
            prefs(ctx).edit().putString("freq", freq.name).putInt("repeat_min", 0).apply()
            return
        }
        prefs(ctx).edit().putString("freq", freq.name).putInt("repeat_min", repeatDays * 24 * 60).putInt("run_minute", RunTimes.minuteOf(firstAt)).apply()
        arm(ctx, firstAt)
    }
}
