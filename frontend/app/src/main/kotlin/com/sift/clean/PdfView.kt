package com.sift.clean

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import java.io.Closeable
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A PDF that is open for reading. One thread at a time. */
interface PdfBook : Closeable {
    val pages: Int
    /** Height divided by width. */
    fun shape(page: Int): Float
    /** Draws a page of [width] pixels whose corner is at [left], [top] of the picture; the paper is white. */
    fun draw(page: Int, to: Bitmap, left: Float, top: Float, width: Float)

    companion object {
        /** Whether this phone can open a PDF that has a password. Android 15 can; 12 to 14 with a recent Google Play system update. */
        fun knowsPasswords(): Boolean = Build.VERSION.SDK_INT >= 35 || moduleKnows()

        private fun moduleKnows() = Build.VERSION.SDK_INT >= 31 && try { SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 } catch (_: Exception) { false }

        /** Throws SecurityException when the PDF needs a password, or another one. */
        @SuppressLint("NewApi") // knowsPasswords() asks for exactly these
        fun open(f: File, password: String?): PdfBook {
            val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            return try {
                when {
                    password == null -> Plain(PdfRenderer(fd))
                    Build.VERSION.SDK_INT >= 35 -> Plain(PdfRenderer(fd, LoadParams.Builder().setPassword(password).build()))
                    else -> Newer(PdfRendererPreV(fd, LoadParams.Builder().setPassword(password).build()))
                }
            } catch (e: Throwable) {
                try { fd.close() } catch (_: Exception) {}
                throw e
            }
        }

        private fun matrix(width: Float, page: Int, left: Float, top: Float) = Matrix().apply { (width / max(1, page)).let { setScale(it, it) }; postTranslate(left, top) }

        private fun paper(to: Bitmap, left: Float, top: Float, width: Float, shape: Float): Rect? {
            val r = Rect(left.toInt(), top.toInt(), Math.ceil((left + width).toDouble()).toInt(), Math.ceil((top + width * shape).toDouble()).toInt())
            if (!r.intersect(0, 0, to.width, to.height)) return null
            Canvas(to).drawRect(r, Paint().apply { color = Color.WHITE })
            return r
        }
    }

    private class Plain(private val r: PdfRenderer) : PdfBook {
        override val pages get() = r.pageCount
        override fun shape(page: Int) = r.openPage(page).use { it.height / max(1, it.width).toFloat() }
        override fun draw(page: Int, to: Bitmap, left: Float, top: Float, width: Float) = r.openPage(page).use { p ->
            paper(to, left, top, width, p.height / max(1, p.width).toFloat())?.let { p.render(to, it, matrix(width, p.width, left, top), PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
            Unit
        }
        override fun close() = r.close()
    }

    /** The same tool as it comes with Google Play system updates. */
    @SuppressLint("NewApi")
    private class Newer(private val r: PdfRendererPreV) : PdfBook {
        override val pages get() = r.pageCount
        override fun shape(page: Int) = r.openPage(page).use { it.height / max(1, it.width).toFloat() }
        override fun draw(page: Int, to: Bitmap, left: Float, top: Float, width: Float) = r.openPage(page).use { p ->
            paper(to, left, top, width, p.height / max(1, p.width).toFloat())?.let { p.render(to, it, matrix(width, p.width, left, top), RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).build()) }
            Unit
        }
        override fun close() = r.close()
    }
}

/**
 * All pages of a PDF below each other: scroll with one finger, pinch or double tap to zoom. A page is
 * read when it comes near the screen; zoomed in, the part on screen is drawn again in full detail.
 */
class PdfView(ctx: Context) : View(ctx) {
    var onTap: (() -> Unit)? = null
    /** Another page is in the middle of the screen, counted from 0. */
    var onPage: ((Int, Int) -> Unit)? = null

    private val gap = Ui.dp(ctx, 8).toFloat()
    private val above = Ui.dp(ctx, 72).toFloat()
    private val below = Ui.dp(ctx, 150).toFloat()

    // One thread for the PDF; its things are only touched there.
    private var worker: ExecutorService? = null
    private var book: PdfBook? = null
    /** Goes up with every file, so that an answer for the last one is not shown. */
    @Volatile private var turn = 0

    private var shapes = FloatArray(0)
    /** Where each page begins, unzoomed; one more for the end. */
    private var tops = FloatArray(1)
    private val pictures = HashMap<Int, Bitmap>()
    private val asked = HashSet<Int>()
    @Volatile private var first = 0
    @Volatile private var last = 0
    private var page = -1

    private var zoom = 1f
    private var x = 0f
    private var y = 0f
    val zoomed: Boolean get() = zoom > 1.01f

    /** The part of the pages that was on screen when the finger rested, in full detail. */
    private class Sharp(val b: Bitmap, val zoom: Float, val x: Float, val y: Float)
    private var sharp: Sharp? = null

