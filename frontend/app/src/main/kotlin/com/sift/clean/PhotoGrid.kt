package com.sift.clean

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Files as square pictures, like the phone's own gallery: a check box on every one and on every day,
 * the cloud, and a trash can. For a ListView; rows are made as they scroll in, so thousands are fine.
 */
class PhotoGrid(private val act: Activity, private val page: Page) : BaseAdapter() {
    /** What the page around the grid does with its files. */
    interface Page {
        fun open(f: Stock.Item)
        fun ticked(f: Stock.Item): Boolean
        fun tick(l: List<Stock.Item>, on: Boolean)
        fun delete(f: Stock.Item)
        /** A few words in the corner of the picture: its size, how long it is, or who sent it. */
        fun note(f: Stock.Item): String? = null
    }

    /** The head of a day, or the pictures next to each other in one row. */
    private class Line(val day: String?, val files: List<Stock.Item>)

    private val kit = Kit(act)
    private fun dp(v: Int) = kit.dp(v)
    private var lines: List<Line> = emptyList()
    private var empty = "Nothing here"
    private val columns = maxOf(3, (act.resources.displayMetrics.widthPixels - dp(2 * SIDE)) / dp(130))
    /** How large the pictures are read. */
    private val px = ((act.resources.displayMetrics.widthPixels - dp(2 * SIDE)) / columns).coerceAtMost(360)

    /** [l] in the order it is shown. [days]: with a head for every day, for a list that is sorted by date. */
    fun show(l: List<Stock.Item>, days: Boolean, whenEmpty: String = "Nothing here") {
        empty = whenEmpty
        val out = ArrayList<Line>(l.size / columns + 8)
        fun rows(part: List<Stock.Item>) { for (i in part.indices step columns) out.add(Line(null, part.subList(i, minOf(i + columns, part.size)))) }
        if (!days) rows(l) else {
            var from = 0
            while (from < l.size) {
                val (start, end) = dayOf(l[from].modified)
                var to = from + 1
                while (to < l.size && l[to].modified in start until end) to++
                val part = l.subList(from, to)
                out.add(Line(name(l[from].modified, start), part))
                rows(part)
                from = to
            }
        }
        lines = out
        notifyDataSetChanged()
    }

