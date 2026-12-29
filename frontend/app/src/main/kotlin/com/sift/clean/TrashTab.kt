package com.sift.clean

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import java.io.File
import java.util.Locale

/** Trash from the design: one row per kind and day, with Restore. A row opens its files. */
class TrashTab(private val host: MainActivity) : Kit(host), Tab {
    private class Group(val kind: String, val day: String, val items: List<Engine.TrashItem>) { val bytes = items.sumOf { it.file.length() } }

    private var items: List<Engine.TrashItem> = emptyList()
    private var groups: List<Group> = emptyList()
    private var open: Group? = null

    override val title: String get() = open?.let { Engine.kindName(it.kind) } ?: "Trash"

    private val body = column()
    private val rows = column()
    private val buttons = column()
    private val listPage = page(body)
    private val grid = GridView(ctx).apply {
        numColumns = 3
        horizontalSpacing = dp(4)
        verticalSpacing = dp(4)
        setPadding(dp(16), dp(8), dp(16), dp(24))
        clipToPadding = false
        isVerticalScrollBarEnabled = false
        selector = android.graphics.drawable.ColorDrawable(0)
        visibility = View.GONE
    }

    private class Line(val row: Row, val sign: Sign, val back: View)
    /** Documents and recordings are rows with their names; only pictures are a grid. */
    private val names: CardList<Engine.TrashItem, Line> = CardList(this, ::makeName, ::bindName)

    private fun makeName(card: android.widget.LinearLayout): Line {
        val sign = Sign(this)
        val restore = link("Restore") {}
        val r = rowView(sign, "", "", listOf(restore))
        r.sub.oneLine()
        ripple(r.root)
        card.addView(r.root)
        return Line(r, sign, restore)
    }

    private fun bindName(h: Line, t: Engine.TrashItem) {
        val f = Stock.Item(t.file.path, t.file.length(), t.file.lastModified(), t.kind)
        h.sign.show(f) { names.notifyDataSetChanged() }
        h.row.title.text = t.file.name
        h.row.sub.text = lead(Ui.size(f.size), if (t.daysLeft == 0) "last day" else "${Ui.count(t.daysLeft, "day")} left", File(t.orig).parentFile?.name)
        h.back.contentDescription = "Restore ${t.file.name}"
        h.back.setOnClickListener { restore(listOf(t)) }
        h.row.root.setOnClickListener { view(t) }
        h.row.root.setOnLongClickListener { ask(t); true }
    }

    private fun pictures(g: Group) = g.kind !in Audio.KINDS && g.kind != "whatsapp_document" && g.kind != "installer" && g.items.count { Thumbs.isImage(it.file.path) || Thumbs.isVideo(it.file.path) } * 2 >= g.items.size

