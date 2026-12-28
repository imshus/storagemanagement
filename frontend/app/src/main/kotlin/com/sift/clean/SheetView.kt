package com.sift.clean

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.OverScroller
import kotlin.math.max
import kotlin.math.min

/** One table like in Excel: letters on top, row numbers on the left; both stay when the cells are scrolled. */
class SheetView(ctx: Context) : View(ctx) {
    /** A cell was tapped: "B7" and its words. */
    var onCell: ((String, String) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val rowHigh = 34 * d
    private val pad = 8 * d
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1B1F24.toInt(); textSize = 13.5f * resources.displayMetrics.scaledDensityOr(d) }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5B6470.toInt(); textSize = 11.5f * resources.displayMetrics.scaledDensityOr(d); textAlign = Paint.Align.CENTER }
    private val line = Paint().apply { color = 0xFFE1E5EA.toInt(); strokeWidth = 1f }
    private val head = Paint().apply { color = 0xFFF1F3F6.toInt() }
    private val picked = Paint().apply { color = 0xFF1F9D61.toInt(); style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val base = -(ink.ascent() + ink.descent()) / 2
    private val baseSmall = -(small.ascent() + small.descent()) / 2

    private var rows: List<SheetRow> = emptyList()
    /** Where each column begins; one more for the end. */
    private var lefts = FloatArray(1)
    private var side = 0f
    private var cell: Pair<Int, Int>? = null
    private var x = 0f
    private var y = 0f
    private var zoom = 1f
    private val scroller = OverScroller(ctx)

    @Suppress("DEPRECATION")
    private fun android.util.DisplayMetrics.scaledDensityOr(d: Float) = if (scaledDensity > 0) scaledDensity else d

    fun show(s: Sheet) {
        rows = s.rows
        val wide = FloatArray(max(1, s.columns)) { 48 * d }
        // The first rows say how wide a column is; a very long text is cut and read by a tap.
        for (r in s.rows.asSequence().take(400)) r.cells.forEachIndexed { c, t -> if (t != null && wide[c] < MOST * d) wide[c] = max(wide[c], min(MOST * d, ink.measureText(t, 0, min(t.length, 60)) + 2 * pad)) }
        val l = FloatArray(wide.size + 1)
        for (c in wide.indices) l[c + 1] = l[c] + wide[c]
        lefts = l
        side = max(34 * d, small.measureText((s.rows.lastOrNull()?.number ?: 1).toString()) + 2 * pad)
        x = 0f
        y = 0f
        zoom = 1f
        cell = null
        scroller.forceFinished(true)
        contentDescription = "Table with ${Ui.count(s.rows.size, "row")} and ${Ui.count(s.columns, "column")}"
        invalidate()
    }

    private val wide: Float get() = max(0f, (lefts[lefts.size - 1] + side) * zoom - width)
    private val high: Float get() = max(0f, (rows.size + 1) * rowHigh * zoom - height)
    private fun hold() { x = x.coerceIn(0f, wide); y = y.coerceIn(0f, high); invalidate() }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = hold()

    /** Can the table itself still follow a finger that moves right ([dir] > 0) or left? */
    fun canPan(dir: Int): Boolean = if (dir > 0) x > 1 else x < wide - 1

    private fun columnAt(at: Float): Int { val i = lefts.binarySearch(at); return (if (i >= 0) i else -i - 2).coerceIn(0, lefts.size - 2) }

    override fun onDraw(c: Canvas) {
        c.drawColor(0xFFFFFFFF.toInt())
        if (rows.isEmpty()) return
        c.save()
        c.scale(zoom, zoom)
        val w = width / zoom
        val h = height / zoom
        val sx = x / zoom
        val sy = y / zoom
        val first = (sy / rowHigh).toInt().coerceIn(0, rows.size - 1)
        val last = ((sy + h) / rowHigh).toInt().coerceIn(0, rows.size - 1)
        val from = columnAt(sx)
        val to = columnAt(sx + w)
        c.save()
        c.clipRect(side, rowHigh, w, h)
        for (r in first..last) {
            val top = rowHigh + r * rowHigh - sy
            val row = rows[r]
            for (k in from..min(to, row.cells.size - 1)) {
                val t = row.cells[k] ?: continue
                val left = side + lefts[k] - sx
                val room = lefts[k + 1] - lefts[k] - 2 * pad
                val s = if (t.length < 4 || ink.measureText(t, 0, min(t.length, 200)) <= room && t.length <= 200) t else TextUtils.ellipsize(t.take(200), ink, room, TextUtils.TruncateAt.END).toString()
                c.drawText(s, if (row.right[k]) left + pad + room - ink.measureText(s) else left + pad, top + rowHigh / 2 + base, ink)
            }
            c.drawLine(side, top + rowHigh, min(w, side + lefts[lefts.size - 1] - sx), top + rowHigh, line)
        }
        val end = min(h, rowHigh + rows.size * rowHigh - sy)
        for (k in from..to) (side + lefts[k + 1] - sx).let { c.drawLine(it, rowHigh, it, end, line) }
        cell?.let { (r, k) -> c.drawRect(side + lefts[k] - sx, rowHigh + r * rowHigh - sy, side + lefts[k + 1] - sx, rowHigh + (r + 1) * rowHigh - sy, picked) }
        c.restore()
        c.save()
        c.clipRect(0f, rowHigh, side, h)
        c.drawRect(0f, rowHigh, side, end, head)
        for (r in first..last) {
            val top = rowHigh + r * rowHigh - sy
            c.drawText(rows[r].number.toString(), side / 2, top + rowHigh / 2 + baseSmall, small)
            c.drawLine(0f, top + rowHigh, side, top + rowHigh, line)
        }
        c.restore()
        c.save()
        c.clipRect(side, 0f, w, rowHigh)
        c.drawRect(side, 0f, w, rowHigh, head)
        for (k in from..to) {
            c.drawText(SheetTable.letters(k), side + (lefts[k] + lefts[k + 1]) / 2 - sx, rowHigh / 2 + baseSmall, small)
            (side + lefts[k + 1] - sx).let { c.drawLine(it, 0f, it, rowHigh, line) }
        }
        c.restore()
        c.drawRect(0f, 0f, side, rowHigh, head)
        c.drawLine(0f, rowHigh, w, rowHigh, line)
        c.drawLine(side, 0f, side, h, line)
        c.restore()
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        x = scroller.currX.toFloat()
        y = scroller.currY.toFloat()
        hold()
    }

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { scroller.forceFinished(true); parent?.requestDisallowInterceptTouchEvent(true); return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val before = zoom
            zoom = (zoom * d.scaleFactor).coerceIn(0.5f, 3f)
            val k = zoom / before
            x = (x + d.focusX) * k - d.focusX
            y = (y + d.focusY) * k - d.focusY
            hold()
            return true
        }
    })

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val cx = e.x / zoom - side
            val cy = e.y / zoom - rowHigh
            val r = ((cy + y / zoom) / rowHigh).toInt()
            if (cx < 0 || cy < 0 || r !in rows.indices || cx + x / zoom >= lefts[lefts.size - 1]) return true
            val k = columnAt(cx + x / zoom)
            cell = r to k
            val at = SheetTable.letters(k) + rows[r].number
            val t = rows[r].cells.getOrNull(k).orEmpty()
            onCell?.invoke(at, t)
            invalidate()
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (pinch.isInProgress) return true
            parent?.requestDisallowInterceptTouchEvent(true)
            x += distanceX
            y += distanceY
            hold()
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            scroller.fling(x.toInt(), y.toInt(), -velocityX.toInt(), -velocityY.toInt(), 0, wide.toInt(), 0, high.toInt())
            invalidate()
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        taps.onTouchEvent(e)
        return true
    }

    private companion object { const val MOST = 240 }
}

