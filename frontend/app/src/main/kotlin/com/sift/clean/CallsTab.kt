package com.sift.clean

import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * Calls from the design: call recordings by person, with search, "Largest" or "Most recordings"
 * first and a bar for each person's share. A person opens the list of their recordings.
 */
class CallsTab(private val host: MainActivity) : Kit(host), Tab {
    /** [far]: recordings that are only in the cloud. They are listed, nothing else. */
    private class Person(val key: String, val clips: List<Audio.Clip>, val far: List<Audio.Clip>) {
        val name: String = if (key == UNKNOWN) "Unknown caller" else key
        val bytes: Long = clips.sumOf { it.size }
        val all: Long = bytes + far.sumOf { it.size }
    }

    private var people: List<Person> = emptyList()
    private var open: String? = null
    private val query: String get() = find.text.trim().lowercase(Locale.ROOT)
    private val find: SearchBox = SearchBox(this, "Search a name") { showList() }
    private var bySize = prefs().getString("calls_order", "size") == "size"
    /** Paths of the ticked recordings, from both pages. */
    private val picked = HashSet<String>()

    override val title: String get() = open?.let { k -> people.firstOrNull { it.key == k }?.name } ?: "Calls"

    // ---- list of people
    private class PersonRow(val root: LinearLayout, val badge: TextView, val name: TextView, val bar: View, val rest: View, val size: TextView, val count: TextView, val check: CheckDot)
    private var meta: Pair<String, String>? = null
    override fun meta() = person()?.let { Ui.size(it.bytes) to filesText(it.clips.size, it.far.size, "recording") } ?: meta
    private val every = CheckDot(ctx)
    private val everyRow = selectAll(every) {
        val l = people.flatMap { it.clips }.map { it.path }
        if (picked.containsAll(l)) picked.removeAll(l.toSet()) else picked.addAll(l)
        showList()
        host.dockChanged()
    }
    private val seg = Seg(ctx, listOf("Largest", "Most recordings")) { i ->
        bySize = i == 0
        prefs().edit().putString("calls_order", if (bySize) "size" else "count").apply()
        showList()
    }
    private val list: CardList<Person, PersonRow> = CardList(this, ::makePerson, ::bindPerson)
    private val listPage = column()
    private var max = 1L
    private val auto = AutoRow(host)

    // ---- one person
    private class ClipRow(val swipe: SwipeRow, val root: LinearLayout, val play: View, val at: TextView, val sub: TextView, val check: CheckDot)
    private val all = CheckDot(ctx)
    private val clips: CardList<Audio.Clip, ClipRow> = CardList(this, ::makeClip, ::bindClip)

    override val view = FrameLayout(ctx)

    init {
        listPage.addView(find.view, lp(MATCH, dp(46), l = 16, t = 8, r = 16, b = 4))
        val top = column()
        top.addView(auto.view)
        top.addView(seg, lp(b = 4))
        top.addView(everyRow)
        list.header(top)
        list.footer(button("All audio, name folders and more") {
            ctx.startActivity(Intent(ctx, AudioActivity::class.java).putExtra(AudioActivity.EXTRA_KIND, "call_recording"))
        })
        list.start()
        listPage.addView(list.view, lp(MATCH, 0, 1f))
        seg.choose(if (bySize) 0 else 1)

        val head = column()
        head.addView(selectAll(all) {
            val p = person() ?: return@selectAll
            val paths = p.clips.map { it.path }
            if (picked.containsAll(paths)) picked.removeAll(paths.toSet()) else picked.addAll(paths)
            showPerson()
            host.dockChanged()
        })
        clips.header(head)
        clips.start()

        view.addView(listPage, FrameLayout.LayoutParams(MATCH, MATCH))
        view.addView(clips.view, FrameLayout.LayoutParams(MATCH, MATCH))
        clips.view.visibility = View.GONE
    }

    private fun person() = people.firstOrNull { it.key == open }

    override fun shown() = auto.show(Stock.CALLS, null)

