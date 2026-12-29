package com.sift.clean

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** "98.2 GB" in large letters, with a few words at the end of the line. */
class BarHead(private val kit: Kit) {
    private val number = kit.text("…", 26f).apply { typeface = Ui.serif(); fontFeatureSettings = "lnum, tnum"; includeFontPadding = false }
    private val unit = kit.text("", 13f, Ui.MUTED)
    private val side = kit.text("", 12f, Ui.MUTED).apply { gravity = Gravity.END; maxLines = 2 }
    val view: LinearLayout = LinearLayout(kit.ctx).apply {
        isBaselineAligned = true
        addView(number)
        addView(unit, kit.lp(kit.WRAP, kit.WRAP, l = 4))
        addView(side, kit.lp(0, kit.WRAP, 1f, l = 10))
    }

    /** [size]: "98.2 GB". */
    fun show(size: String, right: String) {
        number.text = size.substringBefore(' ')
        unit.text = size.substringAfter(' ', "")
        side.text = right
    }
}

/**
 * What fills a storage: how much in large letters, one straight bar cut into coloured parts, and a tile for every part.
 * The arrow in its corner folds the tiles away.
 */
class StorageCard(private val kit: Kit, name: String, key: String) {
    /** [sub]: "1,204 files · 8.1 GB". [free]: what is left; in the bar it is the pale end. */
    class Part(val name: String, val color: Int, val sub: String, val bytes: Long, val free: Boolean = false, val tap: (() -> Unit)?)

    private val head = BarHead(kit)
    private val bar = SplitBar(kit.ctx)
    private val tiles = kit.column()
    private val inside = kit.column()
    private val fold = Fold(kit, "storage_$key", name) { open -> tiles.visibility = if (open) View.VISIBLE else View.GONE; room(open) }
    val view = FrameLayout(kit.ctx).apply {
        background = Ui.shape(kit.ctx, Ui.CARD, 18, Ui.LINE)
        contentDescription = name
        kit.shadow(this)
    }

    init {
        inside.setPadding(kit.dp(16), kit.dp(14), kit.dp(16), kit.dp(16))
        head.view.setPadding(0, 0, kit.dp(30), 0)
        inside.addView(head.view, kit.lp(b = 12))
        inside.addView(bar, kit.lp(kit.MATCH, kit.dp(16)))
        inside.addView(tiles)
        view.addView(inside, FrameLayout.LayoutParams(kit.MATCH, kit.WRAP))
        view.addView(fold.view, FrameLayout.LayoutParams(kit.dp(32), kit.dp(32), Gravity.TOP or Gravity.END).apply { setMargins(0, kit.dp(8), kit.dp(8), 0) })
        tiles.visibility = if (fold.open) View.VISIBLE else View.GONE
        room(fold.open)
    }

    private fun room(open: Boolean) { bar.layoutParams = (bar.layoutParams as LinearLayout.LayoutParams).apply { bottomMargin = if (open) kit.dp(12) else 0 } }

    fun show(size: String, right: String, parts: List<Part>, none: String = "") {
        head.show(size, right)
        val l = parts.filter { !it.free }.sortedByDescending { it.bytes } + parts.filter { it.free }
        bar.set(l.map { (if (it.free) Ui.FREE else it.color) to it.bytes })
        bar.contentDescription = l.joinToString(", ") { "${it.name} ${it.sub}" }
        bar.visibility = if (l.isEmpty()) View.GONE else View.VISIBLE
        kit.legend(tiles, l.map { Kit.Cell(it.name, it.color, it.sub, it.tap) })
        if (l.isEmpty() && none.isNotEmpty()) tiles.addView(kit.text(none, 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }, kit.lp(t = 4, b = 8))
    }

    /** The bar grows from the left, when its page comes on screen. */
    fun draw() = bar.grow()
}
