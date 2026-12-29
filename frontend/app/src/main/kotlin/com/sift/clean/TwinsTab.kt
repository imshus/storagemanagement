package com.sift.clean

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ProgressBar
import java.io.File

/** Looks for duplicates in the background; lives on while the screen is turned or another page is open. */
object TwinScan {
    @Volatile var groups: List<Twins.Group>? = null
        private set
    @Volatile var running = false
        private set
    @Volatile var percent = 0
        private set
    /** Told on the main thread. */
    var onChange: (() -> Unit)? = null
    /** The files of the last look, to do nothing when they are still the same. */
    @Volatile private var known = 0
    @Volatile private var next: Stock.Snapshot? = null
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)
    /** After the first look, new files are compared by themselves whenever the app is open. */
    fun on(ctx: Context) = prefs(ctx).getBoolean("twins_on", false)

    /** Photos, videos, documents, recordings, music, installers and WhatsApp files on the phone; not the memory card and the cloud. */
    private fun files(s: Stock.Snapshot): List<Twins.One> {
        val out = LinkedHashMap<String, Twins.One>()
        // Stickers lie in two folders on purpose.
        for ((k, l) in s.files) if (k != Stock.WA_STICKERS) for (f in l) if (!f.stays) out[f.path] = Twins.One(f.path, f.size, f.modified, f.camera, Stock.inWhatsApp(f.path))
        for (c in s.clips) if (c.path !in out && !FileGroups.onCard(c.path)) out[c.path] = Twins.One(c.path, c.size, c.at, false, Stock.inWhatsApp(c.path))
        return out.values.filter { it.size >= Twins.LEAST }
    }

    fun look(ctx: Context, s: Stock.Snapshot) {
        if (s.files.isEmpty()) return
        if (running) { next = s; return }
        running = true
        percent = 0
        val app = ctx.applicationContext
        prefs(app).edit().putBoolean("twins_on", true).apply()
        main.post { onChange?.invoke() }
        Thread({
            try {
                val l = files(s)
                val now = l.map { Triple(it.path, it.size, it.modified) }.hashCode()
                if (now != known || groups == null) {
                    val memory = Twins.Memory(File(app.filesDir, "twins.tsv"))
                    val r = Twins.find(l, memory, tell = { p -> if (p != percent) { percent = p; main.post { onChange?.invoke() } } })
                    memory.save(l.mapTo(HashSet()) { it.path })
                    groups = r
                    known = now
                    CleanLog.add("TWINS: ${r?.size} groups in ${l.size} files, ${Ui.size(r.orEmpty().sumOf { it.free })} to free")
                }
            } catch (e: Throwable) { CleanLog.add("TWINS: ${e.javaClass.simpleName}: ${e.message}"); if (groups == null) groups = emptyList() }
            running = false
            main.post { onChange?.invoke(); next?.let { next = null; look(app, it) } }
        }, "twins").apply { priority = Thread.MIN_PRIORITY + 1 }.start()
    }

    /** The groups as they are now: files that have left the phone are out, and so are groups with one file left. */
    fun now(s: Stock.Snapshot?): List<Twins.Group>? {
        val l = groups ?: return null
        val here = s?.let { x -> x.files.values.flatMapTo(HashSet()) { f -> f.map { it.path } }.apply { x.clips.mapTo(this) { it.path } } } ?: return l
        return l.mapNotNull { g ->
            if (g.files.all { it.path in here }) g
            else g.files.filter { it.path in here }.takeIf { it.size > 1 }?.let { Twins.Group(it) }
        }.sortedByDescending { it.free }
    }

    /** One line for Home. */
    fun line(s: Stock.Snapshot?): String {
        val l = now(s)
        val n = l.orEmpty().sumOf { it.copies.size }
        return if (l == null) (if (running) "Comparing your files… $percent%" else "The same file saved twice or more")
        else if (n == 0) "None found"
        else "${Ui.count(n, "copy", "copies")} · ${Ui.size(l.sumOf { it.free })} can be freed"
    }
}

