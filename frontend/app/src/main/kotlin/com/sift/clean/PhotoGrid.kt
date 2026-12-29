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
 * the cloud, and a trash can. A document shows its first page, what it is, and its name below; recordings
 * are rows. A day folds away with the arrow next to its name.
 * For a ListView; rows are made as they scroll in, so thousands are fine.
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
        /** Who sent a file that is shown as a row. */
        fun who(f: Stock.Item): String? = f.who
    }

    /** The head of a day, the pictures next to each other in one row, or one file with its place in the card ([shape]). */
    private class Line(val day: String?, val files: List<Stock.Item>, val shape: Int = -1)
    private var byDay = false
    /** The days and parts that are folded away. */
    private val folded = HashSet<String>()
    private var last: () -> Unit = {}

    private val kit = Kit(act)
    private fun dp(v: Int) = kit.dp(v)
    private var lines: List<Line> = emptyList()
    private var empty = "Nothing here"
    private val columns = maxOf(3, (act.resources.displayMetrics.widthPixels - dp(2 * SIDE)) / dp(130))
    /** How large the pictures are read. */
    private val px = ((act.resources.displayMetrics.widthPixels - dp(2 * SIDE)) / columns).coerceAtMost(360)

    /**
     * [l] in the order it is shown. [days]: with a head for every day, for a list that is sorted by date.
     * Pictures come first, in every day or, without days, as a part of their own; the part that takes the most
     * storage on top. With [audioLast] recordings are not among the days, but a part of their own at the end.
     * Gives back the files in the order they stand on the screen, those that are folded away too.
     */
    fun show(all: List<Stock.Item>, days: Boolean, whenEmpty: String = "Nothing here", audioLast: Boolean = false): List<Stock.Item> {
        last = { show(all, days, whenEmpty, audioLast) }
        empty = whenEmpty
        byDay = days
        val (l, sounds) = if (audioLast) all.partition { !sound(it) } else all to emptyList()
        val out = ArrayList<Line>(l.size / columns + 8)
        val order = ArrayList<Stock.Item>(all.size)
        fun rows(head: String?, part: List<Stock.Item>) {
            val (pics, others) = part.partition(::picture)
            order.addAll(pics)
            order.addAll(others)
            if (head != null && head in folded) return
            for (i in pics.indices step columns) out.add(Line(null, pics.subList(i, minOf(i + columns, pics.size))))
            others.forEachIndexed { i, f -> out.add(Line(null, listOf(f), (if (i == 0) 1 else 0) or (if (i == others.size - 1) 2 else 0))) }
        }
        if (!days) {
            val parts = l.groupBy { if (picture(it)) "Photos and videos" else if (sound(it)) "Audio" else "Documents" }.entries.sortedByDescending { (_, x) -> x.sumOf { it.size } }
            for ((name, x) in parts) { val head = name.takeIf { parts.size > 1 || sounds.isNotEmpty() }; if (head != null) out.add(Line(head, x)); rows(head, x) }
        } else {
            var from = 0
            while (from < l.size) {
                val (start, end) = dayOf(l[from].modified)
                var to = from + 1
                while (to < l.size && l[to].modified in start until end) to++
                val part = l.subList(from, to)
                val head = name(l[from].modified, start)
                out.add(Line(head, part))
                rows(head, part)
                from = to
            }
        }
        if (sounds.isNotEmpty()) { out.add(Line(AUDIO, sounds)); rows(AUDIO, sounds) }
        lines = out
        notifyDataSetChanged()
        return order
    }

    private fun sound(f: Stock.Item) = f.kind in Sign.SOUND || f.kind in Audio.KINDS
    /** Documents are tiles only when the person has chosen the grid for them. */
    private fun picture(f: Stock.Item) = !sound(f) && (f.kind != "whatsapp_document" || DocView.grid(act))
    private fun document(f: Stock.Item) = f.kind == "whatsapp_document" || f.kind == Docs.UNSORTED || !Thumbs.isImage(f.path) && !Thumbs.isVideo(f.path) && Docs.isDoc(f.file)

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
    override fun getViewTypeCount() = 4
    override fun getItemViewType(position: Int) = if (lines.isEmpty()) 2 else lines[position].let { if (it.day != null) 1 else if (it.shape >= 0) 3 else 0 }
    override fun isEnabled(position: Int) = false

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val line = lines.getOrNull(position) ?: return FrameLayout(act).apply {
            setPadding(dp(16), 0, dp(16), 0)
            addView(kit.none(empty).apply { background = Ui.shape(act, Ui.CARD, 18, Ui.LINE) }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (line.day != null) return (convertView?.tag as? Head ?: Head()).apply { show(line) }.root
        if (line.shape >= 0) return (convertView?.tag as? One ?: One()).apply { show(line.files[0], line.shape) }.root
        return (convertView?.tag as? Strip ?: Strip()).apply { tiles.forEachIndexed { i, t -> t.show(line.files.getOrNull(i)) } }.root
    }

    /** "Today" with a check box for all of that day. */
    private inner class Head {
        private val title = kit.text("", 12.5f, weight = 700)
        private val arrow = kit.icon(R.drawable.ic_down, Ui.MUTED, 16)
        private val name = kit.across().apply { addView(title); addView(FrameLayout(act).apply { addView(arrow) }, LinearLayout.LayoutParams(dp(32), dp(32))); minimumHeight = dp(44); isFocusable = true }
        private val check = CheckDot(act)
        private val hit = FrameLayout(act).apply { addView(check, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)) }
        val root: LinearLayout = kit.across().apply {
            setPadding(dp(SIDE + 4), dp(6), dp(SIDE - 8), 0)
            addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(hit, LinearLayout.LayoutParams(dp(44), dp(44)))
        }

        init { root.tag = this }

        fun show(l: Line) {
            val day = l.day ?: return
            title.text = if (day == AUDIO) "$day · ${kit.fmt(l.files.size)}" else day
            arrow.animate().cancel()
            arrow.rotation = if (day in folded) -90f else 0f
            name.contentDescription = (if (day in folded) "Open " else "Fold ") + day
            name.setOnClickListener {
                val close = folded.add(day)
                if (!close) folded.remove(day)
                arrow.animate().rotation(if (close) -90f else 0f).setDuration(160).withEndAction { last() }.start()
            }
            val can = l.files.filter { Cloud.canTick(act, it) }
            hit.visibility = if (can.isEmpty()) View.INVISIBLE else View.VISIBLE
            check.checked = can.isNotEmpty() && can.all(page::ticked)
            hit.contentDescription = "Select all of ${l.day}"
            hit.setOnClickListener { check.pop = true; page.tick(can, !can.all(page::ticked)) }
        }
    }

    /** One document or recording as a row; the rows of a day make up a card. */
    private inner class One {
        private val card = kit.column()
        private val line = kit.line()
        val root = FrameLayout(act).apply { setPadding(dp(SIDE), 0, dp(SIDE), 0); addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        private val row: FileRow
        private var shape = -1

        init {
            card.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(1))))
            row = FileRow(kit, card)
            row.more("")
            root.tag = this
        }

        fun show(f: Stock.Item, now: Int) {
            if (now != shape) {
                shape = now
                card.background = kit.cardPart(now)
                val first = now and 1 != 0
                val last = now and 2 != 0
                card.setPadding(dp(14), if (first) dp(4) else 0, dp(14), if (last) dp(4) else 0)
                line.visibility = if (first) View.INVISIBLE else View.VISIBLE
                root.setPadding(dp(SIDE), if (first) dp(4) else 0, dp(SIDE), if (last) dp(6) else 0)
            }
            row.swipe.bind(f.cloud?.id ?: f.path, f.name, Cloud.button(act, f), if (f.stays) null else ({ page.delete(f) }))
            row.sign.show(f) { notifyDataSetChanged() }
            row.name.text = if (f.kind == "whatsapp_voice") "Voice note" else f.name
            row.sub.text = kit.lead(Ui.size(f.size), if (byDay) SimpleDateFormat("h:mm a", Locale.US).format(Date(f.modified)) else kit.day(f.modified), if (f.cloud != null) "in the cloud" else if (f.card) "SD card" else null, page.who(f))
            val can = Cloud.canTick(act, f)
            row.check.checked = page.ticked(f)
            row.tick.visibility = if (can) View.VISIBLE else View.INVISIBLE
            row.tick.contentDescription = "Select ${f.name}"
            row.tick.setOnClickListener { row.check.pop = true; page.tick(listOf(f), !page.ticked(f)) }
            row.root.setOnClickListener { page.open(f) }
            row.root.setOnLongClickListener { if (can) page.tick(listOf(f), !page.ticked(f)); true }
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

    /** One picture. A document has a small label with its kind, and its name and size below. */
    private inner class Tile {
        private val face = SquareFrame(act).apply { clipToOutline = true; background = Ui.shape(act, Ui.THUMB, 12) }
        /** What is seen while there is no picture. */
        private val sign = ImageView(act)
        private val type = kit.text("", 10f, Color.WHITE, 700).apply { setPadding(dp(5), dp(2), dp(5), dp(2)); includeFontPadding = false; setSingleLine(true) }
        private val name = kit.text("", 11f, Ui.INK).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        private val size = kit.text("", 10.5f, Ui.MUTED).apply { setSingleLine(true) }
        val root: LinearLayout = kit.column().apply {
            addView(face, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(name, kit.lp(l = 2, t = 4, r = 2))
            addView(size, kit.lp(l = 2, r = 2, b = 4))
        }
        private val pic = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val note = kit.text("", 11f, Color.WHITE, 700).apply { background = Ui.shape(act, 0x8C080A19.toInt(), 7); setPadding(dp(6), dp(2), dp(6), dp(2)); setSingleLine(true); ellipsize = TextUtils.TruncateAt.END }
        /** Dark behind the white buttons, on a white picture too. */
        private val shade = View(act).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x73080A19, 0x00080A19)) }
        private val check = CheckDot(act, onPicture = true)
        private val hit = FrameLayout(act)
        private val cloud = CloudMark(act, onPicture = true)
        private val bin = FrameLayout(act).apply { addView(kit.icon(R.drawable.ic_trash, Color.WHITE, 19)); kit.ripple(this) }
        private var key: String? = null
        private var small = false

        init {
            val match = ViewGroup.LayoutParams.MATCH_PARENT
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            face.addView(sign, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER).apply { bottomMargin = dp(8) })
            face.addView(pic, FrameLayout.LayoutParams(match, match))
            face.addView(shade, FrameLayout.LayoutParams(match, dp(50), Gravity.BOTTOM))
            face.addView(note, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END).apply { setMargins(dp(36), dp(7), dp(6), 0) })
            face.addView(type, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END).apply { setMargins(dp(36), dp(8), dp(7), 0) })
            hit.addView(check, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.START).apply { setMargins(dp(7), dp(7), 0, 0) })
            face.addView(hit, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START))
            face.addView(cloud, FrameLayout.LayoutParams(dp(40), dp(38), Gravity.BOTTOM or Gravity.START))
            face.addView(bin, FrameLayout.LayoutParams(dp(40), dp(38), Gravity.BOTTOM or Gravity.END))
        }

        fun show(f: Stock.Item?) {
            root.visibility = if (f == null) View.INVISIBLE else View.VISIBLE
            if (f == null) { key = null; pic.tag = null; pic.setImageDrawable(null); return }
            val k = f.cloud?.id ?: f.path
            val same = k == key
            if (!same) { key = k; look(f) } // the same picture again: only its buttons changed
            note.text = if (type.visibility == View.VISIBLE) "" else page.note(f) // the size of a document stands below it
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
            face.background = Ui.shape(act, if (on) Ui.SOFT else Ui.THUMB, 12)
            val to = if (on) .84f else 1f
            for (v in listOf(pic, sign)) {
                v.animate().cancel()
                if (move) v.animate().scaleX(to).scaleY(to).setDuration(220).setInterpolator(EASE).start() else { v.scaleX = to; v.scaleY = to }
            }
        }

        private fun look(f: Stock.Item) {
            val video = Thumbs.isVideo(f.path)
            val image = Thumbs.isImage(f.path)
            val doc = !image && !video
            val e = if (!doc) "" else if (!document(f)) f.file.extension else if (f.cloud != null) FileType.ending(f.name) else FileSign.ending(f.file) { key = null; notifyDataSetChanged() }
            val color = Groups.typeColor(FileGroups.docType(e))
            sign.setImageResource(if (doc) R.drawable.ic_doc else R.drawable.ic_photo)
            sign.setColorFilter(if (doc) color else Ui.MUTED)
            sign.visibility = if (video) View.GONE else View.VISIBLE
            for (v in listOf(type, name, size)) v.visibility = if (doc) View.VISIBLE else View.GONE
            type.text = e.uppercase(Locale.ROOT).ifEmpty { "FILE" }.take(5)
            type.background = Ui.shape(act, color, 6)
            name.text = f.name
            size.text = Ui.size(f.size)
            val ready = { there: Boolean -> pic.visibility = if (there || video) View.VISIBLE else View.INVISIBLE } // a video has its play mark, with or without a picture
            if (f.cloud != null) Cloud.into(act, pic, f.cloud, ready) else Thumbs.into(act, pic, f.path, f.id, px, ready)
        }
    }

    companion object {
        private const val SIDE = 16
        private const val GAP = 2
        /** The part with the recordings, at the end. */
        private const val AUDIO = "Audio"
    }
}
