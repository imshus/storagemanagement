package com.sift.clean

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/** How much space each app takes. Needs Usage access; read on the phone only, nothing is saved or sent. */
object AppSizes {
    class App(val pkg: String, val name: String, val bytes: Long, val cache: Long, val group: String)

    @Volatile var last: List<App>? = null
        private set

    fun allowed(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Biggest first. [shared]: files counted elsewhere (WhatsApp's photos), by the app they belong to. Not on the main thread. */
    fun load(ctx: Context, shared: Map<String, Long>): List<App> {
        val pm = ctx.packageManager
        val stats = ctx.getSystemService(StorageStatsManager::class.java)
        val out = ArrayList<App>()
        for (a in pm.getInstalledApplications(0)) {
            if (a.storageUuid != StorageManager.UUID_DEFAULT) continue
            val s = try { stats.queryStatsForPackage(a.storageUuid, a.packageName, Process.myUserHandle()) } catch (_: Exception) { continue }
            @Suppress("DEPRECATION")
            val game = a.flags and ApplicationInfo.FLAG_IS_GAME != 0
            val system = a.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val bytes = maxOf(0L, s.appBytes + s.dataBytes - (shared[a.packageName] ?: 0L))
            out.add(App(a.packageName, pm.getApplicationLabel(a).toString(), bytes, s.cacheBytes, FileGroups.app(a.packageName, a.category, game, system)))
        }
        return out.sortedByDescending { it.bytes }.also { last = it }
    }
}

/** "Apps" on the phone wheel: apps by category, WhatsApp's files, installers and what the system takes. */
class AppsTab(private val host: MainActivity) : Kit(host), Tab {
    private var open: String? = null
    private var apps: List<AppSizes.App>? = AppSizes.last
    private var loading = false
    override val title: String get() = open ?: "Apps"

    private val body = column()
    private val main = page(body)

    private class Row(val root: View, val pic: ImageView, val name: TextView, val sub: TextView, val size: TextView)
    private val oneTotal = total()
    private val list: CardList<AppSizes.App, Row> = CardList(this, ::make, ::bind)

    override val view = FrameLayout(ctx).apply {
        val head = column()
        head.addView(oneTotal.root)
        head.addView(text("Tap an app to clear its cache or remove it in the phone's settings.", 12f, Ui.MUTED), lp(l = 4, r = 4, b = 12))
        list.header(head)
        list.start()
        addView(main, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(list.view, FrameLayout.LayoutParams(MATCH, MATCH))
        list.view.visibility = View.GONE
    }

    override fun shown() { show(); measure() }
    override fun update() { if (host.page == MainActivity.Page.APPS) show() }

    fun reset() { open = null; list.view.visibility = View.GONE; main.visibility = View.VISIBLE }

    override fun back(): Boolean {
        if (open == null) return false
        reset()
        host.titleChanged()
        return true
    }

    private fun measure() {
        val s = host.snap ?: return
        if (loading || !AppSizes.allowed(ctx)) return
        loading = true
        val app = ctx.applicationContext
        val shared = HashMap<String, Long>()
        for (w in s.wa) OWNER.find(w.path)?.let { shared.merge(it.groupValues[1], w.size, Long::plus) }
        Thread {
            val l = try { AppSizes.load(app, shared) } catch (e: Exception) { CleanLog.add("APPS: ${e.javaClass.simpleName}: ${e.message}"); null }
            host.runOnUiThread { loading = false; if (!host.isDestroyed) { if (l != null) apps = l; show() } }
        }.start()
    }

    private class Part(val name: String, val sub: String, val icon: Int, val color: Int, val bytes: Long, val tap: (() -> Unit)?)

    private fun show() {
        body.removeAllViews()
        val s = host.snap ?: return
        val t = total()
        t.big.text = Ui.size(s.size(Stock.OTHER))
        t.small.text = "apps, system, other files"
        body.addView(t.root)

        val allowed = AppSizes.allowed(ctx)
        val known = if (allowed) apps else null
        val music = s.clips.filter { it.kind != "call_recording" && !Stock.inWhatsApp(it.path) && !FileGroups.onCard(it.path) }.sumOf { it.size }
        val parts = ArrayList<Part>()
        known?.groupBy { it.group }?.forEach { (g, l) ->
            val (icon, color) = look(g)
            parts.add(Part(g, "${Ui.count(l.size, "app")} · ${l.take(3).joinToString { it.name }}", icon, color, l.sumOf { it.bytes }) { openGroup(g) })
        }
        parts.add(Part("WhatsApp files", "Photos, videos, voice notes, documents", R.drawable.ic_chat, Ui.DOCS, s.waTotal) { host.home.openPage(1, smooth = false); host.go(MainActivity.Page.HOME) })
        parts.add(Part("Music and other audio", "Everything that is not a call recording", R.drawable.ic_audio, Ui.AUDIO, music) { host.go(MainActivity.Page.AUDIO_KINDS) })
        parts.add(Part("Installer files", "APK files; the installed apps do not need them", R.drawable.ic_apps, Ui.SKY, s.size(FileGroups.INSTALLERS)) { host.openKind(FileGroups.INSTALLERS) })
        parts.add(Part("Other files", "Zip files, WhatsApp backups, picture cache", R.drawable.ic_dots, Ui.OTHER, s.size(FileGroups.THUMBS) + s.size(FileGroups.OTHER), null))
        val left = maxOf(0L, s.size(Stock.OTHER) - parts.sumOf { it.bytes })
        val rest = Part(if (known != null) "Android system" else "Apps and Android system", if (known != null) "Cannot be cleaned" else "Not split yet", R.drawable.ic_gear, Color.parseColor("#64748B"), left, null)
        val shown = (parts.filter { it.bytes > 0 }.sortedByDescending { it.bytes } + rest).filter { it.bytes > 0 }

        body.addView(SplitBar(ctx).apply { set(shown.map { it.color to it.bytes }) }, lp(MATCH, dp(12), l = 4, r = 4, b = 14))
        if (!allowed) {
            val c = card(body)
            c.addView(text("See what each app takes", 15f, weight = 700))
            c.addView(text("Allow Usage access for Swift. It is used only for the size of each app; the list stays on this phone.", 13f, Ui.MUTED), lp(t = 2, b = 12))
            c.addView(button("Allow", Style.PRIMARY) { ask(host) })
        } else if (known == null) {
            card(body).addView(text("Measuring apps…", 13f, Ui.MUTED))
        }
        val l = list(body)
        for (p in shown) {
            val right = ArrayList<View>()
            right.add(text(Ui.size(p.bytes), 13f, weight = 700).apply { fontFeatureSettings = "tnum" })
            if (p.tap != null) right.add(arrow())
            row(l, badge(p.icon, p.color), p.name, p.sub, right, p.tap).sub.oneLine()
        }
        if (open != null) showGroup()
    }

    private fun openGroup(g: String) {
        open = g
        main.visibility = View.GONE
        list.view.visibility = View.VISIBLE
        showGroup()
        list.view.setSelection(0)
        host.titleChanged()
    }

    private fun showGroup() {
        val l = apps.orEmpty().filter { it.group == open }
        oneTotal.big.text = Ui.size(l.sumOf { it.bytes })
        oneTotal.small.text = Ui.count(l.size, "app")
        list.show(l)
    }

    private fun make(card: LinearLayout): Row {
        val pic = ImageView(ctx)
        val r = rowView(pic, "", "")
        val size = text("", 13f, weight = 700).apply { fontFeatureSettings = "tnum" }
        r.root.addView(size, lp(WRAP, WRAP, l = 12))
        r.root.addView(arrow(), lp(WRAP, WRAP, l = 12))
        ripple(r.root)
        card.addView(r.root)
        return Row(r.root, pic, r.title, r.sub, size)
    }

    private fun bind(h: Row, a: AppSizes.App) {
        h.pic.setImageDrawable(try { ctx.packageManager.getApplicationIcon(a.pkg) } catch (_: Exception) { null })
        h.name.text = a.name
        h.sub.text = if (a.cache >= 1_000_000) "${Ui.size(a.cache)} of it is cache" else "No cache to clear"
        h.size.text = Ui.size(a.bytes)
        h.root.setOnClickListener {
            try { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}"))) } catch (_: Exception) { host.toast("Open Settings, Apps on your phone") }
        }
    }

    private fun look(group: String): Pair<Int, Int> = when (group) {
        "Games" -> R.drawable.ic_play to Ui.VIOLET
        "Chat and social" -> R.drawable.ic_people to Ui.PHOTOS
        "Money" -> R.drawable.ic_card to Color.parseColor("#14B8A6")
        "Shopping" -> R.drawable.ic_gift to Color.parseColor("#F97316")
        "Browsers" -> R.drawable.ic_search to Color.parseColor("#2563EB")
        "Music and audio" -> R.drawable.ic_audio to Color.parseColor("#CA8A04")
        "Video" -> R.drawable.ic_video to Ui.VIDEOS
        "Photos and camera" -> R.drawable.ic_camera to Color.parseColor("#0891B2")
        "News" -> R.drawable.ic_doc to Color.parseColor("#9333EA")
        "Maps and travel" -> R.drawable.ic_leaf to Color.parseColor("#65A30D")
        "Work and tools" -> R.drawable.ic_doc to Color.parseColor("#DC2626")
        FileGroups.PHONE_APPS -> R.drawable.ic_shot to Color.parseColor("#7C8BA1")
        else -> R.drawable.ic_apps to Color.parseColor("#A855F7")
    }

    companion object {
        private val OWNER = Regex("/Android/media/([^/]+)/")

        /** Opens the phone's list of apps with Usage access (on newer phones Swift's own switch). */
        fun ask(host: MainActivity) {
            for (i in listOf(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${host.packageName}")), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) {
                try { return host.startActivity(i) } catch (_: Exception) {}
            }
            host.toast("Open Settings, Special app access, Usage access, Swift")
        }
    }
}
