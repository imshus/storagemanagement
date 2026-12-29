package com.sift.clean

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import java.util.Locale

/** Which words the phone's own app pages use, and what may be tapped there. Plain Kotlin so it can be tested on a PC. */
class CacheWords(clear: Set<String>, storage: Set<String>, data: Set<String>) {
    /** Never tapped: these delete what the app has saved. */
    private val never = (data.map(::plain) + DATA).toSet()
    private val clears = (clear.map(::plain) + CLEAR).toSet() - never
    private val storages = (storage.map(::plain) + STORAGE).toSet() - never

    fun clear(t: String) = plain(t) in clears
    fun storage(t: String) = plain(t) in storages
    /** Would a tap here delete more than a cache? */
    fun data(t: String) = plain(t).let { it in never || it !in clears && it !in storages && RISKY.any(it::contains) }

    companion object {
        fun plain(t: String) = t.replace('\u00A0', ' ').replace('\n', ' ').trim().lowercase(Locale.ROOT)
        // Phones whose Settings app does not give away its words: English and Hindi.
        private val CLEAR = setOf("clear cache", "clear cached data", "delete cache", "कैश साफ़ करें", "कैश साफ करें", "कैश मिटाएं", "कैश मिटाएँ", "कैश हटाएं", "कैशे साफ़ करें", "कैशे साफ करें", "कैश क्लियर करें")
        private val STORAGE = setOf("storage", "storage & cache", "storage and cache", "storage usage", "storage used", "storage space", "स्टोरेज", "स्टोरेज और कैश", "स्टोरेज और कैश मेमोरी", "स्टोरेज उपयोग", "स्टोरेज का उपयोग", "मेमोरी", "संग्रहण", "संग्रहण उपयोग")
        private val DATA = setOf("clear data", "clear storage", "clear all data", "clear app data", "delete data", "delete app data", "manage space", "manage storage", "डेटा साफ़ करें", "डेटा साफ करें", "डेटा मिटाएं", "स्टोरेज खाली करें", "मेमोरी खाली करें", "सभी डेटा साफ़ करें")
        private val RISKY = listOf("clear data", "delete data", "clear storage", "app data", "all data", "uninstall", "डेटा")
    }
}

/**
 * Clears the cache of other apps with one tap. Android lets no app do that by itself; only the page every app
 * has in the phone's Settings can. The person switches this helper on once, under Accessibility; then Swift
 * opens those pages one after another behind a cover and taps "Clear cache" there. It looks at the pages of
 * the Settings app and at nothing else, only while a cleaning runs, and it never taps "Clear data".
 * It is only in the version for installing over USB; the one for Google Play is without it.
 */
@SuppressLint("AccessibilityPolicy")
class CacheHelper : AccessibilityService() {
    class Target(val pkg: String, val name: String)
    /** What came of a cleaning. */
    class Result(val cleared: List<String>, val freed: Long, /** Their cache is still there after "Clear cache". */ val stuck: Set<String>, /** Their page was not understood. */ val lost: List<Target>, val stopped: Boolean)
    private enum class Got { CLEARED, NOTHING, STUCK, LOST }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var stop = false
    private var cover: Cover? = null

    override fun onServiceConnected() { live = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {} // pages are read only while a cleaning runs
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean { away(); return super.onUnbind(intent) }
    override fun onDestroy() { away(); super.onDestroy() }

    private fun away() {
        if (live === this) live = null
        stop = true
        cover?.close()
        cover = null
    }

    private fun run(l: List<Target>) {
        stop = false
        val c = try { Cover(l.size).also { cover = it } } catch (e: Exception) { CleanLog.add("CACHE: no cover (${e.javaClass.simpleName})"); null }
        if (c == null) return end(Result(emptyList(), 0, emptySet(), l, false))
        Thread({
            val r = try { clean(l, c) } catch (e: Throwable) {
                CleanLog.add("CACHE: ${e.javaClass.simpleName}: ${e.message}")
                Result(emptyList(), 0, emptySet(), l, false)
            }
            // Back to Swift behind the cover, so the pages of Settings are never seen.
            try { startActivity(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)) } catch (_: Exception) {}
            SystemClock.sleep(500)
            main.post { c.close(); cover = null; end(r) }
        }, "cache").start()
    }

