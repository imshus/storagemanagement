package com.sift.clean

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Every app on the phone and how much space it takes. Read on the phone only, nothing is saved or sent. */
object AppSizes {
    /** The three sizes are -1 without Usage access. */
    class App(
        val pkg: String, val name: String, /** App and data, with the cache. */ val bytes: Long, val cache: Long,
        /** The part of the cache Android can clear for all apps at once; -1 = this Android does not tell. */ val shared: Long,
        val group: String, /** Put here by the user: can be uninstalled. */ val own: Boolean,
    )

    @Volatile var last: List<App>? = null
        private set

    fun allowed(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun installed(ctx: Context, pkg: String): Boolean = try { ctx.packageManager.getApplicationInfo(pkg, 0); true } catch (_: PackageManager.NameNotFoundException) { false }

    fun forget(pkg: String) { last = last?.filter { it.pkg != pkg } }

    /** Biggest first. [elsewhere]: files counted in other parts (WhatsApp's photos), by the app they belong to. Not on the main thread. */
    fun load(ctx: Context, elsewhere: Map<String, Long>): List<App> {
        val pm = ctx.packageManager
        val stats = if (allowed(ctx)) ctx.getSystemService(StorageStatsManager::class.java) else null
        val out = ArrayList<App>()
        for (a in pm.getInstalledApplications(0)) {
            if (a.storageUuid != StorageManager.UUID_DEFAULT) continue
            val s = if (stats == null) null else try { stats.queryStatsForPackage(a.storageUuid, a.packageName, Process.myUserHandle()) } catch (_: Exception) { continue }
            @Suppress("DEPRECATION")
            val game = a.flags and ApplicationInfo.FLAG_IS_GAME != 0
            val system = a.flags and ApplicationInfo.FLAG_SYSTEM != 0
            out.add(
                App(
                    a.packageName, pm.getApplicationLabel(a).toString(),
                    if (s == null) -1 else maxOf(0L, s.appBytes + s.dataBytes - (elsewhere[a.packageName] ?: 0L)),
                    s?.cacheBytes ?: -1,
                    if (s != null && Build.VERSION.SDK_INT >= 31) s.externalCacheBytes else -1,
                    FileGroups.app(a.packageName, a.category, game, system), !system && a.packageName != ctx.packageName,
                ),
            )
        }
        return out.sortedByDescending { it.bytes }.also { last = it }
    }
}

/** "Apps" on the phone wheel: every app with its cache and Uninstall, and what else is counted there. */
class AppsTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Apps and system"

    private var apps: List<AppSizes.App>? = AppSizes.last
    private var loading = false
    private var again = false
    private val picked = HashSet<String>()
    private var sort = 0
    /** An app whose cache page was opened, with its cache before; "" = the caches of all apps. */
    private var watched: Pair<String, Long>? = null
    private var clearedAll = false
    private val pics = LruCache<String, Drawable>(80)

    private class Row(val root: View, val pic: ImageView, val name: TextView, val sub: TextView, val broom: View, val bin: View, val check: CheckDot, val tick: View)

    private val find = SearchBox(this, "Search an app") { filter() }
    private var meta: Pair<String, String>? = null
    override fun meta() = meta
    private val bar = SplitBar(ctx)
    private val access = column()
    private val cacheBox = column()
    private val rest = column()
    private val list: CardList<AppSizes.App, Row> = CardList(this, ::make, ::bind)
    override val view: View

    init {
        val head = column()
        head.addView(bar, lp(MATCH, dp(12), l = 4, t = 4, r = 4, b = 14))
        head.addView(access)
        head.addView(cacheBox)
        head.addView(Seg(ctx, listOf("Largest", "Most cache", "Name")) { sort = it; filter(); list.view.setSelection(0) }.apply { choose(0) }, lp(b = 12))
        list.header(head)
        list.footer(rest)
        list.start()
        // The search stays on screen while the list below it is scrolled.
        view = column().apply {
            addView(find.view, lp(MATCH, dp(46), l = 16, t = 8, r = 16, b = 4))
            addView(list.view, lp(MATCH, 0, 1f))
        }
    }

    override fun shown() { show(); measure() }
    override fun update() { if (host.page == MainActivity.Page.APPS) shown() }

    fun reset() { picked.clear(); find.empty(); watched = null; list.view.setSelection(0) }

