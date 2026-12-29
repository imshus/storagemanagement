package com.sift.clean

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Activity: the page behind the bell. */
class ActivityTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Activity"
    private val body = column()
    override val view = page(body)

    override fun shown() { show(); Feed.readAll(ctx) }

    fun show() {
        body.removeAllViews()
        val l = Feed.list(ctx)
        if (l.isEmpty()) card(body).addView(none("Nothing yet. Cleanups and changes show up here."))
        for (e in l) {
            val c = card(body)
            val top = across()
            top.addView(badge(Feed.icon(e.icon), Ui.ACCENT, Ui.SOFT), LinearLayout.LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(12) })
            val t = column()
            t.addView(text(e.title, 12.5f, weight = 700))
            t.addView(text(time(e.at) + if (e.note.isEmpty()) "" else " · ${e.note}", 12f, Ui.MUTED))
            top.addView(t, lp(0, WRAP, 1f))
            c.addView(top)
            if (e.stats.isEmpty()) continue
            val stats = LinearLayout(ctx)
            e.stats.forEachIndexed { i, (v, name) ->
                val b = column().apply { background = Ui.shape(ctx, Ui.BG, 12); setPadding(dp(10), dp(8), dp(10), dp(8)) }
                b.addView(text(v, 13f, weight = 700))
                b.addView(text(name, 11f, Ui.MUTED))
                stats.addView(b, lp(0, WRAP, 1f, l = if (i > 0) 6 else 0))
            }
            c.addView(stats, lp(t = 12))
        }
    }
}

/** Every kind of audio or document with its own auto delete switch. */
class KindsTab(private val host: MainActivity, private val docs: Boolean) : Kit(host), Tab {
    override val title = if (docs) "Documents" else "Audio"
    private val body = column()
    override val view = page(body)

    private var showEmpty = false

    override fun shown() = update()

    private var meta: Pair<String, String>? = null
    override fun meta() = meta

    override fun update() {
        body.removeAllViews()
        val s = host.snap
        val all: Map<String, Pair<Int, Long>> = if (s == null) emptyMap()
        else if (docs) s.docs.groupBy { it.kind }.mapValues { (_, l) -> l.size to l.sumOf { it.doc.size } }
        else s.clips.groupBy { it.kind }.mapValues { (_, l) -> l.size to l.sumOf { it.size } }
        meta = if (s == null) null else Ui.size(all.values.sumOf { it.second }) to filesText(all.values.sumOf { it.first }, if (docs) Cloud.away.docs.size else Cloud.away.clips.size)
        body.addView(text("Switch on = every cleanup moves that kind to the trash once it is a day old.", 12f, Ui.MUTED), lp(l = 4, t = 4, r = 4, b = 10))
        val names = if (docs) Docs.KINDS else Audio.KINDS
        val far = if (docs) Cloud.away.docs.map { it.kind to it.doc.size } else Cloud.away.clips.map { it.kind to it.size }
        val away = far.groupingBy { it.first }.eachCount()
        val both = far.groupBy({ it.first }, { it.second })
        if (s == null) return body.addView(none("Reading…"))
        val l = list(body)
        val (used, empty) = names.keys.partition { (all[it]?.first ?: 0) + (away[it] ?: 0) > 0 }
        for (k in used.sortedByDescending { (all[it]?.second ?: 0L) + both[it].orEmpty().sum() } + if (showEmpty) empty else emptyList()) {
            val (n, bytes) = all[k] ?: (0 to 0L)
            row(l, badge(if (docs) R.drawable.ic_doc else R.drawable.ic_audio, if (docs) Ui.DOCS else Ui.AUDIO), names[k] ?: k, Cloud.count(n, away[k] ?: 0) + if (n > 0) " · ${Ui.size(bytes)}" else "", listOfNotNull(cloud(k), clear(k, n), toggle(k))) { open(k) }.title.apply { isSingleLine = false; maxLines = 2 }
        }
        val left = all[Docs.UNSORTED]?.first ?: 0
        if (docs && left > 0) row(l, badge(R.drawable.ic_dots, Ui.OTHER, Ui.SOFT), "Not sorted yet", "${Ui.count(left, "file")} the AI has not read", listOfNotNull(cloud(Docs.UNSORTED), clear(Docs.UNSORTED, left), arrow())) { open(Docs.UNSORTED) }
        if (l.childCount == 0) l.addView(none(if (docs) "No documents on this phone" else "No audio on this phone"))
        if (empty.isNotEmpty()) body.addView(link(if (showEmpty) "Hide empty categories" else "Show ${Ui.count(empty.size, "empty category", "empty categories")}") { showEmpty = !showEmpty; update() }, lp(l = 4, b = 6))
        body.addView(button(if (docs) "All documents" else "All audio") { open(null) }, lp(t = 4))
    }