    private fun end(r: Result) {
        busy = false
        result = r
        onDone?.invoke()
    }

    private fun clean(l: List<Target>, cover: Cover): Result {
        val words = words()
        val pages = pages()
        val cleared = ArrayList<String>()
        val stuck = HashSet<String>()
        var freed = 0L
        var at = 0
        fun all(targets: List<Target>, first: Boolean): List<Target> {
            val lost = ArrayList<Target>()
            for (t in targets) {
                if (stop) break
                at = minOf(at + 1, l.size)
                val n = at
                main.post { cover.show(n, t.name, freed) }
                val before = AppSizes.cache(this, t.pkg)
                when (if (t.pkg == packageName) own(this) else one(t, before, words, pages)) {
                    Got.CLEARED -> { cleared.add(t.pkg); freed += maxOf(0L, before - maxOf(0L, AppSizes.cache(this, t.pkg))) }
                    Got.NOTHING -> {}
                    Got.STUCK -> stuck.add(t.pkg)
                    // Two pages in a row that are not what is expected: this phone's Settings are different.
                    Got.LOST -> { lost.add(t); if (first && cleared.isEmpty() && lost.size >= 2) { lost.addAll(targets.drop(targets.indexOf(t) + 1)); break } }
                }
            }
            return lost
        }
        var lost = all(l, first = true)
        // A page can be slow once: those are tried again when the others worked.
        if (lost.isNotEmpty() && cleared.isNotEmpty() && !stop) { at -= lost.size; lost = all(lost, first = false) }
        CleanLog.add("CACHE: ${cleared.size} of ${l.size} cleared, ${Ui.size(freed)}, ${stuck.size} kept theirs, ${lost.size} not understood${if (stop) ", stopped" else ""}")
        return Result(cleared, freed, stuck, lost, stop)
    }

    // ------------------------------------------------------------ one app

