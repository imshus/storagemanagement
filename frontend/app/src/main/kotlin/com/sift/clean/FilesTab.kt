package com.sift.clean

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The files behind one part of the storage: pictures and videos as a grid like the phone's gallery, others as rows. Tap a file to see it large; tick files to delete them or to move them to the cloud. */
class FilesTab(private val host: MainActivity) : Kit(host), Tab {
    private var key = Stock.PHOTOS
    /** The category (see Groups); null = every file of this part on the phone. */
    private var group: String? = null
    private var name = ""
    private val picked = HashSet<String>()

    override val title: String get() = name

    private class Row(val swipe: SwipeRow, val root: LinearLayout, val pic: ImageView, val icon: ImageView, val name: TextView, val sub: TextView, val check: CheckDot, val kept: TextView, val lead: View, val word: TextView)

    private var meta: Pair<String, String>? = null
    override fun meta() = meta
    private val list: CardList<Stock.Item, Row> = CardList(this, ::make, ::bind)
    private val grid = PhotoGrid(host, object : PhotoGrid.Page {
        override fun open(f: Stock.Item) = look(f)
        override fun ticked(f: Stock.Item) = f.path in picked
        override fun tick(l: List<Stock.Item>, on: Boolean) = this@FilesTab.tick(l, on)
        override fun delete(f: Stock.Item) = this@FilesTab.delete(f)
        override fun note(f: Stock.Item) = if (newest && !docs) Stock.length(f) else Ui.size(f.size)
    })
    /** Pictures are a grid, with the newest first until another order is chosen; other files are rows, the largest first. */
    private val pictures: Boolean get() = key in Stock.PICTURES
    private val docs: Boolean get() = key == Stock.DOCS || key == AutoRules.WA_DOCS
    private val tiles: Boolean get() = pictures || docs && DocView.grid(ctx)
    private val orderKey: String get() = if (pictures) "grid_order" else "files_order"
    private var newest = false
    private val order = drop("Order", ORDERS, 0) { i ->
        newest = i == 0
        prefs().edit().putString(orderKey, if (newest) "new" else "size").apply()
        update()
        list.view.setSelection(0)
    }
    /** "All | Kind | Folder" above a whole part. */
    private val how = FrameLayout(ctx)
    private val all = CheckDot(ctx)
    private val allRow = selectAll(all) {
        if (allTicked()) picked.clear() else picked.addAll(tickAll().map { it.path })
        pickedChanged()
    }
    private val look = DocView.switch(this, allRow) { list.view.adapter = if (tiles) grid else list; update(); list.view.setSelection(0) }
    private val auto = AutoRow(host)
    /** Voice notes and documents of WhatsApp have no picture to know them by: they are found by who sent them. */
    private val find = SearchBox(this, "Search a person or group") { update() }
    private val search: Boolean get() = key == AutoRules.WA_VOICE || key == AutoRules.WA_DOCS

    override val view: View

    init {
        val head = column()
        head.addView(how)
        head.addView(auto.view)
        allRow.addView(order.view, LinearLayout.LayoutParams(WRAP, dp(36)).apply { leftMargin = dp(8) })
        head.addView(allRow, lp(b = 4))
        list.header(head)
        list.start()
        // The search stays on screen while the list below it is scrolled.
        view = column().apply {
            addView(find.view, lp(MATCH, dp(46), l = 16, t = 8, r = 16, b = 4))
            addView(list.view, lp(MATCH, 0, 1f))
        }
    }

    private fun tickAll() = Cloud.tickAll(ctx, list.items)
    private fun allTicked() = tickAll().let { l -> l.isNotEmpty() && l.all { it.path in picked } }

    private fun pickedChanged() {
        all.checked = allTicked()
        if (tiles) grid.notifyDataSetChanged() else list.notifyDataSetChanged()
        host.dockChanged()
    }

    private fun tick(l: List<Stock.Item>, on: Boolean) {
        for (f in l) if (on) picked.add(f.path) else picked.remove(f.path)
        pickedChanged()
    }

    private fun look(f: Stock.Item) = host.view(list.items, f, Stock.fullName(key))
    private fun delete(f: Stock.Item) = host.askMove(listOf(f), Stock.fullName(key), all = false)

