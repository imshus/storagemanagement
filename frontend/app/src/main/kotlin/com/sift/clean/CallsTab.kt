package com.sift.clean

import android.content.Intent
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * Calls from the design: call recordings by person, with search, "Largest" or "Most recordings"
 * first and a bar for each person's share. A person opens the list of their recordings.
 */
class CallsTab(private val host: MainActivity) : Kit(host), Tab {
    private class Person(val key: String, val clips: List<Audio.Clip>) {
        val name: String = if (key == UNKNOWN) "Unknown caller" else key
        val bytes: Long = clips.sumOf { it.size }
    }

    private var people: List<Person> = emptyList()
    private var open: String? = null
    private var query = ""
    private var bySize = prefs().getString("calls_order", "size") == "size"
    /** Paths of the ticked recordings, from both pages. */
    private val picked = HashSet<String>()

    override val title: String get() = open?.let { k -> people.firstOrNull { it.key == k }?.name } ?: "Calls"

    // ---- list of people
    private class PersonRow(val root: LinearLayout, val badge: TextView, val name: TextView, val bar: View, val rest: View, val size: TextView, val count: TextView, val check: CheckDot)
    private val total = total()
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
    private val oneTotal = total()
    private val all = CheckDot(ctx)
    private val clips: CardList<Audio.Clip, ClipRow> = CardList(this, ::makeClip, ::bindClip)

    override val view = FrameLayout(ctx)