    private val white = Paint().apply { color = Color.WHITE }
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private val matrix = Matrix()
    private val scroller = OverScroller(ctx)
    private var anim: ValueAnimator? = null

    /** Opens the file; [done] gets the number of pages, or why it did not work. */
    fun open(f: File, password: String?, done: (Result<Int>) -> Unit) {
        close()
        val my = turn
        val w = Executors.newSingleThreadExecutor()
        worker = w
        run(w) {
            val r = try {
                val b = PdfBook.open(f, password)
                if (turn != my) { b.close(); return@run }
                book = b
                if (b.pages < 1) throw java.io.IOException("no pages")
                Result.success(b.pages to b.shape(0))
            } catch (e: Throwable) { Result.failure(e) }
            post {
                if (turn != my) return@post
                r.onSuccess { (n, s) ->
                    shapes = FloatArray(n) { s }
                    zoom = 1f
                    x = 0f
                    y = 0f
                    place()
                    done(Result.success(n))
                    learn(w, my, 1)
                }.onFailure { done(Result.failure(it)) }
            }
        }
    }

    private fun run(w: ExecutorService, job: () -> Unit) { try { w.execute(job) } catch (_: RejectedExecutionException) {} }

    /** Until its turn comes, a page is taken to be like the first one. */
    private fun learn(w: ExecutorService, my: Int, from: Int) {
        val n = shapes.size
        if (from >= n) return
        run(w) {
            val b = book
            if (turn != my || b == null) return@run
            val to = min(n, from + 40)
            val s = FloatArray(to - from) { i -> try { b.shape(from + i) } catch (_: Throwable) { -1f } }
            post {
                if (turn != my) return@post
                var new = false
                s.forEachIndexed { i, v -> if (v > 0 && v != shapes[from + i]) { shapes[from + i] = v; new = true; pictures.remove(from + i); asked.remove(from + i) } }
                if (new) {
                    // What is on screen stays where it is.
                    val p = pageAt(y / zoom)
                    val far = y / zoom - tops[p]
                    place()
                    y = (tops[p] + far) * zoom
                    if (scroller.isFinished) hold()
                    invalidate()
                }
                learn(w, my, to)
            }
        }
    }

    fun close() {
        turn++
        stopMoving()
        removeCallbacks(detail)
        val w = worker
        worker = null
        if (w != null) { run(w) { try { book?.close() } catch (_: Exception) {}; book = null }; w.shutdown() }
        shapes = FloatArray(0)
        tops = FloatArray(1)
        pictures.clear()
        asked.clear()
        sharp = null
        page = -1
        invalidate()
    }

    private fun place() {
        val t = FloatArray(shapes.size + 1)
        t[0] = above
        for (i in shapes.indices) t[i + 1] = t[i] + shapes[i] * width + gap
        tops = t
        hold()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (shapes.isEmpty()) return
        val p = pageAt(y / zoom)
        if (w != oldw) { pictures.clear(); asked.clear(); sharp = null; turned = true }
        place()
        if (w != oldw && oldw > 0) { zoom = 1f; x = 0f; y = tops[p] - above }
        hold()
    }

    /** The phone was turned: pictures on their way have the old width. */
    private var turned = false

    private fun pageAt(at: Float): Int {
        val i = tops.binarySearch(at)
        return (if (i >= 0) i else -i - 2).coerceIn(0, max(0, shapes.size - 1))
    }

    private val wide: Float get() = max(0f, width * zoom - width)
    private val high: Float get() = max(0f, (tops[tops.size - 1] + below) * zoom - height)
    private fun hold() { x = x.coerceIn(0f, wide); y = y.coerceIn(0f, high) }

    /** Can the page itself still follow a finger that moves right ([dir] > 0) or left? */
    fun canPan(dir: Int): Boolean = zoomed && if (dir > 0) x > 1 else x < wide - 1

    fun go(to: Int) {
        if (to !in shapes.indices) return
        stopMoving()
        val from = y
        val goal = ((tops[to] - above) * zoom).coerceIn(0f, high)
        if (abs(goal - from) > height * 3) { y = goal; return moved() }
        animate { y = from + (goal - from) * it; moved() }
    }

    private fun stopMoving() { scroller.forceFinished(true); anim?.cancel() }

    private fun moved() {
        hold()
        removeCallbacks(detail)
        postDelayed(detail, 160)
        invalidate()
    }

    // ------------------------------------------------------------- pictures

    private fun width(p: Int): Float = min(1f, sqrt(MOST / max(1f, width.toFloat() * width * shapes[p]))) * width