    override fun dock(): List<Pill> {
        val l = apps.orEmpty().filter { it.pkg in picked }
        if (l.isEmpty()) return emptyList()
        val bytes = l.sumOf { maxOf(0L, it.bytes) }
        return listOf(Pill("Uninstall · ${fmt(l.size)}" + if (bytes > 0) " · ${Ui.size(bytes)}" else "", R.drawable.ic_trash, red = true) { uninstall(l) })
    }

    private fun measure() {
        val s = host.snap ?: return
        if (loading) { again = true; return }
        loading = true
        val app = ctx.applicationContext
        val elsewhere = HashMap<String, Long>()
        for (w in s.wa) OWNER.find(w.path)?.let { elsewhere.merge(it.groupValues[1], w.size, Long::plus) }
        Thread {
            val l = try { AppSizes.load(app, elsewhere) } catch (e: Exception) { CleanLog.add("APPS: ${e.javaClass.simpleName}: ${e.message}"); null }
            host.runOnUiThread {
                loading = false
                if (host.isDestroyed) return@runOnUiThread
                if (l != null) apps = l
                show()
                if (again) { again = false; measure() } else if (l != null) cleared(l)
            }
        }.start()
    }

    /** Says how much cache is gone since the page for it was opened. */
    private fun cleared(now: List<AppSizes.App>) {
        val (pkg, before) = watched ?: return
        val a = now.firstOrNull { it.pkg == pkg }
        val left = if (pkg.isEmpty()) now.sumOf { maxOf(0L, it.cache) } else a?.cache ?: return
        val inside = if (a == null && left >= MIN_CACHE) "${Ui.size(left)} is left inside the apps: tap the broom of an app" else ""
        if (before - left >= MIN_CACHE) host.toast((if (a != null) "${a.name}: " else "") + "${Ui.size(before - left)} cache cleared" + if (inside.isEmpty()) "" else ". $inside")
        else if (clearedAll) host.toast(inside.ifEmpty { "Nothing to clear" })
        else return // not cleared, or not yet
        watched = null
        clearedAll = false
    }

    // ----------------------------------------------------------------- page

    private class Part(val name: String, val sub: String, val icon: Int, val color: Int, val bytes: Long, val tap: (() -> Unit)?)

    private fun show() {
        val s = host.snap ?: return
        val l = apps
        val sized = l != null && l.any { it.bytes >= 0 } && AppSizes.allowed(ctx)
        l?.let { a -> picked.retainAll(a.mapTo(HashSet()) { it.pkg }) }
        meta = Ui.size(s.size(Stock.OTHER)) to if (l == null) "Reading your apps…" else "${Ui.count(l.size, "app")} and the system"

        val music = s.clips.filter { it.kind != "call_recording" && !Stock.inWhatsApp(it.path) && !FileGroups.onCard(it.path) }.sumOf { it.size }
        val parts = arrayListOf(
            Part("WhatsApp files", "Photos, videos, voice notes, documents", R.drawable.ic_chat, Ui.DOCS, s.waTotal) { host.home.openPage(1, smooth = false); host.go(MainActivity.Page.HOME) },
            Part("Music and other audio", "Everything that is not a call recording", R.drawable.ic_audio, Ui.AUDIO, music) { host.go(MainActivity.Page.AUDIO_KINDS) },
            Part("Installer files", "APK files; the installed apps do not need them", R.drawable.ic_apps, Ui.SKY, s.size(FileGroups.INSTALLERS)) { host.openKind(FileGroups.INSTALLERS) },
            Part("Other files", "Zip files, WhatsApp backups, picture cache", R.drawable.ic_dots, Ui.OTHER, s.size(FileGroups.THUMBS) + s.size(FileGroups.OTHER), null),
        )
        val mine = if (sized) l.orEmpty().sumOf { maxOf(0L, it.bytes) } else 0L
        parts.sortByDescending { it.bytes }
        val left = s.size(Stock.OTHER) - parts.sumOf { it.bytes } - mine
        parts.add(Part(if (sized) "Android system" else "Apps and Android system", if (sized) "Cannot be cleaned" else "Not split yet", R.drawable.ic_gear, Ui.OTHER, left, null))
        parts.removeAll { it.bytes <= 0 }

        val kinds = if (sized) l.orEmpty().groupBy { it.group }.map { (g, a) -> color(g) to a.sumOf { maxOf(0L, it.bytes) } }.sortedByDescending { it.second } else emptyList()
        bar.set(kinds + parts.map { it.color to it.bytes })

        access.removeAllViews()
        if (!AppSizes.allowed(ctx)) {
            val c = card(access)
            c.addView(text("See what each app takes", 15f, weight = 700))
            c.addView(text("Allow Usage access for Swift. It is used only for the size and the cache of each app; the list stays on this phone.", 13f, Ui.MUTED), lp(t = 2, b = 12))
            c.addView(button("Allow", Style.PRIMARY) { ask(host) })
        }
        cacheBox.removeAllViews()
        val cache = l.orEmpty().sumOf { maxOf(0L, it.cache) }
        if (cache > 0) {
            // Before Android 11 there is no way to clear the cache of all apps together.
            val all = if (Build.VERSION.SDK_INT >= 30) listOf(pill("Clear all") { clearAll() }) else emptyList()
            val once = l.orEmpty().sumOf { maxOf(0L, it.shared) }
            val how = if (all.isEmpty()) "Tap the broom of an app to clear it" else if (Build.VERSION.SDK_INT >= 31) "${Ui.size(once)} at once, the rest app by app" else "Your photos and chats stay"
            row(list(cacheBox), badge(R.drawable.ic_sweep, Ui.ACCENT, Ui.SOFT), "Cache of all apps", lead(Ui.size(cache), how), all).sub.maxLines = 2
        }

        rest.removeAllViews()
        if (parts.isNotEmpty()) {
            head(rest, "Also counted here")
            val box = list(rest)
            for (p in parts) {
                val right = ArrayList<View>()
                right.add(text(Ui.size(p.bytes), 11.5f, weight = 700).apply { fontFeatureSettings = "tnum" })
                if (p.tap != null) right.add(arrow())
                row(box, badge(p.icon, p.color), p.name, p.sub, right, p.tap).sub.oneLine()
            }
        }
        filter()
        host.dockChanged()
        if (host.page == MainActivity.Page.APPS) host.metaChanged()
    }

