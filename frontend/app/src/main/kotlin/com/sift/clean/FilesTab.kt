package com.sift.clean

import android.app.AlertDialog
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The files behind one part of a wheel: newest first, tick and move to the trash. */
class FilesTab(private val host: MainActivity) : Kit(host), Tab {
    private var key = Stock.PHOTOS
    /** The category (see Groups); null = every file of this part on the phone. */
    private var group: String? = null
    private var name = ""
    private val picked = HashSet<String>()

    override val title: String get() = name

    private class Row(val root: LinearLayout, val pic: ImageView, val icon: ImageView, val name: TextView, val sub: TextView, val size: TextView, val check: CheckDot, val kept: TextView)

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

    override val view: View

    init {
        val head = column()
        head.addView(total.root)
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

    override fun update() {
        val s = host.snap
        val l = if (s == null || s.files.isEmpty()) null else Groups.items(s, key, group)
        if (s != null) group?.let { g -> Groups.of(s, key, g.substringBefore(':').takeIf { it in Groups.modes(key) } ?: Groups.modes(key).firstOrNull() ?: "").firstOrNull { it.id == g }?.let { name = it.name } }
        total.big.text = if (l == null) "…" else Ui.size(l.sumOf { it.size })
        total.small.text = if (l == null) "" else Ui.count(l.size, "file")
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
        val size = text("", 13f, weight = 700).apply { fontFeatureSettings = "tnum" }
        val check = CheckDot(ctx)
        val kept = text("Kept", 12f, Ui.GOOD, 700)
        r.root.addView(size, lp(WRAP, WRAP, l = 12))
        r.root.addView(check, lp(WRAP, WRAP, l = 12))
        r.root.addView(kept, lp(WRAP, WRAP, l = 12))
        ripple(r.root)
        card.addView(r.root)
        return Row(r.root, pic, ic, r.title, r.sub, size, check, kept)
    }

    private fun bind(h: Row, f: Stock.Item) {
        h.name.text = f.name
        h.sub.text = listOfNotNull(day(f.modified), f.who).joinToString(" · ")
        h.size.text = Ui.size(f.size)
        h.icon.setImageResource(Stock.icon(key))
        h.icon.setColorFilter(Stock.color(key))
        Thumbs.into(ctx, h.pic, f.path, f.id, dp(40)) { h.pic.visibility = if (it) View.VISIBLE else View.INVISIBLE }
        h.check.checked = f.path in picked
        h.check.visibility = if (f.camera || f.card) View.GONE else View.VISIBLE
        h.kept.visibility = if (f.camera || f.card) View.VISIBLE else View.GONE
        h.kept.text = if (f.camera) "Kept" else "SD card"
        h.kept.setTextColor(if (f.camera) Ui.GOOD else Ui.MUTED)
        h.root.contentDescription = "${f.name}, ${Ui.size(f.size)}"
        h.root.setOnClickListener {
            if (f.camera) return@setOnClickListener host.toast("Camera files are always kept")
            if (f.card) return@setOnClickListener host.toast("Files on the SD card cannot go to the Trash. Hold to open.")
            if (!picked.remove(f.path)) picked.add(f.path)
            h.check.checked = f.path in picked
            pickedChanged()
        }
        // Tap the picture, or hold the row, to look at the file first.
        h.pic.setOnClickListener { host.openFile(f) }
        h.root.setOnLongClickListener { host.openFile(f); true }
    }

    override fun dock(): Dock? {
        if (picked.isEmpty()) return null
        val sel = selectable().filter { it.path in picked }
        if (sel.isEmpty()) return null
        return Dock("Move ${fmt(sel.size)} to Trash · ${Ui.size(sel.sumOf { it.size })}") {
            val risky = sel.count { it.read == WaAuto.Read.IMPORTANT }
            fun go() { host.move(sel, (Stock.NAMES[key] ?: "Files").let { if (key in Stock.WA_KEYS) "WhatsApp " + it.lowercase() else it }); picked.clear(); host.dockChanged() }
            if (risky == 0) go() else AlertDialog.Builder(ctx)
                .setTitle("Move ${Ui.count(sel.size, "file")} to Trash?")
                .setMessage("${fmt(risky)} of them look like ID cards, important papers or photos of people. You can restore them for 7 days.")
                .setPositiveButton("Move to Trash") { _, _ -> go() }
                .setNegativeButton("Cancel", null).show()
        }
    }
}