    /** The files of one kind on the phone. */
    private fun files(kind: String): List<Stock.Item> = host.snap?.let { s ->
        if (docs) s.docs.filter { it.kind == kind }.map { Stock.ofDoc(it) } else s.clips.filter { it.kind == kind }.map { Stock.ofClip(it) }
    }.orEmpty()

    /** And those that are only in the cloud. */
    private fun away(kind: String): List<Stock.Item> =
        if (docs) Cloud.away.docs.filter { it.kind == kind }.map { Stock.ofDoc(it, cloud = Cloud.far(it.doc.path)) }
        else Cloud.away.clips.filter { it.kind == kind }.map { Stock.ofClip(it, cloud = Cloud.far(it.path)) }

    /** The cloud button of one kind. */
    private fun cloud(kind: String): View? = Cloud.button(host, files(kind), away(kind)) { host.toast(it) }?.let { act ->
        CloudMark(ctx).apply {
            layoutParams = lp(dp(36), dp(44))
            show(act, "everything in ${Engine.kindName(kind)}")
            setOnClickListener { act.tap() }
        }
    }

    /** The trash can of one kind. */
    private fun clear(kind: String, n: Int): View? = if (n == 0) null else Engine.kindName(kind).let { name ->
        bin("all in $name") { host.askMove(files(kind), title, all = true, name = if (kind == Docs.UNSORTED) "Not sorted yet" else name) }
    }

    private fun open(kind: String?) {
        if (!host.allFiles() && (docs || !host.audioOk())) return host.toast("Allow All files access in Settings first")
        ctx.startActivity(
            if (docs) Intent(ctx, DocumentsActivity::class.java).putExtra(DocumentsActivity.EXTRA_KIND, kind)
            else Intent(ctx, AudioActivity::class.java).putExtra(AudioActivity.EXTRA_KIND, kind),
        )
    }

    private fun toggle(kind: String): Toggle {
        val t = Toggle(ctx)
        t.contentDescription = Engine.kindName(kind)
        t.checked = kind in Rules.fileKinds(ctx)
        t.onChange = { on -> KindSwitch(host).change(kind, on) { t.checked = it } }
        return t
    }
}