    private fun want(p: Int) {
        if (p !in shapes.indices || p in pictures || p in asked || width <= 0) return
        val w = worker ?: return
        val my = turn
        val wide = width(p)
        val shape = shapes[p]
        asked.add(p)
        turned = false
        run(w) {
            val b = book
            val near = p in first - 1..last + 1
            val pic = if (turn != my || b == null || !near) null else try {
                Bitmap.createBitmap(max(1, wide.toInt()), max(1, (wide * shape).toInt()), Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); b.draw(p, it, 0f, 0f, it.width.toFloat()) }
            } catch (_: Throwable) { null }
            post {
                if (turn != my || turned) return@post
                if (pic != null) {
                    asked.remove(p)
                    pictures[p] = pic
                    forget()
                    invalidate()
                } else if (!near) { asked.remove(p); if (p in first..last) invalidate() } // it is wanted after all
                // else it stays a white page: it cannot be drawn
            }
        }
    }

    /** Pages far from the screen are given up when there are too many. */
    private fun forget() {
        var bytes = pictures.values.sumOf { it.byteCount.toLong() }
        val middle = (first + last) / 2
        for (p in pictures.keys.sortedByDescending { abs(it - middle) }) {
            if (bytes <= ROOM || p in first - 1..last + 1) break
            bytes -= pictures.remove(p)!!.byteCount
        }
    }

    /** Draws what is on screen once more, in as much detail as the screen can show. */
    private val detail = Runnable { sharpen() }
    private fun sharpen() {
        val w = worker ?: return
        if (width <= 0 || height <= 0 || shapes.isEmpty() || anim?.isRunning == true || !scroller.isFinished) return
        if ((first..last).none { width * zoom > width(it) * 1.15f }) { sharp = null; return }
        sharp?.let { if (it.zoom == zoom && it.x == x && it.y == y) return }
        val my = turn
        val z = zoom
        val sx = x
        val sy = y
        val parts = (first..last).map { it to tops[it] * z - sy }
        val wide = width
        val high = height
        run(w) {
            val b = book
            if (turn != my || b == null || zoom != z || y != sy) return@run
            val pic = try {
                Bitmap.createBitmap(wide, high, Bitmap.Config.ARGB_8888).also { for ((p, top) in parts) b.draw(p, it, -sx, top, wide * z) }
            } catch (_: Throwable) { null }
            post { if (turn == my && pic != null && width == wide) { sharp = Sharp(pic, z, sx, sy); invalidate() } }
        }
    }

    override fun onDraw(c: Canvas) {
        if (shapes.isEmpty() || width <= 0) return
        first = pageAt(y / zoom)
        last = pageAt((y + height) / zoom)
        for (p in first..last) {
            box.set(-x, tops[p] * zoom - y, width * zoom - x, (tops[p] + shapes[p] * width) * zoom - y)
            c.drawRect(box, white)
            val b = pictures[p]
            if (b != null) c.drawBitmap(b, null, box, smooth) else want(p)
        }
        want(last + 1)
        want(first - 1)
        sharp?.let { s ->
            val k = zoom / s.zoom
            matrix.setScale(k, k)
            matrix.postTranslate(s.x * k - x, s.y * k - y)
            c.drawBitmap(s.b, matrix, smooth)
        }
        val now = pageAt((y + height / 2f) / zoom)
        if (now != page) {
            page = now
            contentDescription = "Page ${now + 1} of ${shapes.size}"
            onPage?.invoke(now, shapes.size)
        }
    }

    // -------------------------------------------------------------- fingers

    private fun zoom(to: Float, fx: Float, fy: Float) {
        val before = zoom
        zoom = to.coerceIn(1f, MAX)
        val k = zoom / before
        x = (x + fx) * k - fx
        y = (y + fy) * k - fy
        moved()
    }

    private fun animate(step: (Float) -> Unit) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280
            interpolator = EASE
            addUpdateListener { step(it.animatedValue as Float) }
            start()
        }
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        x = scroller.currX.toFloat()
        y = scroller.currY.toFloat()
        moved()
    }

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { stopMoving(); parent?.requestDisallowInterceptTouchEvent(true); return shapes.isNotEmpty() }
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom(zoom * d.scaleFactor, d.focusX, d.focusY); return true }
    })

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { stopMoving(); return true }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (shapes.isEmpty()) return true
            val from = zoom
            val to = if (zoomed) 1f else 2.5f
            animate { zoom(from + (to - from) * it, e.x, e.y) }
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (pinch.isInProgress) return true
            if (abs(distanceY) > abs(distanceX)) parent?.requestDisallowInterceptTouchEvent(true)
            x += distanceX
            y += distanceY
            moved()
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            scroller.fling(x.toInt(), y.toInt(), if (zoomed) -velocityX.toInt() else 0, -velocityY.toInt(), 0, wide.toInt(), 0, high.toInt())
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

    private companion object {
        const val MAX = 8f
        /** Most pixels in the picture of one page; a very long page gets its detail from [sharpen]. */
        const val MOST = 5_000_000f
        /** So much may the pictures of pages take that are not on screen. */
        val ROOM = min(48_000_000L, Runtime.getRuntime().maxMemory() / 5)
    }
}