    private fun one(t: Target, before: Long, words: CacheWords, pages: Set<String>): Got {
        if (before in 0 until AppSizes.LEAST) return Got.NOTHING
        val from = SystemClock.elapsedRealtime()
        fun since() = SystemClock.elapsedRealtime() - from
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", t.pkg, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
            )
        } catch (_: Exception) { return Got.LOST }
        var inside = 0L // when "Storage" was tapped
        var grey = 0L // since when "Clear cache" is there but cannot be tapped
        var moved = 0L
        var moves = 0
        var last: List<AccessibilityNodeInfo> = emptyList()
        while (!stop && since() < LIMIT) {
            SystemClock.sleep(90)
            val root = page(pages) ?: continue
            val all = flat(root)
            if (all.isEmpty()) continue
            last = all
            // Not the page of the app before this one, which is still there for a moment.
            if (inside == 0L && since() < 3500 && all.none { says(it).equals(t.name.trim(), ignoreCase = true) }) continue
            val clear = all.firstOrNull { words.clear(says(it)) }
            if (clear != null) {
                val b = button(clear, words)
                if (b != null && b.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return gone(t, before)
                // Grey: its size is still being worked out, or this app has no cache that may be cleared.
                if (grey == 0L) grey = since()
                if (since() - grey > 1800) return if (AppSizes.cache(this, t.pkg) in 0 until AppSizes.LEAST) Got.NOTHING else Got.STUCK
                continue
            }
            if (inside == 0L || since() - inside > 2500) {
                val row = all.filter { words.storage(says(it)) }.firstNotNullOfOrNull { button(it, words) }
                if (row != null && row.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { inside = since(); moved = inside; moves = 0; continue }
            }
            if (since() - moved > 900 && moves < 6) {
                all.firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                moved = since()
                moves++
            }
        }
        if (!stop && !told) { // once, to learn the words of a phone that is different
            told = true
            CleanLog.add("CACHE: no \"Clear cache\" on ${last.firstOrNull()?.packageName}, ${if (inside > 0) "in" else "before"} Storage: " + last.map(::says).filter { it.length in 2..28 && !it.equals(t.name, true) }.distinct().take(30))
        }
        return Got.LOST
    }

    private var told = false

    /** Waits until the cache is really gone. */
    private fun gone(t: Target, before: Long): Got {
        val end = SystemClock.elapsedRealtime() + 5000
        var now = before
        while (SystemClock.elapsedRealtime() < end && !stop) {
            SystemClock.sleep(120)
            now = AppSizes.cache(this, t.pkg)
            if (now < AppSizes.LEAST || now < before / 2) return Got.CLEARED
        }
        return if (now < before - before / 5) Got.CLEARED else Got.STUCK
    }

    // --------------------------------------------------- pages of Settings

    /** The apps that show the page of an app on this phone. */
    private fun pages(): Set<String> = setOfNotNull("com.android.settings", try { packageManager.resolveActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)), 0)?.activityInfo?.packageName?.takeIf { it != "android" } } catch (_: Exception) { null })

    private fun page(pages: Set<String>): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 33) clearCache() // what the page looked like a moment ago
        fun ours(n: AccessibilityNodeInfo?) = n?.takeIf { it.packageName?.toString() in pages }
        return try { ours(rootInActiveWindow) ?: windows.firstNotNullOfOrNull { ours(it.root) } } catch (_: Exception) { null }
    }

    private fun flat(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = arrayListOf(root)
        var i = 0
        while (i < out.size && out.size < 600) { val n = out[i++]; for (k in 0 until n.childCount) n.getChild(k)?.let(out::add) }
        return out
    }

    private fun says(n: AccessibilityNodeInfo): String = (n.text ?: n.contentDescription)?.toString()?.trim() ?: ""

    /** What a finger would hit at [n]; null when it is grey, cannot be tapped or would do more than wanted. */
    private fun button(n: AccessibilityNodeInfo, words: CacheWords): AccessibilityNodeInfo? {
        var x: AccessibilityNodeInfo? = n
        for (up in 0..3) {
            val v = x ?: return null
            if (v.isClickable) return v.takeIf { it.isEnabled && n.isEnabled && flat(it).none { k -> words.data(says(k)) } }
            x = v.parent
        }
        return null
    }

    /** The words of this phone's Settings app, in the language it is set to. */
    private fun words(): CacheWords {
        val clear = HashSet<String>()
        val storage = HashSet<String>()
        val data = HashSet<String>()
        for (p in pages()) try {
            val r = packageManager.getResourcesForApplication(p)
            @SuppressLint("DiscouragedApi")
            fun take(to: HashSet<String>, vararg names: String) { for (n in names) { val id = r.getIdentifier(n, "string", p); if (id != 0) r.getString(id).takeIf { it.isNotBlank() && '%' !in it }?.let(to::add) } }
            take(clear, "clear_cache_btn_text", "clear_cache", "app_clear_cache")
            take(storage, "storage_settings_for_app", "storage_settings", "storage_label", "application_storage", "storage_use", "storage_usage", "app_storage_usage")
            take(data, "clear_user_data_text", "clear_data", "app_clear_data", "manage_space_text", "clear_all_data")
        } catch (_: Exception) {}
        return CacheWords(clear, storage, data)
    }

    // --------------------------------------------------------------- cover

    /** Lies over the whole screen while the pages of Settings come and go: how far it is, and Stop. */
    private inner class Cover(private val of: Int) {
        private val kit = Kit(ContextThemeWrapper(this@CacheHelper, if (Ui.dark) R.style.AppDark else R.style.AppLight))
        private val windows = getSystemService(WINDOW_SERVICE) as WindowManager
        private val count = kit.text("", 13f, Ui.MUTED, 600)
        private val name = kit.text("", 15f, weight = 700).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER }
        private val freed = kit.text("", 13f, Ui.GOOD, 700)
        private val bar = ProgressBar(kit.ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = of; progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT) }
        private val view = FrameLayout(kit.ctx)
        private var open = true

        init {
            val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
            fun lp(w: Int, top: Int) = LinearLayout.LayoutParams(w, wrap).apply { topMargin = kit.dp(top); gravity = Gravity.CENTER_HORIZONTAL }
            val col = kit.column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                addView(kit.badge(R.drawable.ic_sweep, Ui.ACCENT, Ui.SOFT).apply { (getChildAt(0).layoutParams as FrameLayout.LayoutParams).run { width = kit.dp(30); height = kit.dp(30) } }, LinearLayout.LayoutParams(kit.dp(64), kit.dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                addView(kit.text(if (of == 1) "Clearing the cache" else "Clearing every cache", 20f).apply { typeface = Ui.serif() }, lp(wrap, 18))
                addView(name, lp(kit.dp(260), 14))
                addView(bar, lp(kit.dp(220), 12))
                addView(count, lp(wrap, 6))
                addView(freed, lp(wrap, 4))
                addView(kit.button("Stop") { stop = true; name.text = "Stopping…" }, LinearLayout.LayoutParams(kit.dp(160), wrap).apply { topMargin = kit.dp(26); gravity = Gravity.CENTER_HORIZONTAL })
            }
            view.setBackgroundColor(Ui.BG)
            view.isClickable = true // no tap reaches the page below
            view.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, PixelFormat.OPAQUE,
            )
            if (Build.VERSION.SDK_INT >= 28) p.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            windows.addView(view, p)
        }

        fun show(at: Int, app: String, bytes: Long) {
            if (!open || stop) return
            name.text = app
            bar.progress = at - 1
            bar.visibility = if (of > 1) View.VISIBLE else View.GONE
            count.text = if (of > 1) "$at of $of" else ""
            freed.text = if (bytes > 0) "${Ui.size(bytes)} cleared" else ""
        }

        fun close() {
            if (!open) return
            open = false
            try { windows.removeViewImmediate(view) } catch (_: Exception) {}
        }
    }

    companion object {
        /** So long one app may take. */
        private const val LIMIT = 9000L

        @SuppressLint("StaticFieldLeak") // set and cleared by the service itself
        @Volatile private var live: CacheHelper? = null
        /** Is it in this version of the app? */
        val here: Boolean get() = BuildConfig.CACHE_HELPER
        val ready: Boolean get() = live != null
        var busy = false
            private set
        /** Told on the main thread when a cleaning is over; what came of it is in [take]. */
        var onDone: (() -> Unit)? = null
        private var result: Result? = null
        fun take(): Result? = result.also { result = null }

        /** Clears these one after the other, at once. False: the helper is not switched on, or already at work. */
        fun clear(l: List<Target>): Boolean {
            val s = live ?: return false
            if (busy || l.isEmpty()) return false
            busy = true
            s.run(l)
            return true
        }

        /** Swift's own cache needs no helper. */
        private fun own(ctx: Context): Got {
            if (Cloud.running) return Got.NOTHING // files on their way are in there
            for (d in listOfNotNull(ctx.cacheDir, ctx.codeCacheDir) + ctx.externalCacheDirs.filterNotNull()) d.listFiles()?.forEach { it.deleteRecursively() }
            return Got.CLEARED
        }
        fun clearOwn(ctx: Context) { own(ctx) }

        /** Is the switch in the phone's settings on? The phone may still need a moment to start the helper. */
        fun on(ctx: Context): Boolean {
            val me = ComponentName(ctx, CacheHelper::class.java)
            return Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        /** Opens the page with the switch; many phones light up the right row. */
        fun ask(act: Activity): Boolean {
            val me = ComponentName(act, CacheHelper::class.java).flattenToString()
            return try {
                act.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", me).putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", me) }))
                true
            } catch (_: Exception) { false }
        }
    }
}
