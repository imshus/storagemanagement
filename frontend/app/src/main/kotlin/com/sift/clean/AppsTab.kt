package com.sift.clean

import android.app.AlertDialog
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

    /** Less cache than this is not worth a tap: every app makes some again at once. */
    const val LEAST = 1_000_000L

    /** The cache of one app now; -1 when the phone does not tell. */
    fun cache(ctx: Context, pkg: String): Long = try { ctx.getSystemService(StorageStatsManager::class.java).queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, Process.myUserHandle()).cacheBytes } catch (_: Exception) { -1 }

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

/** "Apps" on the phone wheel: the apps with a cache to clear, every app with Uninstall, and what else is counted there. */
class AppsTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Apps and system"

    private var apps: List<AppSizes.App>? = AppSizes.last
    private var loading = false
    private var again = false
    private val picked = HashSet<String>()
    /** 0 = only apps whose cache can be cleared, the most cache first; 1 = every app, the largest first. */
    private var mode = 0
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
        head.addView(Seg(ctx, listOf("Clear cache", "All apps")) { mode = it; picked.clear(); filter(); host.dockChanged(); list.view.setSelection(0) }.apply { choose(0) }, lp(b = 12))
        list.header(head)
        list.footer(rest)
        list.start()
        // The search stays on screen while the list below it is scrolled.
        view = column().apply {
            addView(find.view, lp(MATCH, dp(46), l = 16, t = 8, r = 16, b = 4))
            addView(list.view, lp(MATCH, 0, 1f))
        }
        CacheHelper.onDone = { if (!host.isDestroyed) told() }
    }

    override fun shown() { show(); measure(); told() }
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
        val inside = if (a == null && left >= AppSizes.LEAST) "${Ui.size(left)} is left inside the apps: tap the broom of an app" else ""
        if (before - left >= AppSizes.LEAST) host.toast((if (a != null) "${a.name}: " else "") + "${Ui.size(before - left)} cache cleared" + if (inside.isEmpty()) "" else ". $inside")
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
        val can = clearable(l.orEmpty())
        if (can.isNotEmpty()) {
            // Without the helper, Android 11 and newer can at least clear the open folders of all apps, after a question.
            val all = if (CacheHelper.here || Build.VERSION.SDK_INT >= 30) listOf(pill("Clear all") { if (CacheHelper.here) clear(clearable(apps.orEmpty())) else clearOpen() }) else emptyList()
            val how = if (CacheHelper.here) "${Ui.count(can.size, "app")} · your photos, chats and logins stay" else if (all.isEmpty()) "Tap the broom of an app to clear it" else if (Build.VERSION.SDK_INT >= 31) "${Ui.size(can.sumOf { maxOf(0L, it.shared) })} at once, the rest app by app" else "Your photos and chats stay"
            row(list(cacheBox), badge(R.drawable.ic_sweep, Ui.ACCENT, Ui.SOFT), "Cache of your apps", lead(Ui.size(can.sumOf { it.cache }), how), all).sub.maxLines = 2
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
            if (mode == 0) clearable(l) else if (l.any { it.bytes >= 0 }) l else l.sortedBy { it.name.lowercase() },
            when {
                apps == null -> "Reading your apps…"
                q.isNotBlank() -> "No app matches \"${q.trim()}\"" + if (mode == 0) " here. Look in All apps" else ""
                mode == 0 && !AppSizes.allowed(ctx) -> "Allow Usage access above to see the cache of your apps"
                mode == 0 -> "Nothing to clear"
                else -> "No apps"
            },
        )
    }

    /** Apps whose cache stays, whatever is tapped, are not in the list for a month: name of the package to when it was tried. */
    private fun stuck(): Map<String, Long> {
        val from = System.currentTimeMillis() - 30 * 86_400_000L
        return prefs().getStringSet("cache_stuck", null).orEmpty().mapNotNull { x -> x.substringAfterLast('|').toLongOrNull()?.let { x.substringBeforeLast('|') to it } }.filter { it.second > from }.toMap()
    }

    private fun clearable(l: List<AppSizes.App>): List<AppSizes.App> { val no = stuck(); return l.filter { it.cache >= AppSizes.LEAST && it.pkg !in no }.sortedByDescending { it.cache } }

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
        val can = mode == 0 || clearable(listOf(a)).isNotEmpty()
        h.sub.text = if (a.bytes < 0) (if (a.own) "Installed by you" else "Came with the phone") else if (mode == 0) lead("${Ui.size(a.cache)} cache", "app ${Ui.size(maxOf(0L, a.bytes - a.cache))}") else lead(Ui.size(a.bytes), if (can) "cache ${Ui.size(a.cache)}" else null)
        h.broom.visibility = if (can) View.VISIBLE else View.INVISIBLE
        h.broom.contentDescription = "Clear the cache of ${a.name}"
        h.broom.setOnClickListener { clear(listOf(a)) }
        // Apps that came with the phone cannot be uninstalled.
        h.bin.visibility = if (a.own) View.VISIBLE else View.INVISIBLE
        h.bin.contentDescription = "Uninstall ${a.name}"
        h.bin.setOnClickListener { uninstall(listOf(a)) }
        h.tick.visibility = if (mode == 0) View.GONE else if (a.own) View.VISIBLE else View.INVISIBLE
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

    /** Clears these at once. Android lets no app do that by itself: the helper taps "Clear cache" on the phone's own page of each app. */
    private fun clear(l: List<AppSizes.App>) {
        if (l.isEmpty()) return host.toast("Nothing to clear")
        if (CacheHelper.busy) return
        if (l.all { it.pkg == ctx.packageName }) return host.work({ CacheHelper.clearOwn(ctx) }) { host.toast("Cache of Swift cleared, ${Ui.size(l[0].cache)}"); measure() }
        if (!CacheHelper.here) return l.forEach(::byHand)
        if (!CacheHelper.clear(l.map { CacheHelper.Target(it.pkg, it.name) })) switchOn(l.map { it.pkg })
    }

    /** The versions without the helper can only open the right page. */
    private fun byHand(a: AppSizes.App) {
        if (!details(a)) return
        watched = a.pkg to maxOf(0L, a.cache)
        Toast.makeText(ctx, "Tap Storage, then Clear cache", Toast.LENGTH_LONG).show()
    }

    /** Asked once; from then on the broom and "Clear all" work with one tap. */
    private fun switchOn(wish: List<String>) {
        AlertDialog.Builder(ctx)
            .setTitle("Turn on one switch, only once")
            .setMessage(
                "Android lets no app clear the cache of other apps by itself. With \"Swift cache cleaner\" turned on, one tap is enough: Swift goes through the phone's own page of each app, behind a cover, and taps Clear cache for you.\n\n" +
                    "It looks at the phone's Settings only, never into your apps, and it never taps Clear data.\n\n" +
                    "On the next page: Installed apps (or Downloaded apps) › Swift cache cleaner › turn it on, then come back.\n\n" +
                    "If Android says \"Restricted setting\": tap App info here, ⋮ (top right), Allow restricted settings, then try again.\n\n" +
                    "Some banking apps do not open while a helper like this is on. Then turn it off there again; everything else in Swift works without it.",
            )
            .setPositiveButton("Turn on") { _, _ -> if (CacheHelper.ask(host)) waitFor = wish else host.toast("Open Settings, Accessibility, Swift cache cleaner") }
            .setNeutralButton("App info") { _, _ -> host.appInfo() }
            .setNegativeButton("Not now", null).show()
    }

    /** Back in Swift: when the switch is on now, what was tapped before goes on by itself. */
    fun resumed() {
        val wish = waitFor ?: return
        if (CacheHelper.ready) {
            waitFor = null
            CleanLog.add("CACHE: helper switched on")
            clear(apps.orEmpty().filter { it.pkg in wish })
        } else if (CacheHelper.on(ctx) && tries++ < 10) view.postDelayed({ if (!host.isDestroyed) resumed() }, 400) // the phone is starting it
        else { waitFor = null; tries = 0 }
    }
    private var tries = 0

    /** What came of a cleaning. */
    private fun told() {
        val r = CacheHelper.take() ?: return
        val p = prefs()
        if (r.cleared.isNotEmpty()) p.edit().putBoolean("cache_works", true).apply()
        // On a phone where "Clear cache" works, an app whose cache stays cannot be cleared: it leaves the list.
        val no = if (p.getBoolean("cache_works", false)) r.stuck + (if (r.cleared.isNotEmpty() && !r.stopped) r.lost.map { it.pkg } else emptyList()) else emptySet()
        if (no.isNotEmpty()) { val now = System.currentTimeMillis(); p.edit().putStringSet("cache_stuck", (stuck() + no.associateWith { now }).map { (k, v) -> "$k|$v" }.toSet()).apply() }
        if (r.cleared.isNotEmpty()) {
            Feed.add(ctx, "apps", "Cache of ${Ui.count(r.cleared.size, "app")} cleared", "${Ui.size(r.freed)} freed")
            val gone = r.cleared.toSet()
            apps = apps?.map { a -> if (a.pkg !in gone) a else AppSizes.App(a.pkg, a.name, maxOf(0L, a.bytes - a.cache), 0, 0, a.group, a.own) }
            host.toast("${Ui.size(r.freed)} cache cleared" + (if (r.cleared.size > 1) " in ${Ui.count(r.cleared.size, "app")}" else "") + if (no.isEmpty()) "" else ". ${Ui.count(no.size, "app")} cannot be cleared and left the list")
        } else if (r.stopped) host.toast("Stopped")
        else if (no.isNotEmpty()) host.toast("This cache cannot be cleared, so it left the list")
        else if (r.lost.isNotEmpty() || r.stuck.isNotEmpty()) AlertDialog.Builder(ctx)
            .setTitle("Swift could not find \"Clear cache\"")
            .setMessage("The Settings of this phone look different from what Swift knows. Nothing was changed. You can still open the page of an app and tap Storage, then Clear cache.")
            .setPositiveButton("Open the page") { _, _ -> (r.lost.firstOrNull()?.pkg ?: r.stuck.first()).let { x -> apps?.firstOrNull { it.pkg == x } }?.let(::byHand) }
            .setNegativeButton("Close", null).show()
        else host.toast("Nothing to clear")
        show()
        measure()
    }

    /** Android's question about all caches was answered. */
    fun cacheAnswered(yes: Boolean) { clearedAll = yes; if (!yes) watched = null }

    /** Android asks, then clears what apps keep in their open cache folders. */
    private fun clearOpen() {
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

        /** The apps to clear once the helper is switched on; kept here, so the trip to the phone's settings does not lose them. */
        private var waitFor: List<String>? = null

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
