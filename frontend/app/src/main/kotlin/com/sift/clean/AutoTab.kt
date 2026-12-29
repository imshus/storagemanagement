package com.sift.clean

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Everything auto delete can be switched on for, with one search: kinds of photos, audio and documents,
 * whole parts of the phone and of WhatsApp, and every WhatsApp group and person.
 */
class AutoTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Auto delete"

    class Entry(
        /** Its place in [PARTS]. */ val part: Int, /** WhatsApp's, not the phone's. */ val wa: Boolean,
        val name: String, val icon: Int, val color: Int, val sub: String, val bytes: Long, val on: Boolean,
        /** Switches it on (after its question) or off. */ val change: (Boolean) -> Unit,
        /** The page with its files. */ val open: (() -> Unit)?,
        /** Takes a rule for one category off the list. */ val remove: (() -> Unit)? = null,
    )

    private class Holder(val row: Row, val badge: FrameLayout, val letter: TextView, val toggle: Toggle, val remove: View)

    private var part = 0
    private var all: List<Entry> = emptyList()
    private var ready = false
    private var turn = 0
    private val ages = AutoRow(host)
    private val chats = ChatAuto(host, this)

    private val find = SearchBox(this, "Search a person, group or kind") { filter() }
    private val count = text("", 12f, Ui.MUTED)
    private val list: CardList<Entry, Holder> = CardList(this, ::make, ::bind)
    override val view: View

    init {
        list.section = { PARTS[it.part] }
        list.folds = "auto"
        list.header(column().apply {
            addView(Seg(ctx, PARTS) { part = it; filter() }.apply { choose(0) }, lp(b = 10))
            addView(count, lp(l = 4, r = 4))
        })
        list.footer(button("Add a rule by age") { host.sheets.addRule(if (host.home.page == 1) 1 else 0) })
        list.start()
        // The search stays on screen while the list below it is scrolled.
        view = column().apply {
            addView(find.view, lp(MATCH, dp(46), l = 16, t = 8, r = 16, b = 4))
            addView(list.view, lp(MATCH, 0, 1f))
        }
    }

    /** Opened with the search ready to type. */
    fun search() {
        list.view.setSelection(0)
        find.type()
    }

    /** For Home: what is switched on first, then what takes the most space. */
    fun of(page: Int): List<Entry>? = if (!ready) null else all.filter { it.wa == (page == 1) }.sortedWith(compareByDescending<Entry> { it.on }.thenByDescending { it.bytes })

    override fun shown() = read()
    override fun update() = filter()

    /** Works the list out again, off the main thread, and shows it here and on Home. */
    fun read() {
        val s = host.snap ?: return
        val my = ++turn
        val app = ctx.applicationContext
        Thread {
            val l = try {
                val on = WhatsApp.autoOn(app)
                val by = s.wa.filter { w -> w.chat?.let(WaAuto::canSwitch) == true }.groupBy { WaAuto.key(it.chat!!, it.isGroup) }
                kinds(s) + people(by, on)
            } catch (e: Exception) { CleanLog.add("AUTO: ${e.javaClass.simpleName}: ${e.message}"); null }
            host.runOnUiThread {
                if (host.isDestroyed || my != turn) return@runOnUiThread
                if (l != null) all = l
                ready = true
                filter()
                host.home.showAuto()
            }
        }.start()
    }

    private fun filter() {
        val q = find.text
        val l = all.filter { (part == 0 || it.part == part) && AutoFind.match(it.name, q) }
        list.allOpen = q.isNotBlank()
        val on = all.count { it.on }
        count.text = if (!ready) "Reading your files…" else "${fmt(on)} of ${fmt(all.size)} switched on. " + Scheduler.nextAt(ctx).let { if (Scheduler.freq(ctx) == Scheduler.Freq.OFF || it <= 0) "The schedule is off." else "Next run ${time(it)}." }
        list.show(l, if (!ready) "Reading…" else if (q.isNotBlank()) "Nothing matches \"${q.trim()}\"" else if (part >= 2) "No names yet. New WhatsApp files get a name from notifications; for older ones open WhatsApp and tap Add names from a chat." else "Nothing here")
    }

    // --------------------------------------------------------------- entries

    private fun state(on: Boolean, what: String) = if (on) "On · $what" else what
    private fun files(n: Int, bytes: Long) = if (n == 0) "no files now" else "${Ui.count(n, "file")} · ${Ui.size(bytes)}"
    private fun age(days: Int) = if (days == 0) "any age" else "older than $days days"

    private fun kinds(s: Stock.Snapshot): List<Entry> {
        val out = ArrayList<Entry>()
        // Whole parts, by age.
        val rules = Stock.rules(ctx)
        for (key in AutoRules.TYPES.flatten()) {
            val l = s.files[key].orEmpty().filter { !it.camera && !it.card }
            val rule = AutoRules.of(rules, key, null)
            if (l.isEmpty() && rule == null) continue
            val bytes = l.sumOf { it.size }
            out.add(Entry(1, AutoRules.page(key) == 1, "All ${Stock.inText(key)}", Stock.icon(key), Stock.color(key), listOfNotNull(if (rule != null) "On" else null, rule?.let { age(it.days) }, files(l.size, bytes)).joinToString(" · "), bytes, rule != null, { x -> if (x) ages.ask(key) { read() } else ages.off(key) { read() } }, { host.openKind(key) }))
        }
        // Rules for one category of a part: a folder, a type of file, a chat.
        for (r in rules) {
            val group = r.group ?: continue
            val l = Groups.items(s, r.type, group).filter { !it.camera && !it.card }
            val bytes = l.sumOf { it.size }
            fun save(to: List<AutoRules.Rule>, how: String) {
                Stock.saveRules(ctx, to)
                CleanLog.add("auto rule $how: ${r.type} (one category) > ${r.days} days")
                changed()
            }
            out.add(Entry(1, r.page == 1, "${Groups.nameOf(group)} (${Stock.inText(r.type)})", Stock.icon(r.type), Stock.color(r.type), listOfNotNull(if (r.on) "On" else null, age(r.days), files(l.size, bytes)).joinToString(" · "), bytes, r.on, { x ->
                if (x) host.docsAtNight(listOf(r.type), { save(AutoRules.set(Stock.rules(ctx), r, true), "on"); host.needSchedule() }, { read() }) else save(AutoRules.set(Stock.rules(ctx), r, false), "off")
            }, { host.openGroup(r.type, group) }, { save(AutoRules.remove(Stock.rules(ctx), r), "removed") }))
        }
        // What the AI sees in photos.
        val photos = Rules.load(ctx).mapTo(HashSet()) { it.category }
        val byKind = s.catalog.groupBy { it.group }
        for ((k, name) in Rules.TRASHABLE) {
            val l = byKind[k].orEmpty()
            if (l.isEmpty() && k !in photos) continue
            val bytes = l.sumOf { it.size }
            out.add(Entry(1, false, name, Kinds.icon(k), Kinds.color(k), state(k in photos, "photos · ${files(l.size, bytes)}"), bytes, k in photos, { x ->
                host.setKind(k, x)
                read()
                if (x) host.needSchedule { read() }
            }, { host.openPhotos(k) }))
        }
        val fileKinds = Rules.fileKinds(ctx)
        fun add(names: Map<String, String>, icon: Int, color: Int, page: MainActivity.Page, sizes: Map<String, Pair<Int, Long>>) {
            for ((k, name) in names) {
                val (n, bytes) = sizes[k] ?: (0 to 0L)
                if (n == 0 && k !in fileKinds) continue
                out.add(Entry(1, k.startsWith("whatsapp"), name, icon, color, state(k in fileKinds, files(n, bytes)), bytes, k in fileKinds, { x -> KindSwitch(host).change(k, x) { read() } }, { host.go(page) }))
            }
        }
        add(Audio.KINDS, R.drawable.ic_audio, Ui.AUDIO, MainActivity.Page.AUDIO_KINDS, s.clips.groupBy { it.kind }.mapValues { (_, l) -> l.size to l.sumOf { it.size } })
        add(Docs.KINDS, R.drawable.ic_doc, Ui.DOCS, MainActivity.Page.DOC_KINDS, s.docs.groupBy { it.kind }.mapValues { (_, l) -> l.size to l.sumOf { it.doc.size } })
        return out.sortedWith(compareByDescending<Entry> { it.on }.thenByDescending { it.bytes })
    }

    private fun people(by: Map<String, List<WhatsApp.WaFile>>, on: Set<String>): List<Entry> = (by.keys + on).map { auto ->
        val group = auto.startsWith("g:")
        val name = auto.substring(2)
        val l = by[auto].orEmpty()
        val bytes = l.sumOf { it.size }
        Entry(
            if (group) 2 else 3, true, name, if (group) R.drawable.ic_people else 0, if (group) Ui.SKY else Ui.PHOTOS, state(auto in on, files(l.size, bytes)), bytes, auto in on,
            { x ->
                if (!x) chats.set(auto, false) { changed() }
                else chats.ask(name, auto, l, { problem -> problem?.let { host.toast(it) }; read() }) { chats.set(auto, true) { changed(); host.home.showSchedule() } }
            },
            if (l.isEmpty()) null else ({ host.openChat(name) }),
        )
    }.sortedWith(compareBy<Entry> { it.part }.thenByDescending { it.on }.thenByDescending { it.bytes }.thenBy { it.name })

    private fun changed() {
        read()
        host.replan()
    }

    // ------------------------------------------------------------------ rows

    /** Shows [e] on a switch. Switching on asks first, so it is on only once that is answered. */
    fun listen(t: Toggle, e: Entry) {
        t.onChange = null
        t.checked = e.on
        t.contentDescription = "Auto delete ${e.name}"
        t.onChange = { x ->
            if (x) t.checked = false
            e.change(x)
        }
    }

    private fun make(card: LinearLayout): Holder {
        val b = badge(R.drawable.ic_doc, Ui.ACCENT)
        val letter = text("", 13f, weight = 700).apply { gravity = Gravity.CENTER }
        b.addView(letter, FrameLayout.LayoutParams(MATCH, MATCH))
        val t = Toggle(ctx)
        val x = text("×", 20f, Ui.MUTED).apply { gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(dp(32), dp(40)) }
        val r = rowView(b, "", "", listOf(x, t))
        r.sub.oneLine()
        ripple(r.root)
        card.addView(r.root)
        return Holder(r, b, letter, t, x)
    }

    /** The icon of a kind or group, or the first letter of a person. */
    fun mark(b: FrameLayout, letter: TextView?, e: Entry) {
        b.background = Ui.shape(ctx, Ui.tint(e.color), 10)
        (b.getChildAt(0) as ImageView).run { visibility = if (e.icon == 0) View.INVISIBLE else View.VISIBLE; if (e.icon != 0) setImageResource(e.icon); setColorFilter(e.color) }
        letter?.run { text = if (e.icon != 0) "" else e.name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#"; setTextColor(e.color) }
    }

    private fun bind(h: Holder, e: Entry) {
        mark(h.badge, h.letter, e)
        h.row.title.text = e.name
        h.row.sub.text = e.sub
        listen(h.toggle, e)
        h.remove.visibility = if (e.remove == null) View.GONE else View.VISIBLE
        h.remove.contentDescription = "Remove the rule for ${e.name}"
        h.remove.setOnClickListener { e.remove?.invoke() }
        h.row.root.setOnClickListener(if (e.open == null) null else View.OnClickListener { host.hideKeyboard(); e.open.invoke() })
        h.row.root.isClickable = e.open != null
    }

    private companion object { val PARTS = listOf("All", "Kinds", "Groups", "People") }
}