    override val view = FrameLayout(ctx).apply {
        body.addView(rows)
        buttons.addView(button("Restore all") { restore(items) })
        buttons.addView(button("Empty trash", Style.DANGER) { confirmEmpty() }, lp(t = 8))
        body.addView(buttons)
        addView(listPage, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))
        names.start()
        names.view.visibility = View.GONE
        addView(names.view, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    override fun meta(): Pair<String, String>? = (open?.items ?: items).let { l -> if (l.isEmpty()) null else Ui.size(l.sumOf { it.file.length() }) to Ui.count(l.size, "item") }
    override fun shown() = load()
    override fun update() { if (host.page == MainActivity.Page.TRASH) load() }

    private fun load() {
        Thread {
            val l = try { Engine.trashItems() } catch (_: Exception) { emptyList() }
            val g = l.groupBy { it.day to it.kind }.map { (k, v) -> Group(k.second, k.first, v) }
            host.runOnUiThread { items = l; groups = g; show() }
        }.start()
    }

    private fun show() {
        host.metaChanged()
        rows.removeAllViews()
        val l = list(rows)
        if (groups.isEmpty()) l.addView(none("Trash is empty"))
        for (g in groups) {
            val left = g.items.first().daysLeft
            row(
                l, badge(iconOf(g.kind), Ui.TRASH), if (g.kind.isEmpty()) "Photos" else Engine.kindName(g.kind),
                "${Ui.count(g.items.size, "item")} · ${Ui.size(g.bytes)} · ${if (left == 0) "last day" else Ui.count(left, "day") + " left"}",
                listOf(link("Restore") { restore(g.items) }),
            ) { open(g) }
        }
        buttons.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        // The open group: show what is left of it, or go back to the list.
        open?.let { o -> groups.firstOrNull { it.kind == o.kind && it.day == o.day }?.let { open(it) } ?: back() }
    }

    private fun iconOf(kind: String) = when {
        kind in Audio.KINDS -> R.drawable.ic_audio
        kind == "video" || kind == "whatsapp_video" -> R.drawable.ic_video
        kind in Docs.KINDS || kind == Docs.UNSORTED || kind == "whatsapp_document" -> R.drawable.ic_doc
        kind in Rules.TRASHABLE -> Kinds.icon(kind)
        else -> R.drawable.ic_photo
    }

    private fun open(g: Group) {
        open = g
        val pics = pictures(g)
        if (pics) grid.adapter = Tiles(g.items) else names.show(g.items)
        listPage.visibility = View.GONE
        grid.visibility = if (pics) View.VISIBLE else View.GONE
        names.view.visibility = if (pics) View.GONE else View.VISIBLE
        host.titleChanged()
    }

    override fun back(): Boolean {
        if (open == null) return false
        reset()
        host.titleChanged()
        return true
    }

    fun reset() { open = null; grid.visibility = View.GONE; names.view.visibility = View.GONE; listPage.visibility = View.VISIBLE }

    private inner class Tiles(val l: List<Engine.TrashItem>) : BaseAdapter() {
        override fun getCount() = l.size
        override fun getItem(p: Int) = l[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, old: View?, parent: ViewGroup?): View {
            val t = l[p]
            val sq = old as? SquareFrame ?: SquareFrame(ctx).apply {
                background = Ui.shape(ctx, Ui.THUMB, 12)
                clipToOutline = true
                addView(text("", 11f, Ui.MUTED, 600).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8)); maxLines = 4 }, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(MATCH, MATCH))
            }
            (sq.getChildAt(0) as android.widget.TextView).text = "${t.file.extension.uppercase(Locale.ROOT)}\n${t.file.nameWithoutExtension}"
            Thumbs.into(ctx, sq.getChildAt(1) as ImageView, t.file.path, -1, dp(120)) {}
            sq.contentDescription = t.file.name
            sq.setOnClickListener { view(t) }
            sq.setOnLongClickListener { ask(t); true }
            return sq
        }
    }

    /** The file on the whole screen, with Restore and Delete forever; swipe for the others of this group. */
    private fun view(t: Engine.TrashItem) {
        val l = open?.items.orEmpty()
        ViewerActivity.open(host, l.map { Stock.Item(it.file.path, it.file.length(), it.file.lastModified(), it.kind) }, l.indexOf(t), title, l.associateBy { it.file.path })
    }

    private fun ask(t: Engine.TrashItem) = AlertDialog.Builder(ctx)
        .setTitle(t.file.name)
        .setMessage("${Ui.size(t.file.length())} · ${Ui.count(t.daysLeft, "day")} left\nFrom ${File(t.orig).parent}")
        .setPositiveButton("Restore") { _, _ -> restore(listOf(t)) }
        .setNeutralButton("Delete forever") { _, _ -> deleteForever(listOf(t)) }
        .setNegativeButton("Cancel", null)
        .show()

    private fun restore(l: List<Engine.TrashItem>) {
        if (l.isEmpty()) return
        out(l)
        host.behind({ Engine.restoreItems(ctx.applicationContext, l) }) { (n, failed) ->
            CleanLog.add("RESTORE: $n files back, failed=$failed")
            host.toast("${Ui.count(n, "item")} restored" + if (failed > 0) ", ${fmt(failed)} could not be" else "")
            load()
            host.refresh()
        }
    }

    private fun confirmEmpty() = AlertDialog.Builder(ctx)
        .setTitle("Empty trash?")
        .setMessage("${Ui.count(items.size, "file")}, ${Ui.size(groups.sumOf { it.bytes })}, will be deleted from the phone for good. This cannot be undone.")
        .setPositiveButton("Empty trash") { _, _ -> deleteForever(items) }
        .setNegativeButton("Cancel", null)
        .show()

    private fun deleteForever(l: List<Engine.TrashItem>) {
        out(l)
        host.behind({ Engine.deleteFromTrash(ctx.applicationContext, l) }) { msg ->
            CleanLog.add(msg)
            host.toast("Deleted for good")
            load()
            host.refresh()
        }
    }

    /** These leave the page at once; the files follow in the background. */
    private fun out(l: List<Engine.TrashItem>) {
        val gone = l.toSet()
        items = items.filter { it !in gone }
        groups = groups.mapNotNull { g -> g.items.filter { it !in gone }.let { if (it.isEmpty()) null else if (it.size == g.items.size) g else Group(g.kind, g.day, it) } }
        show()
    }
}