    fun open(k: String, g: String?) {
        key = k
        group = g
        name = Groups.title(k)
        picked.clear()
        newest = prefs().getString(orderKey, if (pictures) "new" else "size") == "new"
        order.at = if (newest) 0 else 1
        find.view.visibility = if (search) View.VISIBLE else View.GONE
        find.empty()
        how.removeAllViews()
        if (g == null && Groups.ALL in Groups.modes(k)) Groups.seg(host, k, Groups.ALL) { host.openMode(k, it) }?.let { how.addView(it, FrameLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }) }
        list.view.adapter = if (tiles) grid else list
        look.visibility = if (docs) View.VISIBLE else View.GONE
        list.show(emptyList(), "…")
        update()
        list.view.setSelection(0)
    }

    override fun shown() = auto.show(key, group)

    override fun update() {
        auto.show(key, group)
        val s = host.snap
        val q = if (search) find.text else ""
        val l = if (s == null || s.files.isEmpty()) null else Groups.items(s, key, group).filter { q.isBlank() || AutoFind.match(it.who ?: "", q) || AutoFind.match(it.name, q) }
        if (s != null) group?.let { g -> Groups.of(s, key, g.substringBefore(':')).firstOrNull { it.id == g }?.let { name = it.name } }
        meta = if (l == null) null else Ui.size(l.sumOf { it.size }) to Ui.count(l.size, "file")
        if (l != null) picked.retainAll(l.mapTo(HashSet()) { it.path })
        // Files of the same second always in the same order.
        val none = if (l == null) "Reading…" else if (!host.allFiles()) "Allow All files access in Settings first" else if (q.isNotBlank()) "Nothing matches \"${q.trim()}\"" else "Nothing here"
        list.show(l.orEmpty().sortedWith(compareByDescending<Stock.Item> { if (newest) it.modified else it.size }.thenByDescending { it.path }), none)
        if (tiles) grid.show(list.items, newest, none)
        allRow.visibility = if (list.items.size > 1) View.VISIBLE else View.GONE
        all.checked = allTicked()
    }

    private fun make(card: LinearLayout): Row {
        val r = rowView(FrameLayout(ctx), "", "")
        val lead = r.root.getChildAt(0) as FrameLayout
        lead.background = Ui.shape(ctx, Ui.SOFT, 10)
        lead.clipToOutline = true
        val ic = icon(R.drawable.ic_doc, Ui.ACCENT, 18)
        val pic = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        lead.addView(ic)
        val word = text("", 10.5f, weight = 700).apply { gravity = android.view.Gravity.CENTER; setSingleLine(true) }
        lead.addView(word, FrameLayout.LayoutParams(MATCH, MATCH))
        lead.addView(pic, FrameLayout.LayoutParams(MATCH, MATCH))
        r.sub.oneLine()
        val check = CheckDot(ctx)
        val kept = text("Kept", 12f, Ui.GOOD, 700)
        // A finger-sized area around the tick; the rest of the row opens the file.
        r.root.addView(hit(check), 0)
        r.root.addView(kept, lp(WRAP, WRAP, l = 12))
        val swipe = SwipeRow(ctx, r.root)
        card.addView(swipe)
        return Row(swipe, r.root, pic, ic, r.title, r.sub, check, kept, lead, word)
    }

    private fun bind(h: Row, f: Stock.Item) {
        h.swipe.bind(f.path, f.name, Cloud.button(host, f), if (f.stays) null else ({ delete(f) }))
        h.name.text = f.name
        val tickable = Cloud.canTick(ctx, f)
        h.sub.text = lead(Ui.size(f.size), day(f.modified), if (f.card) "SD card" else if (f.camera) "camera" else null, f.who)
        // A video gets a larger picture, with its play mark even when there is no picture of it.
        val video = Thumbs.isVideo(f.path)
        val side = dp(if (video) 52 else 32)
        if (h.lead.layoutParams.width != side) h.lead.layoutParams = h.lead.layoutParams.apply { width = side; height = side }
        // A document shows what it is: "PDF".
        // WhatsApp keeps some without an ending: those are looked into.
        val doc = !video && (Docs.isDoc(f.file) || key == AutoRules.WA_DOCS)
        val ext = if (!doc) "" else FileSign.ending(f.file) { list.notifyDataSetChanged() }
        val color = if (doc) Groups.typeColor(FileGroups.docType(ext)) else Stock.color(key)
        h.word.text = if (doc) ext.uppercase().take(4).ifEmpty { "FILE" } else ""
        h.word.setTextColor(color)
        h.lead.background = Ui.shape(ctx, Ui.tint(color), 10)
        h.icon.visibility = if (video || doc) View.INVISIBLE else View.VISIBLE
        h.icon.setImageResource(Stock.icon(key))
        h.icon.setColorFilter(Stock.color(key))
        val pic = { there: Boolean -> h.pic.visibility = if (there || video) View.VISIBLE else View.INVISIBLE }
        if (doc) { h.pic.tag = null; h.pic.visibility = View.INVISIBLE } else Thumbs.into(ctx, h.pic, f.path, f.id, side, pic)
        h.check.checked = f.path in picked
        val tick = h.check.parent as View
        tick.visibility = if (tickable) View.VISIBLE else View.INVISIBLE
        h.kept.visibility = if (tickable) View.GONE else View.VISIBLE
        h.kept.text = "SD card"
        h.kept.setTextColor(Ui.MUTED)
        h.root.contentDescription = "${f.name}, ${Ui.size(f.size)}"
        fun pick() {
            if (!tickable) return host.toast("Files on the SD card cannot go to the Trash")
            h.check.pop = true
            tick(listOf(f), f.path !in picked)
        }
        tick.contentDescription = "Select ${f.name}"
        tick.setOnClickListener { pick() }
        h.root.setOnLongClickListener { pick(); true }
        h.root.setOnClickListener { look(f) }
    }

    /** Only for ticked files, like in a gallery: with nothing ticked no tap here can delete anything. */
    override fun dock(): List<Pill> = list.items.filter { it.path in picked }.let { l ->
        if (l.isEmpty()) emptyList() else host.tickedDock(l, Stock.fullName(key)) { picked.clear(); pickedChanged() }
    }

    private companion object { val ORDERS = listOf("Newest", "Largest") }
}
