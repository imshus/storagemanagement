package com.sift.clean

import java.util.Calendar
import java.util.TimeZone

/** When the scheduled clean runs. Plain Kotlin so it can be tested on a PC. */
object RunTimes {
    private const val DAY = 24L * 3600 * 1000

    /** Android may run an alarm a little late; after this long it counts as missed. */
    private const val LATE_MS = 15L * 60_000

    /**
     * The run after [planned], [days] days apart. Counted from the planned time and not from the
     * moment the alarm came, so a late alarm does not push every later run back.
     */
    fun following(planned: Long, days: Int, now: Long, zone: TimeZone = TimeZone.getDefault()): Long {
        val step = maxOf(1, days)
        val c = Calendar.getInstance(zone).apply { timeInMillis = planned }
        val behind = (now - planned) / DAY / step
        if (behind > 1) c.add(Calendar.DAY_OF_YEAR, ((behind - 1) * step).toInt())
        while (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, step)
        return c.timeInMillis
    }

    /** The next time the clock shows [minute] minutes after midnight, and [skipDays] days after that. */
    fun nextAt(minute: Int, now: Long, skipDays: Int = 0, zone: TimeZone = TimeZone.getDefault()): Long {
        val c = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, minute / 60)
            set(Calendar.MINUTE, minute % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
        if (skipDays > 0) c.add(Calendar.DAY_OF_YEAR, skipDays)
        return c.timeInMillis
    }

    /** Minutes after midnight of a moment. */
    fun minuteOf(at: Long, zone: TimeZone = TimeZone.getDefault()): Int =
        Calendar.getInstance(zone).apply { timeInMillis = at }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }

    fun missed(planned: Long, now: Long): Boolean = planned > 0 && now - planned > LATE_MS

    /**
     * A run began at [began] and never said that it was done: the phone stopped the app in between.
     * It is made up for, but not more than [MOST] times, or a run that breaks the app would do so again and again.
     */
    fun cut(began: Long, tries: Int, now: Long): Boolean = began > 0 && tries < MOST && now - began > 60_000

    private const val MOST = 3

    /** Is the Trash of the day that began at [day] to be deleted? Its last file came just before midnight and has 7 full days too. */
    fun trashOver(day: Long, days: Int, now: Long): Boolean = now - day >= (days + 1) * DAY
}
