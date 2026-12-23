package com.sift.clean

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/**
 * Keeps the server in step with the app screens: device settings (What to clean, How often,
 * confidence, test mode), the list of photos on the phone, and the clean history.
 * Everything here is best effort: the app works the same when the server is unreachable,
 * and history events wait on the phone until they can be sent.
 */
object ServerSync {
    private const val PENDING = "pending_events"
    private const val MAX_PENDING = 200

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)

    // ------------------------------------------------------------ settings

    fun minConfPct(ctx: Context): Int {
        val saved = prefs(ctx).getInt("min_conf_pct", 0)
        if (saved > 0) return saved
        return Math.round((Rules.load(ctx).firstOrNull()?.minConf ?: 0.9) * 100).toInt()
    }

    /** This phone's settings in the server's shape. */
    fun localSettings(ctx: Context): JSONObject {
        val p = prefs(ctx)
        var freq = Scheduler.freq(ctx)
        val nextAt = p.getLong("next_at", 0L)
        if (freq == Scheduler.Freq.CUSTOM && nextAt <= 0L) freq = Scheduler.Freq.OFF
        val time = if (nextAt > 0L) {
            val c = Calendar.getInstance().apply { timeInMillis = nextAt }
            String.format("%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
        } else {
            "02:00"
        }
        val schedule = JSONObject()
            .put("freq", freq.name.lowercase())
            .put("time", time)
            .put("first_at", if (nextAt > 0L) nextAt else JSONObject.NULL)
            .put("repeat_days", p.getInt("repeat_min", 0) / (24 * 60))
        return JSONObject()
            .put("kinds", JSONArray(Rules.load(ctx).map { it.category }))
            .put("min_conf", (minConfPct(ctx).coerceIn(70, 100)) / 100.0)
            .put("test_mode", Rules.dryRun(ctx))
            .put("schedule", schedule)
    }

    /** Sends this phone's settings (after any change on the screens). */
    fun pushSettings(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            try {
                if (Backend.isConnected(app)) Backend.putSettings(app, localSettings(app))
            } catch (e: Exception) {
                CleanLog.add("settings not sent to the server: ${e.message}")
            }
        }.start()
    }

    /** Right after (re)registering: take the server's saved settings (true), or give it ours. */
    fun pullOrPushSettings(ctx: Context): Boolean {
        val s = Backend.getSettings(ctx)
        if (s.optLong("updated_at", 0L) > 0L) {
            apply(ctx, s)
            CleanLog.add("settings restored from the server")
            return true
        }
        Backend.putSettings(ctx, localSettings(ctx))
        return false
    }

    /** Applies server settings on the phone: rules, confidence, test mode and the schedule. */
    fun apply(ctx: Context, s: JSONObject) {
        val pct = Math.round(s.optDouble("min_conf", 0.9) * 100).toInt().coerceIn(70, 100)
        val kinds = s.optJSONArray("kinds") ?: JSONArray()
        val rules = (0 until kinds.length()).map { kinds.getString(it) }.filter { it in Rules.TRASHABLE }.map { Rules.Rule(it, pct / 100.0) }
        Rules.save(ctx, rules)
        prefs(ctx).edit().putInt("min_conf_pct", pct).apply()
        Rules.setDryRun(ctx, s.optBoolean("test_mode", true))

        val sch = s.optJSONObject("schedule") ?: return
        val freq = try { Scheduler.Freq.valueOf(sch.optString("freq", "off").uppercase()) } catch (_: Exception) { Scheduler.Freq.OFF }
        val days = sch.optInt("repeat_days", freq.days)
        val (h, m) = sch.optString("time", "02:00").split(':').map { it.toIntOrNull() ?: 0 }.let { (it.getOrElse(0) { 2 }) to (it.getOrElse(1) { 0 }) }
        when (freq) {
            Scheduler.Freq.OFF -> Scheduler.plan(ctx, freq)
            Scheduler.Freq.CUSTOM -> {
                var at = sch.optLong("first_at", 0L)
                val step = days * 24L * 3600 * 1000
                while (at in 1..System.currentTimeMillis() && step > 0) at += step
                if (at > System.currentTimeMillis()) Scheduler.plan(ctx, freq, at, days) else Scheduler.plan(ctx, Scheduler.Freq.OFF)
            }
            else -> Scheduler.plan(ctx, freq, nextAt(h, m), freq.days)
        }
    }

    private fun nextAt(hour: Int, minute: Int): Long {
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    // ------------------------------------------------------------ inventory

    /** Sends the hashes of every photo on the phone (after a scan), in parts the proxy accepts. */
    fun sendInventory(ctx: Context, hashes: Collection<String>): String {
        val syncId = UUID.randomUUID().toString().replace("-", "").take(24)
        val parts = hashes.toList().chunked(4000).ifEmpty { listOf(emptyList()) }
        var total = 0
        parts.forEachIndexed { i, part ->
            val r = Backend.inventory(ctx, syncId, part, done = i == parts.size - 1)
            if (i == parts.size - 1) total = r.optInt("total", hashes.size)
        }
        return "server now knows the $total photos on this phone"
    }

    // ------------------------------------------------------------ history

    /** Records one history event (trash, delete_forever, restore, trash_deleted, clean_run, scan) and sends it. */
    fun report(
        ctx: Context,
        type: String,
        count: Int,
        bytes: Long = 0,
        failed: Int = 0,
        kinds: Map<String, Int> = emptyMap(),
        hashes: Collection<String> = emptyList(),
        testMode: Boolean = false,
        /** What the files are, for the Activity page on the phone only. */
        what: String? = null,
    ) {
        if (count == 0 && failed == 0 && type != "clean_run") return
        Feed.report(ctx, type, count, bytes, what)
        val e = JSONObject()
            .put("type", type)
            .put("at", System.currentTimeMillis())
            .put("count", count)
            .put("bytes", bytes)
            .put("failed", failed)
            // The server knows photo kinds only; audio kinds stay on the phone.
            .put("kinds", JSONObject(kinds.filter { it.value > 0 && (it.key in Rules.TRASHABLE || it.key in Rules.PROTECTED) }))
            .put("test_mode", testMode)
        if (hashes.isNotEmpty()) e.put("hashes", JSONArray(hashes.take(5000)))
        synchronized(this) {
            val q = pending(ctx)
            q.put(e)
            while (q.length() > MAX_PENDING) q.remove(0)
            prefs(ctx).edit().putString(PENDING, q.toString()).apply()
        }
        val app = ctx.applicationContext
        Thread { flush(app) }.start()
    }

    private fun pending(ctx: Context): JSONArray =
        try { JSONArray(prefs(ctx).getString(PENDING, "[]")) } catch (_: Exception) { JSONArray() }

    /** Sends events that are waiting on the phone. Safe to call any time. */
    fun flush(ctx: Context) {
        synchronized(this) {
            val q = pending(ctx)
            if (q.length() == 0 || !Backend.isConnected(ctx)) return
            try {
                for (start in 0 until q.length() step 100) {
                    val part = JSONArray()
                    for (i in start until minOf(start + 100, q.length())) part.put(q.get(i))
                    Backend.events(ctx, part)
                }
                prefs(ctx).edit().putString(PENDING, "[]").apply()
            } catch (e: Backend.ApiException) {
                // The server refused them (for example an older server): resending will not help.
                if (e.code == 400) prefs(ctx).edit().putString(PENDING, "[]").apply()
                CleanLog.add("history not sent: ${e.message}")
            } catch (e: Exception) {
                CleanLog.add("history not sent yet (${q.length()} waiting): ${e.message}")
            }
        }
    }
}