    private val cal = Calendar.getInstance()
    private fun dayOf(ms: Long): Pair<Long, Long> {
        cal.timeInMillis = ms
        for (f in intArrayOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) cal.set(f, 0)
        val start = cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, 1) // not every day has 24 hours
        return start to cal.timeInMillis
    }

    private fun name(ms: Long, start: Long): String {
        if (ms <= 0) return "No date"
        val now = System.currentTimeMillis()
        val today = dayOf(now).first
        cal.timeInMillis = now
        val year = cal.get(Calendar.YEAR)
        cal.timeInMillis = ms
        return if (start == today) "Today" else if (dayOf(today - 1).first == start) "Yesterday"
        else SimpleDateFormat(if (cal.also { it.timeInMillis = ms }.get(Calendar.YEAR) == year) "EEE, d MMMM" else "d MMMM yyyy", Locale.US).format(Date(ms))
    }

    override fun getCount() = maxOf(1, lines.size)
    override fun getItem(position: Int): Any? = lines.getOrNull(position)
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = 3
    override fun getItemViewType(position: Int) = if (lines.isEmpty()) 2 else if (lines[position].day != null) 1 else 0
    override fun isEnabled(position: Int) = false

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val line = lines.getOrNull(position) ?: return FrameLayout(act).apply {
            setPadding(dp(16), 0, dp(16), 0)
            addView(kit.none(empty).apply { background = Ui.shape(act, Ui.CARD, 18, Ui.LINE) }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (line.day != null) return (convertView?.tag as? Head ?: Head()).apply { show(line) }.root
        return (convertView?.tag as? Strip ?: Strip()).apply { tiles.forEachIndexed { i, t -> t.show(line.files.getOrNull(i)) } }.root
    }

    /** "Today" with a check box for all of that day. */
    private inner class Head {
        private val title = kit.text("", 12.5f, weight = 700)
        private val check = CheckDot(act)
        private val hit = FrameLayout(act).apply { addView(check, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)) }
        val root: LinearLayout = kit.across().apply {
            setPadding(dp(SIDE + 4), dp(6), dp(SIDE - 8), 0)
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(hit, LinearLayout.LayoutParams(dp(44), dp(44)))
        }

        init { root.tag = this }

        fun show(l: Line) {
            title.text = l.day
            val can = l.files.filter { Cloud.canTick(act, it) }
            hit.visibility = if (can.isEmpty()) View.INVISIBLE else View.VISIBLE
            check.checked = can.isNotEmpty() && can.all(page::ticked)
            hit.contentDescription = "Select all of ${l.day}"
            hit.setOnClickListener { check.pop = true; page.tick(can, !can.all(page::ticked)) }
        }
    }

    private inner class Strip {
        val tiles = List(columns) { Tile() }
        val root = LinearLayout(act).apply {
            setPadding(dp(SIDE - GAP), 0, dp(SIDE - GAP), 0)
            for (t in tiles) addView(t.root, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(GAP), dp(GAP), dp(GAP), dp(GAP)) })
        }

        init { root.tag = this }
    }

    /** One picture. A file that has none shows what it is and its name. */
    private inner class Tile {
        val root = SquareFrame(act).apply { clipToOutline = true; background = Ui.shape(act, Ui.THUMB, 12) }
        private val sign = ImageView(act)
        private val type = kit.text("", 11f, Color.WHITE, 700).apply { setPadding(dp(7), dp(3), dp(7), dp(3)) }
        private val name = kit.text("", 11f, Ui.INK).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        private val pic = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val note = kit.text("", 11f, Color.WHITE, 700).apply { background = Ui.shape(act, 0x8C080A19.toInt(), 7); setPadding(dp(6), dp(2), dp(6), dp(2)); setSingleLine(true); ellipsize = TextUtils.TruncateAt.END }
        /** Dark behind the white buttons, on a white picture too. */
        private val shade = View(act).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x73080A19, 0x00080A19)) }
        private val inside = kit.column()
        private val check = CheckDot(act, onPicture = true)
        private val hit = FrameLayout(act)
        private val cloud = CloudMark(act, onPicture = true)
        private val bin = FrameLayout(act).apply { addView(kit.icon(R.drawable.ic_trash, Color.WHITE, 19)); kit.ripple(this) }
        private var key: String? = null
        private var small = false

        init {
            val match = ViewGroup.LayoutParams.MATCH_PARENT
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            root.addView(inside.apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(22), dp(8), dp(34))
                addView(sign, LinearLayout.LayoutParams(dp(26), dp(26)))
                addView(type, LinearLayout.LayoutParams(wrap, wrap))
                addView(name, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(5) })
            }, FrameLayout.LayoutParams(match, match))
            root.addView(pic, FrameLayout.LayoutParams(match, match))
            root.addView(shade, FrameLayout.LayoutParams(match, dp(50), Gravity.BOTTOM))
            root.addView(note, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END).apply { setMargins(dp(36), dp(7), dp(6), 0) })
            hit.addView(check, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.START).apply { setMargins(dp(7), dp(7), 0, 0) })
            root.addView(hit, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START))
            root.addView(cloud, FrameLayout.LayoutParams(dp(40), dp(38), Gravity.BOTTOM or Gravity.START))
            root.addView(bin, FrameLayout.LayoutParams(dp(40), dp(38), Gravity.BOTTOM or Gravity.END))
        }

        fun show(f: Stock.Item?) {
            root.visibility = if (f == null) View.INVISIBLE else View.VISIBLE
            if (f == null) { key = null; pic.tag = null; pic.setImageDrawable(null); return }
            val k = f.cloud?.id ?: f.path
            val same = k == key
            if (!same) { key = k; face(f) } // the same picture again: only its buttons changed
            note.text = page.note(f)
            note.visibility = if (note.text.isEmpty()) View.GONE else View.VISIBLE
            val on = page.ticked(f)
            shrink(on, same)
            check.checked = on
            val can = Cloud.canTick(act, f)
            hit.visibility = if (can) View.VISIBLE else View.GONE
            hit.contentDescription = "Select ${f.name}"
            hit.setOnClickListener { check.pop = true; page.tick(listOf(f), !page.ticked(f)) }
            val a = Cloud.button(act, f)
            cloud.show(a, f.name)
            cloud.setOnClickListener { a?.tap?.invoke() }
            // Of a ticked picture only the green cloud stays: the buttons below are for all ticked ones.
            if (on && a != null && !a.saved) cloud.visibility = View.GONE
            bin.visibility = if (f.stays || on) View.GONE else View.VISIBLE
            bin.contentDescription = "Delete ${f.name}"
            bin.setOnClickListener { page.delete(f) }
            root.contentDescription = "${f.name}, ${Ui.size(f.size)}" + if (f.cloud != null) ", in the cloud" else ""
            root.setOnClickListener { page.open(f) }
            root.setOnLongClickListener { if (can) page.tick(listOf(f), !page.ticked(f)); true }
        }

        /** A ticked picture lies a little smaller on a soft ground. */
        private fun shrink(on: Boolean, move: Boolean) {
            shade.visibility = if (on) View.GONE else View.VISIBLE
            if (on == small && move) return
            small = on
            root.background = Ui.shape(act, if (on) Ui.SOFT else Ui.THUMB, 12)
            val to = if (on) .84f else 1f
            for (v in listOf(pic, inside)) {
                v.animate().cancel()
                if (move) v.animate().scaleX(to).scaleY(to).setDuration(220).setInterpolator(EASE).start() else { v.scaleX = to; v.scaleY = to }
            }
        }

        private fun face(f: Stock.Item) {
            val video = Thumbs.isVideo(f.path)
            val image = Thumbs.isImage(f.path)
            val audio = !video && !image && (f.kind in SOUND || f.kind in Audio.KINDS || Audio.isAudio(f.file))
            sign.visibility = if (image || audio) View.VISIBLE else View.GONE
            sign.setImageResource(if (audio) R.drawable.ic_audio else R.drawable.ic_photo)
            sign.setColorFilter(if (audio) Ui.AUDIO else Ui.MUTED)
            type.visibility = if (image || audio || video) View.GONE else View.VISIBLE
            type.text = f.file.extension.uppercase(Locale.ROOT).ifEmpty { "FILE" }.take(5)
            type.background = Ui.shape(act, Groups.typeColor(FileGroups.docType(f.file.extension)), 7)
            name.visibility = if (image || video) View.GONE else View.VISIBLE
            name.text = if (f.kind == "whatsapp_voice") "Voice note" else f.name
            val ready = { there: Boolean -> pic.visibility = if (there || video) View.VISIBLE else View.INVISIBLE } // a video has its play mark, with or without a picture
            if (f.cloud != null) Cloud.into(act, pic, f.cloud, ready) else Thumbs.into(act, pic, f.path, f.id, px, ready)
        }
    }

    companion object {
        private const val SIDE = 16
        private const val GAP = 2
        private val SOUND = setOf("whatsapp_voice", "whatsapp_audio")
    }
}