    private fun filter() {
        val q = find.text
        val l = apps.orEmpty().filter { AutoFind.match(it.name, q) }
        list.show(
            when (sort) {
                1 -> l.sortedByDescending { it.cache }
                2 -> l.sortedBy { it.name.lowercase() }
                else -> l.sortedByDescending { it.bytes }
            },
            if (apps == null) "Reading your apps…" else "No app matches \"${q.trim()}\"",
        )
    }

    private fun make(card: LinearLayout): Row {
        val pic = ImageView(ctx)
        val r = rowView(pic, "", "")
        r.sub.oneLine()
        val broom = mini(R.drawable.ic_sweep) {}
        val bin = mini(R.drawable.ic_trash) {}
        val check = CheckDot(ctx)
        val tick = hit(check)
        r.root.addView(broom)
        r.root.addView(bin)
        r.root.addView(tick, 0)
        ripple(r.root)
        card.addView(r.root)
        return Row(r.root, pic, r.title, r.sub, broom, bin, check, tick)
    }

    private fun bind(h: Row, a: AppSizes.App) {
        h.pic.setImageDrawable(pics.get(a.pkg) ?: try { ctx.packageManager.getApplicationIcon(a.pkg).also { pics.put(a.pkg, it) } } catch (_: Exception) { null })
        h.name.text = a.name
        h.sub.text = if (a.bytes < 0) (if (a.own) "Installed by you" else "Came with the phone") else lead(Ui.size(a.bytes), if (a.cache >= MIN_CACHE) "cache ${Ui.size(a.cache)}" else null)
        h.broom.visibility = if (a.cache >= MIN_CACHE || a.cache < 0) View.VISIBLE else View.INVISIBLE
        h.broom.contentDescription = "Clear the cache of ${a.name}"
        h.broom.setOnClickListener { clearOne(a) }
        // Apps that came with the phone cannot be uninstalled.
        h.bin.visibility = if (a.own) View.VISIBLE else View.INVISIBLE
        h.bin.contentDescription = "Uninstall ${a.name}"
        h.bin.setOnClickListener { uninstall(listOf(a)) }
        h.tick.visibility = if (a.own) View.VISIBLE else View.INVISIBLE
        h.check.checked = a.pkg in picked
        h.tick.contentDescription = if (a.pkg in picked) "${a.name}, selected" else "Select ${a.name}"
        h.tick.setOnClickListener {
            h.check.pop = true
            if (!picked.remove(a.pkg)) picked.add(a.pkg)
            list.notifyDataSetChanged()
            host.dockChanged()
        }
        h.root.setOnClickListener { details(a) }
    }