/** Settings: appearance and permissions from the design, then cleaning, privacy and tools. */
class SettingsTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Settings"
    private val body = column()
    override val view = page(body)
    private class Perm(val on: View, val ask: View, val ok: () -> Boolean)
    private val perms = ArrayList<Perm>()
    private val conf = text("", 12.5f, Ui.ACCENT, 700)
    private val test = Toggle(ctx)
    private val direct = Toggle(ctx)
    private val cloud: Row
    private val device = text("", 12f, Ui.MUTED)

    init {
        body.addView(caps("Appearance"), lp(l = 4, t = 6, r = 4, b = 10))
        val modes = listOf("system", "light", "dark")
        val seg = Seg(ctx, listOf("System", "Light", "Dark")) { i -> if (Ui.mode(ctx) != modes[i]) { Ui.setMode(ctx, modes[i]); host.recreate() } }
        seg.choose(modes.indexOf(Ui.mode(ctx)))
        body.addView(seg, lp(b = 14))

        val p = list(body)
        perm(p, "All files access", null, { host.allFiles() }) { host.requestAllFiles() }
        perm(p, "Battery unrestricted", "So the schedule can run", { host.batteryOk() }) { host.requestBattery() }
        perm(p, "Notifications and gallery", null, { host.notifOk() && host.galleryOk() && host.audioOk() }) { host.requestRuntimePerms() }
        perm(p, "Exact alarms", "So the schedule runs on time", { Scheduler.canExact(ctx) }) { host.requestExact() }
        if (WhatsApp.hasReader) perm(p, "Notification access", "Who sent each new WhatsApp file", { WhatsApp.accessOn(ctx) }) { start(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        perm(p, "Contacts", "Names instead of numbers", { WaContacts.allowed(ctx) }) { host.requestContacts() }
        perm(p, "Usage access", "Sizes of your apps", { AppSizes.allowed(ctx) }) { AppsTab.ask(host) }
        if (CacheHelper.here) perm(p, "Swift cache cleaner", "Clears the cache of your apps with one tap", { CacheHelper.on(ctx) }) { if (!CacheHelper.ask(host)) host.toast("Open Settings, Accessibility, Swift cache cleaner") }
        body.addView(button("Developer tools") { host.go(MainActivity.Page.LOGS) })

        head(body, "Cleaning")
        val c = list(body)
        row(c, null, "Minimum AI confidence", "Only photos the AI is at least this sure about", listOf(conf)) { pickConfidence() }
        test.contentDescription = "Test mode"
        test.onChange = { on ->
            Rules.setDryRun(ctx, on)
            CleanLog.add("test mode ${if (on) "on" else "off"}")
            ServerSync.pushSettings(ctx)
        }
        row(c, null, "Test mode", "The scheduled clean only logs what it would remove", listOf(test))

        head(body, "Deleting")
        direct.contentDescription = "Delete without the Trash"
        direct.onChange = { on -> Engine.setDirect(ctx, on) }
        row(list(body), null, "Delete without the Trash", "Frees the space at once. Swift asks first, because it cannot be undone. The automatic clean still uses the Trash.", listOf(direct)).sub.apply { isSingleLine = false }

        head(body, "Cloud")
        cloud = row(list(body), badge(R.drawable.ic_cloud, Ui.ACCENT, Ui.SOFT), "Your cloud storage", "", listOf(arrow())) { start(Intent(ctx, CloudActivity::class.java)) }

        head(body, "Privacy")
        body.addView(button("Privacy policy") {
            try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL))) } catch (_: Exception) { host.toast(PRIVACY_URL) }
        })
        device.setTextIsSelectable(true)
        body.addView(device, lp(l = 4, t = 8, r = 4, b = 12))
        body.addView(button("Force stop app", Style.DANGER) { confirmForceStop() })
    }

    private fun start(i: Intent) { try { ctx.startActivity(i) } catch (_: Exception) { host.toast("Open this in your phone's Settings, Apps, Swift") } }

    private fun perm(list: LinearLayout, name: String, sub: String?, ok: () -> Boolean, ask: () -> Unit) {
        val right = FrameLayout(ctx)
        val on = text("On", 12.5f, Ui.GOOD, 700)
        val btn = pill("Allow", ask)
        right.addView(on)
        right.addView(btn)
        row(list, null, name, sub, listOf(right))
        perms.add(Perm(on, btn, ok))
    }

    override fun shown() = update()

    override fun update() {
        for (p in perms) {
            val ok = p.ok()
            p.on.visibility = if (ok) View.VISIBLE else View.GONE
            p.ask.visibility = if (ok) View.GONE else View.VISIBLE
        }
        conf.text = "${ServerSync.minConfPct(ctx)}%"
        test.checked = Rules.dryRun(ctx)
        direct.checked = Engine.direct(ctx)
        cloud.sub.text = if (!Cloud.on(ctx)) "Not available on the server yet" else Cloud.email(ctx) ?: "Sign in. Every login has its own storage"
        val id = prefs().getString("device_id", null)
        device.text = "Device ID: ${id ?: "not registered yet"}\nGive this ID when asking for this phone's data to be deleted from the server."
    }

    private fun pickConfidence() {
        val options = intArrayOf(70, 80, 90, 95)
        AlertDialog.Builder(ctx).setTitle("Minimum AI confidence").setItems(options.map { "$it%" }.toTypedArray()) { _, i ->
            prefs().edit().putInt("min_conf_pct", options[i]).apply()
            Rules.save(ctx, Rules.load(ctx).map { it.copy(minConf = options[i] / 100.0) })
            ServerSync.pushSettings(ctx)
            update()
            host.replan()
        }.show()
    }

    /** Stops scans, the background clean and playback, then closes the app process. */
    private fun confirmForceStop() = AlertDialog.Builder(ctx)
        .setTitle("Force stop Swift?")
        .setMessage(
            "Stops a running scan or clean and closes the app now. Labels and settings already saved are kept. " +
                "A scheduled clean stays on; switch off Schedule on Home to stop that too.",
        )
        .setPositiveButton("Force stop") { _, _ ->
            Sync.cancel()
            CleanLog.add("FORCE STOP by the user")
            try { ctx.stopService(Intent(ctx, CleanService::class.java)) } catch (_: Exception) {}
            host.finishAffinity()
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        .setNegativeButton("Cancel", null)
        .show()

    companion object { private const val PRIVACY_URL = "https://github.com/imshus/storagemanagement/blob/main/PRIVACY.md" }
}