/** A file with tables on the whole page: the words of the tapped cell, the table, and its sheets. [load] reads one, away from the screen's thread. */
class SheetPage(private val kit: Kit, private val load: (Int, (Sheet) -> Unit) -> Unit) : LinearLayout(kit.ctx) {
    private val table = SheetView(context)
    private val cell = kit.text("", 13f, 0xFF1B1F24.toInt()).apply { maxLines = 4; setTextIsSelectable(true); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val note = kit.text("", 12f, 0xFF5B6470.toInt())
    private val tabs = LinearLayout(context)
    private val strip = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }
    private var names: List<String> = emptyList()
    private var at = 0

    init {
        orientation = VERTICAL
        setBackgroundColor(0xFFFFFFFF.toInt())
        val p = Ui.dp(context, 12)
        cell.setPadding(p, p * 3 / 4, p, p * 3 / 4)
        addView(cell, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(table, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        note.setPadding(p, p / 2, p, p / 2)
        addView(note, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        strip.setBackgroundColor(0xFFF1F3F6.toInt())
        addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        table.onCell = { ref, t -> cell.text = if (t.isEmpty()) "$ref   empty" else "$ref   $t" }
    }

    fun canPan(dir: Int) = table.canPan(dir)

    /** The sheets of a new file; the first of them comes with it. */
    fun show(l: List<String>, s: Sheet) {
        names = l
        at = 0
        strip.visibility = if (l.size > 1) VISIBLE else GONE
        strip.scrollTo(0, 0)
        put(s)
    }

    private fun put(s: Sheet) {
        cell.text = if (s.rows.isEmpty()) "This sheet is empty" else "Tap a cell to read all of it"
        note.text = "Only the first ${kit.fmt(s.rows.size)} rows are shown here. Open the file in Excel or Sheets for all of them."
        note.visibility = if (s.more) VISIBLE else GONE
        table.show(s)
        paint()
    }

    private fun paint() {
        tabs.removeAllViews()
        names.forEachIndexed { i, n ->
            tabs.addView(kit.text(n, 13f, if (i == at) 0xFF157347.toInt() else 0xFF5B6470.toInt(), if (i == at) 700 else 500).apply {
                gravity = Gravity.CENTER
                minHeight = Ui.dp(context, 44)
                setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), 0)
                if (i == at) setBackgroundColor(0xFFFFFFFF.toInt())
                contentDescription = if (i == at) "Sheet $n, shown" else "Sheet $n"
                setOnClickListener { if (i != at) { at = i; paint(); load(i) { s -> if (at == i) put(s) } } }
            })
        }
    }
}
