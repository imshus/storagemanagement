package com.sift.clean

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The files behind one part of a wheel. Tap a file to see it large; swipe it to the left, tick files, or move all of them to the Trash. */
class FilesTab(private val host: MainActivity) : Kit(host), Tab {
    private var key = Stock.PHOTOS
    /** The category (see Groups); null = every file of this part on the phone. */
    private var group: String? = null
    private var name = ""
    private val picked = HashSet<String>()

    override val title: String get() = name

    private class Row(val swipe: SwipeRow, val root: LinearLayout, val pic: ImageView, val icon: ImageView, val name: TextView, val sub: TextView, val check: CheckDot, val kept: TextView, val lead: View)

    private val total = total()
    private val list: CardList<Stock.Item, Row> = CardList(this, ::make, ::bind)
    private var newest = prefs().getString("files_order", "size") == "new"
    private val order = Seg(ctx, listOf("Largest first", "Newest first")) { i ->
        newest = i == 1
        prefs().edit().putString("files_order", if (newest) "new" else "size").apply()
        update()
    }
    private val all = CheckDot(ctx)
    private val allCard = column()
    private val auto = AutoRow(host)

    override val view: View

    init {
        val head = column()
        head.addView(total.root)
        head.addView(auto.view)
        order.choose(if (newest) 1 else 0)
        head.addView(order, lp(b = 12))
        list(allCard).addView(rowView(null, "Select all", null, listOf(all)) {
            val can = selectable().map { it.path }
            if (picked.containsAll(can)) picked.clear() else picked.addAll(can)
            list.notifyDataSetChanged()
            pickedChanged()
        }.root)
        head.addView(allCard)
        list.header(head)
        list.start()
        view = list.view
    }

    /** Camera files are always kept, and the trash cannot take files from the memory card. */
    private fun selectable() = list.items.filter { !it.camera && !it.card }

    private fun pickedChanged() {
        all.checked = selectable().let { l -> l.isNotEmpty() && l.all { it.path in picked } }
        host.dockChanged()
    }

    fun open(k: String, g: String?) {
        key = k
        group = g
        name = Stock.NAMES[k] ?: "Files"
        picked.clear()
        list.show(emptyList(), "…")
        update()
        list.view.setSelection(0)
    }

    override fun shown() = auto.show(key, group)

    override fun update() {
        auto.show(key, group)
        val s = host.snap
        val l = if (s == null || s.files.isEmpty()) null else Groups.items(s, key, group)
        if (s != null) group?.let { g -> Groups.of(s, key, g.substringBefore(':').takeIf { it in Groups.modes(key) } ?: Groups.modes(key).firstOrNull() ?: "").firstOrNull { it.id == g }?.let { name = it.name } }
        total.big.text = if (l == null) "…" else Ui.size(l.sumOf { it.size })
        total.small.text = if (l == null) "" else Ui.count(l.size, "file") + if (l.any { !it.camera && !it.card }) " · swipe to delete" else ""
        if (l != null) picked.retainAll(l.mapTo(HashSet()) { it.path })
        order.visibility = if (l != null && l.size > 1) View.VISIBLE else View.GONE
        list.show(l.orEmpty().let { if (newest) it else it.sortedByDescending { f -> f.size } }, if (l == null) "Reading…" else if (!host.allFiles()) "Allow All files access in Settings first" else "Nothing here")
        allCard.visibility = if (selectable().size > 1) View.VISIBLE else View.GONE
        all.checked = selectable().let { x -> x.isNotEmpty() && x.all { it.path in picked } }
    }

    private fun make(card: LinearLayout): Row {
        val r = rowView(FrameLayout(ctx), "", "")
        val lead = r.root.getChildAt(0) as FrameLayout
        lead.background = Ui.shape(ctx, Ui.SOFT, 14)
        lead.clipToOutline = true
        val ic = icon(R.drawable.ic_doc, Ui.ACCENT)
        val pic = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        lead.addView(ic)
        lead.addView(pic, FrameLayout.LayoutParams(MATCH, MATCH))
        r.sub.oneLine()
        val check = CheckDot(ctx)
        val kept = text("Kept", 12f, Ui.GOOD, 700)
        // A finger-sized area around the tick; the rest of the row opens the file.
        r.root.addView(FrameLayout(ctx).apply { setPadding(dp(12), dp(10), dp(2), dp(10)); addView(check) }, lp(WRAP, WRAP))
        r.root.addView(kept, lp(WRAP, WRAP, l = 12))
        val swipe = SwipeRow(ctx, r.root)
        card.addView(swipe)
        return Row(swipe, r.root, pic, ic, r.title, r.sub, check, kept, lead)
    }

    private fun bind(h: Row, f: Stock.Item) {
        h.swipe.bind(f.path, f.name, Cloud.button(host, f), if (f.camera || f.card) null else ({ host.askMove(listOf(f), Stock.fullName(key), all = false) }))
        h.name.text = f.name
        h.sub.text = lead(Ui.size(f.size), day(f.modified), f.who)
        // A video gets a larger picture, with its play mark even when there is no picture of it.
        val video = Thumbs.isVideo(f.path)
        val side = dp(if (video) 64 else 40)
        if (h.lead.layoutParams.width != side) h.lead.layoutParams = h.lead.layoutParams.apply { width = side; height = side }
        h.icon.visibility = if (video) View.INVISIBLE else View.VISIBLE
        h.icon.setImageResource(Stock.icon(key))
        h.icon.setColorFilter(Stock.color(key))
        Thumbs.into(ctx, h.pic, f.path, f.id, side) { h.pic.visibility = if (it || video) View.VISIBLE else View.INVISIBLE }
        h.check.checked = f.path in picked
        val tick = h.check.parent as View
        tick.visibility = if (f.camera || f.card) View.GONE else View.VISIBLE
        h.kept.visibility = if (f.camera || f.card) View.VISIBLE else View.GONE
        h.kept.text = if (f.camera) "Kept" else "SD card"
        h.kept.setTextColor(if (f.camera) Ui.GOOD else Ui.MUTED)
        h.root.contentDescription = "${f.name}, ${Ui.size(f.size)}"
        fun pick() {
            if (f.camera) return host.toast("Camera files are always kept")
            if (f.card) return host.toast("Files on the SD card cannot go to the Trash")
            if (!picked.remove(f.path)) picked.add(f.path)
            h.check.checked = f.path in picked
            pickedChanged()
        }
        tick.contentDescription = "Select ${f.name}"
        tick.setOnClickListener { pick() }
        h.root.setOnLongClickListener { pick(); true }
        h.root.setOnClickListener { host.view(list.items, f, Stock.fullName(key)) }
    }

    override fun dock(): Dock? {
        val can = selectable()
        if (can.isEmpty()) return null
        val sel = can.filter { it.path in picked }
        if (sel.isEmpty()) return Dock("Delete all ${fmt(can.size)} · ${Ui.size(can.sumOf { it.size })}", cloud = host.toCloud(list.items)) { host.askMove(list.items, Stock.fullName(key), all = true) }
        return Dock("${toTrash(fmt(sel.size))} · ${Ui.size(sel.sumOf { it.size })}", cloud = host.toCloud(sel) { picked.clear(); list.notifyDataSetChanged(); pickedChanged() }) {
            host.askMove(sel, Stock.fullName(key), all = false) { picked.clear(); host.dockChanged() }
        }
    }
}