    init {
        val box = across().apply {
            background = Ui.shape(ctx, Ui.CARD, 16, Ui.LINE)
            setPadding(dp(14), 0, dp(14), 0)
        }
        box.addView(icon(R.drawable.ic_search, Ui.MUTED), LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(10) })
        box.addView(EditText(ctx).apply {
            hint = "Search name"
            textSize = 14f
            setSingleLine(true)
            setTextColor(Ui.INK)
            setHintTextColor(Ui.MUTED)
            background = null
            setPadding(0, dp(13), 0, dp(13))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { query = s.toString().trim().lowercase(Locale.ROOT); showList() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }, lp(0, WRAP, 1f))
        listPage.addView(box, lp(l = 16, t = 8, r = 16, b = 4))
        val top = column()
        top.addView(total.root)
        top.addView(auto.view)
        top.addView(seg, lp(b = 12))
        list.header(top)
        list.footer(button("All audio, name folders and more") {
            ctx.startActivity(Intent(ctx, AudioActivity::class.java).putExtra(AudioActivity.EXTRA_KIND, "call_recording"))
        })
        list.start()
        listPage.addView(list.view, lp(MATCH, 0, 1f))
        seg.choose(if (bySize) 0 else 1)

        val head = column()
        head.addView(oneTotal.root)
        val c = list(head)
        val r = rowView(null, "Select all", null, listOf(all)) {
            val p = person() ?: return@rowView
            val paths = p.clips.map { it.path }
            if (picked.containsAll(paths)) picked.removeAll(paths.toSet()) else picked.addAll(paths)
            showPerson()
            host.dockChanged()
        }
        c.addView(r.root)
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
        for (c in rec) if (c.number != null && c.contact != null) nameOf.putIfAbsent(c.number, c.contact)
        people = rec.groupBy { c -> c.contact ?: c.number?.let { nameOf[it] ?: it } ?: UNKNOWN }.map { (k, v) -> Person(k, v.sortedByDescending { it.at }) }
        picked.retainAll(rec.mapTo(HashSet()) { it.path })
        total.big.text = if (s == null) "…" else Ui.size(rec.sumOf { it.size })
        total.small.text = if (s == null) "" else Ui.count(rec.size, "recording")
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

    private fun showList() {
        val rows = people.filter { query.isEmpty() || it.name.lowercase(Locale.ROOT).contains(query) || it.clips.any { c -> c.number?.contains(query) == true } }
            .sortedWith(compareByDescending<Person> { rank(it) }.thenByDescending { it.bytes })
        max = maxOf(1L, people.maxOfOrNull { rank(it) } ?: 1L)
        list.show(rows, when {
            host.snap == null -> "Reading recordings…"
            query.isNotEmpty() -> "No match"
            else -> "No call recordings on this phone.\nTurn on call recording in the Phone app; new recordings show up here."
        })
    }

    private fun makePerson(card: LinearLayout): PersonRow {
        val letter = text("", 13f, Ui.ACCENT, 700).apply { gravity = Gravity.CENTER; background = Ui.shape(ctx, Ui.SOFT, 14) }
        val r = rowView(letter, "", null)
        val bar = View(ctx).apply { background = Ui.shape(ctx, Ui.AUDIO, 2) }
        val rest = View(ctx)
        val track = LinearLayout(ctx).apply { background = Ui.shape(ctx, Ui.LINE, 2); clipToOutline = true }
        track.addView(bar, lp(0, MATCH, 1f))
        track.addView(rest, lp(0, MATCH, 0f))
        (r.title.parent as LinearLayout).addView(track, LinearLayout.LayoutParams(MATCH, dp(4)).apply { topMargin = dp(6) })
        val meta = column().apply { gravity = Gravity.END }
        val size = text("", 13f, weight = 700).apply { gravity = Gravity.END; fontFeatureSettings = "tnum" }
        val count = text("", 12f, Ui.MUTED).apply { gravity = Gravity.END }
        meta.addView(size)
        meta.addView(count)
        r.root.addView(meta, lp(WRAP, WRAP, l = 12))
        val check = CheckDot(ctx)
        // A finger-sized area around the tick.
        val hit = FrameLayout(ctx).apply { setPadding(dp(12), dp(8), 0, dp(8)); addView(check) }
        r.root.addView(hit, lp(WRAP, WRAP))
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
        h.count.text = Ui.count(p.clips.size, "recording")
        h.check.checked = p.clips.all { it.path in picked }
        h.root.setOnClickListener { open = p.key; listPage.visibility = View.GONE; clips.view.visibility = View.VISIBLE; showPerson(); clips.view.setSelection(0); host.hideKeyboard(); host.titleChanged() }
        (h.check.parent as View).apply {
            contentDescription = "Select ${p.name}"
            setOnClickListener {
                if (h.check.checked) p.clips.forEach { picked.remove(it.path) } else p.clips.forEach { picked.add(it.path) }
                h.check.checked = !h.check.checked
                host.dockChanged()
            }
        }
    }

    private fun showPerson() {
        val p = person() ?: return
        oneTotal.big.text = Ui.size(p.bytes)
        oneTotal.small.text = Ui.count(p.clips.size, "recording")
        all.checked = p.clips.isNotEmpty() && p.clips.all { it.path in picked }
        clips.show(p.clips)
    }

    private fun makeClip(card: LinearLayout): ClipRow {
        val play = badge(R.drawable.ic_play, Ui.ACCENT, Ui.SOFT)
        val r = rowView(play, "", "")
        val check = CheckDot(ctx)
        r.root.addView(FrameLayout(ctx).apply { setPadding(dp(12), dp(10), dp(2), dp(10)); addView(check) }, lp(WRAP, WRAP))
        val swipe = SwipeRow(ctx, r.root)
        card.addView(swipe)
        return ClipRow(swipe, r.root, play, r.title, r.sub.oneLine(), check)
    }

    private fun bindClip(h: ClipRow, c: Audio.Clip) {
        h.at.text = time(c.at)
        h.sub.text = lead(Ui.size(c.size), Audio.duration(c.durationMs), c.direction, c.number?.takeIf { it != open })
        h.check.checked = c.path in picked
        h.swipe.bind(c.path, time(c.at), Cloud.button(host, Stock.ofClip(c)), if (FileGroups.onCard(c.path)) null else ({ host.askMove(listOf(Stock.ofClip(c)), "Call recordings", all = false) }))
        h.root.setOnClickListener { play(c) }
        fun pick() {
            if (!picked.remove(c.path)) picked.add(c.path)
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
        val l = person()?.clips.orEmpty()
        ViewerActivity.open(host, l.map { Stock.ofClip(it) }, l.indexOf(c), "Call recordings", listen = true)
    }

    override fun dock(): Dock? {
        val from = if (open != null) person()?.clips.orEmpty() else people.flatMap { it.clips }
        val sel = from.filter { it.path in picked }
        if (from.isEmpty()) return null
        if (sel.isEmpty()) return Dock("Delete all ${Ui.count(from.size, "recording")} · ${Ui.size(from.sumOf { it.size })}", cloud = host.toCloud(from.map { Stock.ofClip(it) })) { host.askMove(from.map { Stock.ofClip(it) }, "Call recordings", all = true) }
        return Dock("${toTrash(fmt(sel.size))} · ${Ui.size(sel.sumOf { it.size })}", cloud = host.toCloud(sel.map { Stock.ofClip(it) }) { picked.removeAll(sel.map { it.path }.toSet()); update(); host.dockChanged() }) {
            host.askMove(sel.map { Stock.ofClip(it) }, "Call recordings", all = false) {
                picked.removeAll(sel.map { it.path }.toSet())
                host.dockChanged()
            }
        }
    }

    companion object { private const val UNKNOWN = "\u0000unknown" }
}
