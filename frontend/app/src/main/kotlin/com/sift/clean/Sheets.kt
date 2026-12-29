package com.sift.clean

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The panels that slide up from the bottom: "Review next cleanup", "Add auto cleanup" and "Delete files". */
class Sheets(private val host: MainActivity) : Kit(host) {
    private val scrim = View(ctx).apply { setBackgroundColor(Ui.SCRIM); alpha = 0f; isClickable = true; contentDescription = "Close"; setOnClickListener { close() } }
    private val panel = column().apply {
        val r = dp(28).toFloat()
        background = GradientDrawable().apply { setColor(Ui.BG); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        setPadding(dp(16), dp(10), dp(16), dp(18))
        isClickable = true // taps on the panel do not reach the page behind it
    }

    /** Covers the whole screen while a panel is open. */
    val view = FrameLayout(ctx).apply {
        visibility = View.GONE
        addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(panel, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
    }
    private var open = false

    private fun start(title: String): TextView {
        panel.removeAllViews()
        panel.addView(View(ctx).apply { background = Ui.shape(ctx, Ui.CHECK_OFF, 3) }, LinearLayout.LayoutParams(dp(42), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12) })
        return text(title, 18f, weight = 700).also { panel.addView(it, lp(l = 4, r = 4, b = 12)) }
    }

    private fun show() {
        open = true
        host.hideKeyboard()
        view.visibility = View.VISIBLE
        scrim.animate().alpha(1f).setDuration(250).start()
        panel.visibility = View.INVISIBLE
        panel.post {
            panel.translationY = panel.height.toFloat()
            panel.visibility = View.VISIBLE
            panel.animate().translationY(0f).setDuration(350).setInterpolator(EASE).start()
        }
    }

    /** True when a panel was open. */
    fun close(): Boolean {
        if (!open) return false
        open = false
        scrim.animate().alpha(0f).setDuration(250).start()
        panel.animate().translationY(panel.height.toFloat()).setDuration(300).setInterpolator(EASE).withEndAction {
            if (!open) { view.visibility = View.GONE; panel.removeAllViews() }
        }.start()
        return true
    }

    private fun field(t: String) = text(t, 12f, Ui.MUTED)

    // --------------------------------------------------------------- + Auto

    fun addRule(page: Int) {
        start("Add auto cleanup")
        val types = AutoRules.TYPES[page]
        val line = text("", 13f, Ui.INK, 600)
        val add = button("Add", Style.PRIMARY) {}
        lateinit var what: Seg
        lateinit var age: Seg
        fun update() {
            val chosen = what.chosen().map { types[it] }
            val days = AutoRules.AGES[age.chosen().firstOrNull() ?: 2]
            val s = host.snap
            paintButton(add, Style.PRIMARY, chosen.isNotEmpty())
            line.text = when {
                chosen.isEmpty() -> "Choose what to clean"
                s == null -> "Counting files…"
                else -> chosen.flatMap { Stock.going(s, it, days) }.let { l -> if (l.isEmpty()) "Nothing that old yet" else "${Ui.count(l.size, "file")} · ${Ui.size(l.sumOf { it.size })} would go now" }
            }
        }
        what = Seg(ctx, types.map { AutoRules.NAMES[it] ?: it }, columns = 2, multi = true) { update() }
        age = Seg(ctx, AutoRules.AGES.map { if (it == 0) "Any" else "$it days" }) { update() }
        what.choose(0)
        age.choose(AutoRules.AGES.indexOf(30))
        panel.addView(field("What to delete (select one or more)"), lp(l = 4, b = 6))
        panel.addView(what, lp(b = 14))
        panel.addView(field("Older than"), lp(l = 4, b = 6))
        panel.addView(age, lp(b = 14))
        panel.addView(line, lp(l = 4, r = 4))
        panel.addView(field("Always kept: camera files, files from the last 24 hours, files you sent, photos of people, ID cards and important papers, and photos or documents the AI has not read yet."), lp(l = 4, t = 2, r = 4, b = 14))
        add.setOnClickListener {
            val chosen = what.chosen().map { types[it] }
            if (chosen.isEmpty()) return@setOnClickListener
            val days = AutoRules.AGES[age.chosen().first()]
            host.docsAtNight(chosen, { save(page, chosen, days) })
        }
        panel.addView(add)
        update()
        show()
    }

    private fun save(page: Int, chosen: List<String>, days: Int) {
        Stock.saveRules(ctx, AutoRules.add(Stock.rules(ctx), chosen, days))
        val names = (if (page == 1) "WhatsApp: " else "") + chosen.joinToString { AutoRules.NAMES[it] ?: it }
        CleanLog.add("auto rule added: $names, ${if (days == 0) "any age" else "older than $days days"}")
        Feed.add(ctx, "gear", "Auto cleanup added", "$names, ${if (days == 0) "any age" else "older than $days days"}")
        close()
        host.home.showCats()
        host.replan()
        host.needSchedule()
    }

    // -------------------------------------------------------- Delete files

    /** Whole parts at once: all photos, all documents, or everything of the page. */
    fun deleteParts(page: Int) {
        val s = host.snap ?: return
        val parts = AutoRules.TYPES[page].filter { k -> s.files[k].orEmpty().any { !it.camera && !it.card } }
        if (parts.isEmpty()) return host.toast("Nothing to delete here")
        start("Delete files")
        val go = button("", Style.DANGER) {}
        lateinit var what: Seg
        fun files() = what.chosen().flatMap { Groups.items(s, parts[it], null) }.distinctBy { it.path }
        fun update() {
            val l = files().filter { !it.camera }
            paintButton(go, Style.DANGER, l.isNotEmpty())
            go.text = if (l.isEmpty()) "Choose what to delete" else "${toTrash(Ui.count(l.size, "file"))} · ${Ui.size(l.sumOf { it.size })}"
        }
        what = Seg(ctx, parts.map { k -> "${AutoRules.NAMES[k]} · ${Ui.size(Groups.items(s, k, null).filter { !it.camera }.sumOf { it.size })}" }, columns = 1, multi = true) { update() }
        panel.addView(field("What to delete (select one or more)"), lp(l = 4, b = 6))
        panel.addView(what, lp(b = 6))
        panel.addView(link("Select everything") { what.chooseAll(); update() }, lp(WRAP, WRAP, b = 6))
        panel.addView(field("Camera photos and videos stay: open them and tick the ones to delete. " + if (Engine.direct(ctx)) "The files are deleted for good, without the Trash." else "Files stay in the Trash for 7 days, where you can restore them."), lp(l = 4, r = 4, b = 14))
        go.setOnClickListener {
            val l = files()
            val one = what.chosen().singleOrNull()?.let { Stock.fullName(parts[it]) }
            host.askMove(l, one ?: if (page == 1) "WhatsApp files" else "Files", all = true) { close() }
        }
        if (Cloud.on(ctx)) panel.addView(button("Move to cloud instead") {
            val l = files().filter { !it.camera && !it.card } // this page is about freeing space
            if (l.isEmpty()) host.toast("Choose something first") else Cloud.send(host, l, { host.toast(it) }) { close() }
        }, lp(b = 10))
        panel.addView(go)
        update()
        show()
    }

    // -------------------------------------------------- Review next cleanup

    fun review(plan: List<Stock.Planned>) {
        val keep = HashSet<String>()
        val title = start("")
        val go = button("Move to Trash", Style.PRIMARY) {}
        fun update() {
            val on = plan.filter { it.item.path !in keep }
            title.text = "${fmt(on.size)} selected · ${Ui.size(on.sumOf { it.item.size })}"
            go.text = if (on.isEmpty()) "Keep all" else "Move to Trash"
        }
        panel.addView(field("Untick what you want to keep. Swift will not clean those files again. Tap the eye to look at a file."), lp(l = 4, r = 4, b = 12))
        val files = Tiles(plan, keep) { update() }
        val grid = android.widget.ListView(ctx).apply {
            divider = null
            isVerticalScrollBarEnabled = false
            selector = ColorDrawable(Color.TRANSPARENT)
            adapter = files
        }
        // As tall as its rows, but the whole panel stays under 82% of the screen.
        val tile = (host.root.width - dp(32) - dp(16)) / 3
        val tall = files.strips.toLong() * (tile + dp(8)) + files.names * dp(64).toLong()
        val cloud = Cloud.on(ctx)
        panel.addView(grid, lp(MATCH, minOf(tall, (host.root.height * 0.82f - dp(if (cloud) 228 else 170)).toLong()).toInt().coerceAtLeast(tile), b = 12))
        go.setOnClickListener {
            val (kept, on) = plan.partition { it.item.path in keep }
            close()
            host.move(on.map { it.item }, if (on.all { it.item.kind in Rules.TRASHABLE }) "Photos" else "Cleanup", kept.map { it.item })
        }
        if (cloud) panel.addView(button("Move to cloud instead") {
            val (kept, on) = plan.partition { it.item.path in keep }
            if (on.isEmpty()) host.toast("Choose something first") else Cloud.send(host, on.map { it.item }, { host.toast(it) }) {
                close()
                if (kept.isNotEmpty()) host.work({ Engine.keep(host, kept.map { it.item }) }) { host.refresh() }
            }
        }, lp(b = 10))
        panel.addView(go)
        update()
        show()
    }

    /** Pictures three in a row, then the other files with their names. */
    private inner class Tiles(plan: List<Stock.Planned>, val keep: HashSet<String>, val changed: () -> Unit) : BaseAdapter() {
        private val l: List<Stock.Planned>
        private val lines: List<List<Stock.Planned>>
        val strips: Int
        val names: Int

        init {
            val (pics, others) = plan.partition { Thumbs.isImage(it.item.path) || Thumbs.isVideo(it.item.path) }
            l = pics + others
            val s = pics.chunked(3)
            strips = s.size
            names = others.size
            lines = s + others.map { listOf(it) }
        }

        override fun getCount() = lines.size
        override fun getItem(p: Int) = lines[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(p: Int) = if (p < strips) 0 else 1
        override fun isEnabled(p: Int) = false

        override fun getView(p: Int, old: View?, parent: ViewGroup?): View {
            if (p >= strips) return name(lines[p][0], old)
            val row = old as? LinearLayout ?: LinearLayout(ctx).apply { setPadding(0, 0, 0, dp(8)) }
            for (i in 0 until 3) {
                val was = row.getChildAt(i)
                val x = lines[p].getOrNull(i)
                val v = if (x == null) was ?: SquareFrame(ctx) else tile(x, was)
                v.visibility = if (x == null) View.INVISIBLE else View.VISIBLE
                if (v !== was) { if (was != null) row.removeViewAt(i); row.addView(v, i, lp(0, WRAP, 1f, l = if (i > 0) 8 else 0)) }
            }
            return row
        }

        private inner class Name { val sign = Sign(this@Sheets); val check = CheckDot(ctx); val eye = mini(R.drawable.ic_eye) {}; val row = rowView(sign, "", "", listOf(eye, check)).also { it.sub.oneLine(); ripple(it.root); it.root.tag = this } }

        private fun name(x: Stock.Planned, old: View?): View {
            val h = old?.tag as? Name ?: Name()
            h.sign.show(x.item) { notifyDataSetChanged() }
            h.row.title.text = x.item.name
            h.row.sub.text = lead(Ui.size(x.item.size), x.label, day(x.item.modified))
            fun paint() {
                h.check.checked = x.item.path !in keep
                h.row.root.contentDescription = "${x.label}, ${x.item.name}, ${if (h.check.checked) "selected" else "kept"}"
            }
            paint()
            h.row.root.setOnClickListener { if (!keep.remove(x.item.path)) keep.add(x.item.path); paint(); changed() }
            h.eye.contentDescription = "Preview ${x.item.name}"
            h.eye.setOnClickListener { host.view(l.map { it.item }, x.item, "Cleanup") }
            return h.row.root
        }

        private fun tile(x: Stock.Planned, old: View?): View {
            val sq = (old as? SquareFrame)?.takeIf { it.childCount > 0 } ?: SquareFrame(ctx).apply {
                clipToOutline = true
                addView(text("", 10f, Color.WHITE).apply { gravity = Gravity.CENTER; maxLines = 3; setPadding(dp(8), dp(28), dp(8), dp(24)) }, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(text("", 11f, Color.WHITE, 600).oneLine().apply { setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), 0x99000000.toInt()); setPadding(dp(8), 0, dp(8), dp(8)) }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
                addView(CheckDot(ctx, onPicture = true), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(7), dp(7), 0) })
                // The eye: a finger-sized corner around a small round button.
                addView(FrameLayout(ctx).apply {
                    addView(FrameLayout(ctx).apply { background = Ui.shape(ctx, 0x99000000.toInt(), 999); addView(icon(R.drawable.ic_eye, Color.WHITE, 16)) }, FrameLayout.LayoutParams(dp(26), dp(26)).apply { setMargins(dp(6), dp(6), 0, 0) })
                }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START))
            }
            sq.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(x.color, Color.argb(0x88, Color.red(x.color), Color.green(x.color), Color.blue(x.color)))).apply { cornerRadius = dp(16).toFloat() }
            val name = sq.getChildAt(0) as TextView
            name.text = x.item.name
            Thumbs.into(ctx, sq.getChildAt(1) as ImageView, x.item.path, x.item.id, dp(120)) { name.visibility = if (it) View.INVISIBLE else View.VISIBLE }
            (sq.getChildAt(2) as TextView).text = x.label
            val check = sq.getChildAt(3) as CheckDot
            fun paint() {
                check.checked = x.item.path !in keep
                sq.alpha = if (check.checked) 1f else 0.45f
                sq.contentDescription = "${x.label}, ${x.item.name}, ${if (check.checked) "selected" else "kept"}"
            }
            paint()
            sq.setOnClickListener {
                if (!keep.remove(x.item.path)) keep.add(x.item.path)
                paint()
                changed()
            }
            fun look() = host.view(l.map { it.item }, x.item, "Cleanup")
            sq.setOnLongClickListener { look(); true }
            sq.getChildAt(4).apply { contentDescription = "Preview ${x.item.name}"; setOnClickListener { look() } }
            return sq
        }
    }
}
