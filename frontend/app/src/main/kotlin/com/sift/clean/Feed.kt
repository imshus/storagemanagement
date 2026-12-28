package com.sift.clean

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/** The Activity page behind the bell: what was cleaned, moved, restored or changed. On the phone only. */
object Feed {
    class Entry(val icon: String, val title: String, val note: String, val at: Long, val unread: Boolean, val stats: List<Pair<String, String>>)

    private const val MAX = 60

    /** The Activity page is on screen: new entries are read at once. */
    @Volatile var open = false
    /** Called on the main thread after every change. */
    @Volatile var onChange: (() -> Unit)? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("feed", Context.MODE_PRIVATE)
    private fun raw(ctx: Context): JSONArray = try { JSONArray(prefs(ctx).getString("list", "[]")) } catch (_: Exception) { JSONArray() }

    @Synchronized
    fun add(ctx: Context, icon: String, title: String, note: String = "", stats: List<Pair<String, String>> = emptyList()) {
        val old = raw(ctx)
        val s = JSONArray()
        stats.forEach { s.put(JSONArray().put(it.first).put(it.second)) }
        val a = JSONArray().put(
            JSONObject().put("icon", icon).put("title", title).put("note", note)
                .put("at", System.currentTimeMillis()).put("unread", !open).put("stats", s),
        )
        for (i in 0 until minOf(old.length(), MAX - 1)) a.put(old.get(i))
        prefs(ctx).edit().putString("list", a.toString()).apply()
        changed()
    }

    fun list(ctx: Context): List<Entry> {
        val a = raw(ctx)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
            val s = o.optJSONArray("stats") ?: JSONArray()
            Entry(
                o.optString("icon"), o.optString("title"), o.optString("note"), o.optLong("at"), o.optBoolean("unread"),
                (0 until s.length()).mapNotNull { s.optJSONArray(it) }.map { it.optString(0) to it.optString(1) },
            )
        }
    }

    fun unread(ctx: Context): Int = list(ctx).count { it.unread }

    @Synchronized
    fun readAll(ctx: Context) {
        val a = raw(ctx)
        for (i in 0 until a.length()) a.optJSONObject(i)?.put("unread", false)
        prefs(ctx).edit().putString("list", a.toString()).apply()
        changed()
    }

    private fun changed() { Handler(Looper.getMainLooper()).post { onChange?.invoke() } }

    /** Every move, delete and restore passes through ServerSync.report: written here for the bell too. */
    fun report(ctx: Context, type: String, count: Int, bytes: Long, what: String?) {
        if (count <= 0) return
        val items = Ui.count(count, "item")
        val size = if (bytes > 0) Ui.size(bytes) else null
        val note = listOfNotNull(what, size).joinToString(" · ")
        when (type) {
            "trash" -> add(ctx, "trash", "$items moved to Trash", note)
            "restore" -> add(ctx, "check", "$items restored", note)
            "trash_deleted" -> add(ctx, "trash", "$items deleted for good", if (size != null) "$size freed" else "")
            "delete_forever" -> add(ctx, "trash", "$items deleted for good", if (size != null) "$size freed" else "")
            "cloud" -> add(ctx, "cloud", "$items moved to the cloud", if (size != null) "$size freed on this phone" else "")
            "scan" -> add(ctx, "scan", "${Ui.count(count, "photo")} read by the AI")
        }
    }

    fun icon(name: String): Int = when (name) {
        "clock" -> R.drawable.ic_clock
        "check" -> R.drawable.ic_check
        "gear" -> R.drawable.ic_gear
        "scan" -> R.drawable.ic_scan
        "cloud" -> R.drawable.ic_cloud
        "apps" -> R.drawable.ic_apps
        "google" -> R.drawable.ic_drive
        else -> R.drawable.ic_trash
    }
}