    override fun update() {
        auto.show(Stock.CALLS, null)
        val s = host.snap
        val rec = s?.clips.orEmpty().filter { it.kind == "call_recording" }
        // One person per contact; a number seen with a name anywhere joins that name.
        val nameOf = HashMap<String, String>()
        val away = if (s == null) emptyList() else Cloud.away.clips.filter { it.kind == "call_recording" }
        for (c in rec + away) if (c.number != null && c.contact != null) nameOf.putIfAbsent(c.number, c.contact)
        people = (rec + away).groupBy { c -> c.contact ?: c.number?.let { nameOf[it] ?: it } ?: UNKNOWN }.map { (k, v) ->
            val (far, here) = v.sortedByDescending { it.at }.partition { Cloud.far(it.path) != null }
            Person(k, here, far)
        }
        picked.retainAll((rec + away).mapTo(HashSet()) { it.path })
        meta = if (s == null) null else Ui.size(rec.sumOf { it.size }) to filesText(rec.size, away.size, "recording")
        if (open != null && person() == null) back()
        showList()
        if (open != null) showPerson()
    }

    override fun back(): Boolean {
        if (open == null) return false
        open = null
        clips.view.visibility = View.GONE
        listPage.visibility = View.VISIBLE
        showList()
        host.titleChanged()
        return true
    }

    /** Back to the list of people, for when the page is opened again. */
    fun reset() { open = null; clips.view.visibility = View.GONE; listPage.visibility = View.VISIBLE }

    private fun rank(p: Person): Long = if (bySize) p.bytes else p.clips.size.toLong()
    /** The order counts the cloud too, so nobody changes places when recordings go there. */
    private fun place(p: Person): Long = if (bySize) p.all else (p.clips.size + p.far.size).toLong()

    private fun showList() {
        val rows = people.filter { query.isEmpty() || it.name.lowercase(Locale.ROOT).contains(query) || (it.clips + it.far).any { c -> c.number?.contains(query) == true } }
            .sortedWith(compareByDescending<Person> { place(it) }.thenByDescending { it.all })
        max = maxOf(1L, people.maxOfOrNull { rank(it) } ?: 1L)
        val here = people.flatMap { it.clips }
        everyRow.visibility = if (here.size > 1 && query.isEmpty()) View.VISIBLE else View.GONE
        every.checked = here.isNotEmpty() && here.all { it.path in picked }
        list.show(rows, when {
            host.snap == null -> "Reading recordings…"
            query.isNotEmpty() -> "No match"
            else -> "No call recordings on this phone.\nTurn on call recording in the Phone app; new recordings show up here."
        })
    }

    private fun makePerson(card: LinearLayout): PersonRow {
        val letter = text("", 13f, Ui.AUDIO, 700).apply { gravity = Gravity.CENTER; background = Ui.shape(ctx, Ui.tint(Ui.AUDIO), 10) }
        val r = rowView(letter, "", null)
        val bar = View(ctx).apply { background = Ui.shape(ctx, Ui.AUDIO, 2) }
        val rest = View(ctx)
        val track = LinearLayout(ctx).apply { background = Ui.shape(ctx, Ui.LINE, 2); clipToOutline = true }
        track.addView(bar, lp(0, MATCH, 1f))
        track.addView(rest, lp(0, MATCH, 0f))
        (r.title.parent as LinearLayout).addView(track, LinearLayout.LayoutParams(MATCH, dp(4)).apply { topMargin = dp(6) })
        val meta = column().apply { gravity = Gravity.END }
        val size = text("", 11.5f, weight = 700).apply { gravity = Gravity.END; fontFeatureSettings = "tnum" }
        val count = text("", 11.5f, Ui.MUTED).apply { gravity = Gravity.END }
        meta.addView(size)
        meta.addView(count)
        r.root.addView(meta, lp(WRAP, WRAP, l = 12))
        val check = CheckDot(ctx)
        // A finger-sized area around the tick.
        r.root.addView(hit(check), 0)
        ripple(r.root)
        card.addView(r.root)
        return PersonRow(r.root, letter, r.title, bar, rest, size, count, check)
    }