    // ---------------------------------------------------------------- cache

    private fun details(a: AppSizes.App): Boolean =
        try { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}"))); true } catch (_: Exception) { host.toast("Open Settings, Apps on your phone"); false }

    /** Android lets no app clear the cache of another one: only the phone's own page for that app can. */
    private fun clearOne(a: AppSizes.App) {
        if (!details(a)) return
        watched = a.pkg to maxOf(0L, a.cache)
        Toast.makeText(ctx, "Tap Storage, then Clear cache", Toast.LENGTH_LONG).show()
    }

    /** Android's question about all caches was answered. */
    fun cacheAnswered(yes: Boolean) { clearedAll = yes; if (!yes) watched = null }

    /** Android asks, then clears what apps keep in their open cache folders. */
    private fun clearAll() {
        if (Build.VERSION.SDK_INT < 30) return
        if (!host.allFiles()) return host.requestAllFiles()
        try {
            @Suppress("DEPRECATION")
            host.startActivityForResult(Intent(StorageManager.ACTION_CLEAR_APP_CACHE), MainActivity.CLEAR_CACHE)
            watched = "" to apps.orEmpty().sumOf { maxOf(0L, it.cache) }
        } catch (_: Exception) {
            host.toast("This phone clears caches only app by app: tap the broom of an app")
        }
    }

    // ------------------------------------------------------------ uninstall

    /** Android asks for every app, one after another; no app can skip that. */
    private fun uninstall(l: List<AppSizes.App>) {
        waiting.clear()
        waiting.addAll(l.map { it.pkg })
        gone = 0
        freed = 0
        next()
    }

    private fun next() {
        val pkg = waiting.firstOrNull()
        if (pkg == null) {
            if (gone == 0) return
            CleanLog.add("APPS: $gone uninstalled, $freed bytes")
            val size = if (freed > 0) ", ${Ui.size(freed)} free" else ""
            Feed.add(ctx, "apps", "${Ui.count(gone, "app")} uninstalled", size.removePrefix(", "))
            return host.toast("${Ui.count(gone, "app")} uninstalled$size")
        }
        try {
            // Not ACTION_DELETE: that one answers before the app is really gone.
            @Suppress("DEPRECATION")
            host.startActivityForResult(Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:$pkg")).putExtra(Intent.EXTRA_RETURN_RESULT, true), MainActivity.UNINSTALL)
        } catch (_: Exception) {
            waiting.clear()
            host.toast("Open Settings, Apps on your phone to uninstall it")
        }
    }

    /** Android's question for the first app of [waiting] was answered. */
    fun uninstalled() {
        val pkg = waiting.removeFirstOrNull() ?: return
        picked.remove(pkg)
        if (!AppSizes.installed(ctx, pkg)) {
            gone++
            freed += maxOf(0L, apps?.firstOrNull { it.pkg == pkg }?.bytes ?: 0L)
            apps = apps?.filter { it.pkg != pkg }
            AppSizes.forget(pkg)
        }
        show()
        next()
    }

    private fun color(group: String): Int = when (group) {
        "Games" -> Ui.VIOLET
        "Chat and social" -> Ui.DOCS
        "Money" -> Ui.SKY
        "Shopping" -> Ui.COPPER
        "Browsers" -> Ui.PHOTOS
        "Music and audio" -> Ui.AUDIO
        "Video" -> Ui.VIDEOS
        "Photos and camera" -> Ui.GREEN
        "News" -> Ui.TRASH
        "Maps and travel" -> Ui.OLIVE
        "Work and tools" -> Ui.RED
        FileGroups.PHONE_APPS -> Ui.OTHER
        else -> Ui.VIOLET
    }

    companion object {
        private val OWNER = Regex("/Android/media/([^/]+)/")
        private const val MIN_CACHE = 1_000_000L

        // Kept here, so turning the phone while Android asks does not lose the rest.
        private val waiting = ArrayDeque<String>()
        private var gone = 0
        private var freed = 0L

        /** Opens the phone's list of apps with Usage access (on newer phones Swift's own switch). */
        fun ask(host: MainActivity) {
            for (i in listOf(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${host.packageName}")), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) {
                try { return host.startActivity(i) } catch (_: Exception) {}
            }
            host.toast("Open Settings, Special app access, Usage access, Swift")
        }
    }
}