/** Duplicates: the same file more than once. One of each stays, the others are ticked, and one tap deletes them. */
class TwinsTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Duplicates"

    private class Line(val group: Int, val first: Boolean, val f: Stock.Item, val of: Twins.Group)
    private var groups: List<Twins.Group> = emptyList()
    /** Ticked or unticked by hand; all others are ticked when they are a copy. */
    private val byHand = HashMap<String, Boolean>()
    private var items: Map<String, Stock.Item> = emptyMap()

    private var meta: Pair<String, String>? = null
    override fun meta() = meta
    private val say = text("", 13f, Ui.MUTED)
    private val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT) }
    private val all = CheckDot(ctx)
    private val allRow = selectAll(all, "Select all copies") {
        val on = !allTicked()
        groups.forEach { g -> g.files.forEach { byHand[it.path] = on && it in g.copies } }
        changed()
    }
    private val list: CardList<Line, FileRow> = CardList(this, { FileRow(this, it) }, ::bind)
    override val view: View

    init {
        val head = column()
        val c = card(head)
        c.addView(say)
        c.addView(bar, lp(t = 10))
        head.addView(allRow)
        list.section = { l -> "${fmt(l.group + 1)}. ${l.of.files.size} same files · ${Ui.size(l.of.size)} each" }
        list.header(head)
        list.start()
        view = list.view
    }

    override fun shown() { host.snap?.let { TwinScan.look(ctx, it) }; update() }

    private fun ticked(g: Twins.Group, f: Twins.One) = byHand[f.path] ?: (f in g.copies)
    private fun picked(): List<Stock.Item> = groups.flatMap { g -> g.files.filter { ticked(g, it) } }.mapNotNull { items[it.path] }
    private fun allTicked() = groups.isNotEmpty() && groups.all { g -> g.copies.all { ticked(g, it) } }

    override fun update() {
        if (host.page != MainActivity.Page.TWINS) return
        val s = host.snap
        val l = TwinScan.now(s)
        groups = l.orEmpty()
        val want = groups.flatMapTo(HashSet()) { g -> g.files.map { it.path } }
        val found = HashMap<String, Stock.Item>()
        s?.files?.values?.forEach { x -> x.forEach { if (it.path in want) found[it.path] = it } }
        s?.clips?.forEach { if (it.path in want && it.path !in found) found[it.path] = Stock.ofClip(it) }
        items = found
        byHand.keys.retainAll(want)
        val busy = TwinScan.running && (l == null || TwinScan.percent > 0) // nothing is shown while it only looks for changes
        bar.visibility = if (busy) View.VISIBLE else View.GONE
        bar.progress = TwinScan.percent
        say.text = if (busy && l == null) "Comparing your files on this phone… ${TwinScan.percent}%. Nothing is uploaded."
        else "Files that are exactly the same. One of each stays: from the camera first, then the oldest one outside WhatsApp. Similar photos are not listed. A copy deleted from a WhatsApp folder no longer opens in its chat."
        val lines = ArrayList<Line>()
        groups.forEachIndexed { i, g -> g.files.forEachIndexed { k, f -> found[f.path]?.let { lines.add(Line(i, k == 0, it, g)) } } }
        list.show(lines, if (l == null) "Comparing…" else if (busy) "Comparing… ${TwinScan.percent}%" else "No duplicates on this phone")
        allRow.visibility = if (groups.sumOf { it.copies.size } > 1) View.VISIBLE else View.GONE
        changed()
    }

    private fun changed() {
        all.checked = allTicked()
        val n = groups.sumOf { it.copies.size }
        meta = if (TwinScan.groups == null) null else Ui.size(groups.sumOf { it.free }) to Ui.count(n, "copy", "copies")
        list.notifyDataSetChanged()
        host.dockChanged()
        host.metaChanged()
    }

    private fun tick(x: Line) {
        val me = x.of.files.firstOrNull { it.path == x.f.path } ?: return
        val on = !ticked(x.of, me)
        if (on && x.of.files.none { it !== me && !ticked(x.of, it) }) return host.toast("One of the same files always stays. Untick another one first")
        byHand[me.path] = on
        changed()
    }

    private fun bind(h: FileRow, x: Line) {
        val f = x.f
        val me = x.of.files.first { it.path == f.path }
        val on = ticked(x.of, me)
        h.swipe.bind(f.path, f.name, Cloud.button(host, f), if (x.of.files.count { !ticked(x.of, it) } < 2 && !on) null else ({ host.askMove(listOf(f), "Duplicates", all = false) }))
        h.sign.show(f) { list.notifyDataSetChanged() }
        h.name.text = f.name
        h.sub.text = lead(if (me.chat) "WhatsApp" else FileGroups.folder(f.path, f.camera), day(f.modified), f.who)
        h.more(if (on) "" else if (x.first) "This one stays" else "Stays", Ui.GOOD)
        h.check.checked = on
        h.tick.contentDescription = "Select ${f.name}"
        h.tick.setOnClickListener { h.check.pop = true; tick(x) }
        h.root.setOnClickListener { host.view(x.of.files.mapNotNull { items[it.path] }, f, "Duplicates") }
        h.root.setOnLongClickListener { tick(x); true }
    }

    override fun dock(): List<Pill> {
        val l = picked()
        return if (l.isEmpty()) emptyList() else host.tickedDock(l, "Duplicates") { l.forEach { byHand[it.path] = false } }
    }
}
