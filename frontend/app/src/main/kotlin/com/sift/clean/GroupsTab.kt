package com.sift.clean

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** One category in a list: icon, name, number of files, its share as a bar, its size, and a trash can for all of it. */
class GroupRow(private val kit: Kit, card: LinearLayout) {
    private val ctx = kit.ctx
    private val badge = kit.badge(R.drawable.ic_doc, Ui.ACCENT)
    private val icon = badge.getChildAt(0) as ImageView
    private val arrow = kit.arrow()
    private var clear: (() -> Unit)? = null
    private val bin = kit.bin("") { clear?.invoke() }
    private val row = kit.rowView(badge, "", "", listOf(arrow, bin))
    private val bar = View(ctx)
    private val rest = View(ctx)
    private val track = LinearLayout(ctx).apply { background = Ui.shape(ctx, Ui.LINE, 2); clipToOutline = true }
    private val size: TextView = kit.text("", 13f, weight = 700).apply { gravity = Gravity.END; fontFeatureSettings = "tnum" }

    init {
        track.addView(bar, kit.lp(0, kit.MATCH, 1f))
        track.addView(rest, kit.lp(0, kit.MATCH, 0f))
        (row.title.parent as LinearLayout).addView(track, LinearLayout.LayoutParams(kit.MATCH, kit.dp(4)).apply { topMargin = kit.dp(6) })
        row.root.addView(size, row.root.childCount - 2, kit.lp(kit.WRAP, kit.WRAP, l = 12))
        kit.ripple(row.root)
        card.addView(row.root)
    }

    /** [share]: 0 to 1 of the biggest category; null = no bar. [clear] deletes all of it; null = it always stays. */
    fun show(pic: Int, color: Int, name: String, sub: String, bytes: Long, share: Double?, clear: (() -> Unit)?, tap: () -> Unit) {
        this.clear = clear
        bin.contentDescription = "Delete all in $name"
        bin.visibility = if (clear == null) View.GONE else View.VISIBLE
        arrow.visibility = if (clear == null) View.VISIBLE else View.GONE
        badge.background = Ui.shape(ctx, Ui.tint(color), 14)
        icon.setImageResource(pic)
        icon.setColorFilter(color)
        row.title.text = name
        row.sub.text = sub
        size.text = Ui.size(bytes)
        track.visibility = if (share == null) View.GONE else View.VISIBLE
        val s = (share ?: 0.0).toFloat().coerceIn(0.02f, 1f)
        bar.background = Ui.shape(ctx, color, 2)
        bar.layoutParams = kit.lp(0, kit.MATCH, s)
        rest.layoutParams = kit.lp(0, kit.MATCH, 1f - s)
        row.root.setOnClickListener { tap() }
    }
}

/** One part of a wheel as categories, the biggest first. A category opens its files. */
class GroupsTab(private val host: MainActivity) : Kit(host), Tab {
    private var key = Stock.PHOTOS
    private var mode = Groups.KIND
    override val title: String get() = (if (key in Stock.WA_KEYS) "WhatsApp " + (Stock.NAMES[key] ?: "").lowercase() else Stock.NAMES[key]) ?: "Files"

    private val total = total()
    private val split = SplitBar(ctx)
    private val how = FrameLayout(ctx)
    private val auto = AutoRow(host)
    private val list: CardList<Groups.Group, GroupRow> = CardList(this, { GroupRow(this, it) }, ::bind)
    private var max = 1L

    override val view: View

    init {
        val head = column()
        head.addView(total.root)
        head.addView(split, lp(MATCH, dp(12), l = 4, r = 4, b = 14))
        head.addView(auto.view)
        head.addView(how)
        total.small.setTextColor(Ui.ACCENT)
        total.small.typeface = Ui.semi()
        total.small.setPadding(dp(12), dp(10), 0, dp(5))
        total.small.setOnClickListener { host.openGroup(key, null) }
        list.header(head)
        list.start()
        view = list.view
    }

    fun open(k: String) {
        key = k
        val modes = Groups.modes(k)
        mode = prefs().getString("group_$k", null)?.takeIf { it in modes } ?: modes.first()
        how.removeAllViews()
        if (modes.size > 1) {
            val seg = Seg(ctx, modes.map { Groups.NAMES[it] ?: it }) { i ->
                mode = modes[i]
                prefs().edit().putString("group_$k", mode).apply()
                update()
            }
            seg.choose(modes.indexOf(mode))
            how.addView(seg, FrameLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
        }
        update()
        list.view.setSelection(0)
    }

    override fun shown() = auto.show(key, null)

    override fun update() {
        auto.show(key, null)
        val s = host.snap?.takeIf { it.files.isNotEmpty() }
        val l = if (s == null) emptyList() else Groups.of(s, key, mode)
        val own = l.filter { !it.card }
        total.big.text = if (s == null) "…" else Ui.size(own.sumOf { it.bytes })
        val n = own.sumOf { it.items.size }
        total.small.text = if (n == 0) "" else "See all ${fmt(n)} ›"
        max = maxOf(1L, own.maxOfOrNull { it.bytes } ?: 1L)
        split.set(own.map { it.color to it.bytes })
        split.visibility = if (own.isEmpty()) View.GONE else View.VISIBLE
        list.show(l, if (s == null) "Reading…" else if (!host.allFiles()) "Allow All files access in Settings first" else "Nothing here")
    }

    override fun dock(): Dock? {
        val l = host.snap?.let { Groups.items(it, key, null) }.orEmpty()
        val can = l.filter { !it.camera }
        return if (can.isEmpty()) null else Dock("Delete all ${Stock.inText(key)} · ${Ui.size(can.sumOf { it.size })}", cloud = host.toCloud(l)) { host.askMove(l, Stock.fullName(key), all = true) }
    }

    private fun bind(h: GroupRow, g: Groups.Group) = h.show(
        g.icon, g.color, g.name,
        Ui.count(g.items.size, "file") + if (g.id == "${Groups.KIND}:${Rules.CAMERA}") " · never cleaned" else if (g.card) " · not part of the phone's storage" else "",
        g.bytes, if (g.card) null else g.bytes.toDouble() / max,
        if (g.items.all { it.camera || it.card }) null else ({ host.askMove(g.items, Stock.fullName(key), all = true, name = g.name) }),
    ) { host.openGroup(key, g.id) }
}