/** The auto delete switch of one kind of audio or document. Switching on asks first: it can move many old files at once. */
class KindSwitch(private val host: MainActivity) {
    /** [done] is told whether it is on now. */
    fun change(kind: String, on: Boolean, done: (Boolean) -> Unit) {
        if (!on) {
            Rules.setFileKind(host, kind, false)
            CleanLog.add("auto delete off: $kind")
            host.replan()
            return done(false)
        }
        val docs = kind in Docs.KINDS
        AlertDialog.Builder(host)
            .setTitle("Auto delete: ${Engine.kindName(kind)}?")
            .setMessage(
                "Every automatic clean moves all files of this kind that are more than 1 day old to the trash, old ones too. " +
                    "You can restore them for 7 days; then they are deleted for good." +
                    (if (docs) "\n\nDocuments the AI marked Important always stay. " + MainActivity.DOCS_AT_NIGHT else ""),
            )
            .setPositiveButton("Turn on") { _, _ ->
                Rules.setFileKind(host, kind, true)
                if (docs) Rules.setDocsAtNight(host)
                CleanLog.add("auto delete on: $kind")
                done(true)
                host.replan()
                host.needSchedule()
            }
            .setNegativeButton("Cancel") { _, _ -> done(false) }
            .setOnCancelListener { done(false) }
            .show()
    }
}