    private fun bindPerson(h: PersonRow, p: Person) {
        h.badge.text = if (p.key == UNKNOWN) "?" else p.name.firstOrNull { it.isLetter() }?.uppercase() ?: "#"
        h.name.text = p.name
        val share = (rank(p).toDouble() / max).toFloat().coerceIn(0.02f, 1f)
        h.bar.layoutParams = lp(0, MATCH, share)
        h.rest.layoutParams = lp(0, MATCH, 1f - share)
        h.size.text = Ui.size(p.bytes)
        h.count.text = if (p.far.isEmpty()) Ui.count(p.clips.size, "recording") else if (p.clips.isEmpty()) "${fmt(p.far.size)} in the cloud" else "${fmt(p.clips.size)} · ${fmt(p.far.size)} in the cloud"
        (h.check.parent as View).visibility = if (p.clips.isEmpty()) View.INVISIBLE else View.VISIBLE
        h.check.checked = p.clips.all { it.path in picked }
        h.root.setOnClickListener { open = p.key; listPage.visibility = View.GONE; clips.view.visibility = View.VISIBLE; showPerson(); clips.view.setSelection(0); host.hideKeyboard(); host.titleChanged() }
        (h.check.parent as View).apply {
            contentDescription = "Select ${p.name}"
            setOnClickListener {
                h.check.pop = true
                if (h.check.checked) p.clips.forEach { picked.remove(it.path) } else p.clips.forEach { picked.add(it.path) }
                h.check.checked = !h.check.checked
                every.checked = people.all { x -> x.clips.all { it.path in picked } }
                host.dockChanged()
            }
        }
    }

    private fun showPerson() {
        val p = person() ?: return
        all.checked = p.clips.isNotEmpty() && p.clips.all { it.path in picked }
        clips.show(if (p.far.isEmpty()) p.clips else (p.clips + p.far).sortedByDescending { it.at })
    }

    private fun makeClip(card: LinearLayout): ClipRow {
        val play = badge(R.drawable.ic_play, Ui.ACCENT, Ui.SOFT)
        val r = rowView(play, "", "")
        val check = CheckDot(ctx)
        r.root.addView(hit(check), 0)
        val swipe = SwipeRow(ctx, r.root)
        card.addView(swipe)
        return ClipRow(swipe, r.root, play, r.title, r.sub.oneLine(), check)
    }

    private fun bindClip(h: ClipRow, c: Audio.Clip) {
        h.at.text = time(c.at)
        val far = Cloud.far(c.path) != null
        h.sub.text = lead(Ui.size(c.size), if (far) "in the cloud" else Audio.duration(c.durationMs), c.direction, c.number?.takeIf { it != open })
        h.check.checked = c.path in picked
        h.swipe.bind(c.path, time(c.at), Cloud.button(host, item(c)), if (far || FileGroups.onCard(c.path)) null else ({ host.askMove(listOf(Stock.ofClip(c)), "Call recordings", all = false) }))
        h.root.setOnClickListener { play(c) }
        fun pick() {
            if (!picked.remove(c.path)) picked.add(c.path)
            h.check.pop = true
            h.check.checked = c.path in picked
            all.checked = person()?.clips?.all { it.path in picked } == true
            host.dockChanged()
        }
        h.root.setOnLongClickListener { pick(); true }
        (h.check.parent as View).apply { contentDescription = "Select this recording"; setOnClickListener { pick() } }
        h.play.contentDescription = "Listen"
        h.play.setOnClickListener { play(c) }
    }

    private fun play(c: Audio.Clip) {
        val l = clips.items
        ViewerActivity.open(host, l.map(::item), l.indexOf(c), "Call recordings", listen = true)
    }

    private fun item(c: Audio.Clip) = Stock.ofClip(c, cloud = Cloud.far(c.path))

    override fun dock(): List<Pill> {
        val on = if (open != null) listOfNotNull(person()) else people
        val from = on.flatMap { it.clips }
        val sel = on.flatMap { it.clips + it.far }.filter { it.path in picked }
        if (sel.isEmpty()) return emptyList()
        return host.tickedDock(sel.map(::item), "Call recordings", whole = open == null && from.all { it.path in picked }) { picked.removeAll(sel.map { it.path }.toSet()); update(); host.dockChanged() }
    }

    companion object { private const val UNKNOWN = "\u0000unknown" }
}