/** Developer tools: the log and a few checks. */
class LogsTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Logs"
    private val log: TextView = text("", 11f, Ui.LOG_INK).apply { typeface = Typeface.MONOSPACE; setLineSpacing(0f, 1.35f); setTextIsSelectable(true) }
    private val scroll = ScrollView(ctx).apply { background = Ui.shape(ctx, Ui.LOG_BG, 18); setPadding(dp(14), dp(14), dp(14), dp(14)); addView(log) }

    override val view = column().apply {
        setPadding(dp(16), dp(8), dp(16), dp(16))
        addView(scroll, lp(MATCH, 0, 1f, b = 10))
        addView(three("Refresh" to { load() }, "Share" to { share() }, "Clear" to { CleanLog.clear(); load() }))
        addView(three(
            "Clean now" to { run { Engine.cleanAll(ctx) } },
            "Gallery" to { run { Gallery.scanSummary(ctx) } },
            "Save CSV" to { run { Engine.exportCsv(ctx) } },
        ), lp(t = 8))
    }

    private fun three(vararg b: Pair<String, () -> Unit>) = LinearLayout(ctx).apply {
        b.forEachIndexed { i, (name, go) -> addView(button(name, onClick = go).apply { textSize = 14f; setPadding(dp(4), dp(13), dp(4), dp(13)) }, lp(0, WRAP, 1f, l = if (i > 0) 8 else 0)) }
    }

    private fun run(what: () -> String) = host.work({ try { what() } catch (e: Exception) { "ERROR ${e.javaClass.simpleName}: ${e.message}" } }) { r ->
        CleanLog.add(r)
        host.toast(r.lineSequence().first().take(140))
        load()
        host.refresh()
    }

    override fun shown() = load()

    private fun load() = host.work({ CleanLog.read(20000) }) { t ->
        log.text = t.ifBlank { "(empty)" }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun share() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE}\n${CleanLog.read(15000)}")
        ctx.startActivity(Intent.createChooser(send, "Share log"))
    }
}
