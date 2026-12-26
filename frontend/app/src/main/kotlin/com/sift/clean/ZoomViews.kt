package com.sift.clean

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.min

/** A picture that fits the screen; pinch or double tap to zoom, then drag it around. */
class ZoomImage(ctx: Context) : View(ctx) {
    var onTap: (() -> Unit)? = null
    /** Zoomed in: time to read the picture in more detail. */
    var onZoom: (() -> Unit)? = null
    /** A quick swipe up (1) or down (-1) while the whole picture is in view. */
    var onFlick: ((Int) -> Unit)? = null

    private var pic: Bitmap? = null
    private val matrix = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var scale = 1f
    private var left = 0f
    private var top = 0f
    private var anim: ValueAnimator? = null
    val zoomed: Boolean get() = scale > 1.01f

    /** [again]: the same picture, only sharper; the zoom stays as it is. */
    fun show(b: Bitmap?, again: Boolean = false) {
        pic = b
        if (!again) { anim?.cancel(); scale = 1f; left = 0f; top = 0f }
        place()
    }

    /** Pixels on screen per pixel of the picture. */
    private fun ratio(): Float {
        val b = pic ?: return 1f
        return min(width / b.width.toFloat(), height / b.height.toFloat()) * scale
    }

    private fun place() {
        val b = pic
        if (b != null && width > 0 && height > 0) {
            val r = ratio()
            val w = b.width * r
            val h = b.height * r
            left = if (w <= width) (width - w) / 2 else left.coerceIn(width - w, 0f)
            top = if (h <= height) (height - h) / 2 else top.coerceIn(height - h, 0f)
            matrix.setScale(r, r)
            matrix.postTranslate(left, top)
        }
        invalidate()
    }

    /** Zooms so that the point under the finger stays where it is. */
    private fun zoom(to: Float, x: Float, y: Float) {
        val before = scale
        scale = to.coerceIn(1f, MAX)
        val k = scale / before
        left = x - (x - left) * k
        top = y - (y - top) * k
        place()
        if (zoomed) onZoom?.invoke()
    }

    /** Can the picture itself still follow a finger that moves right ([dir] > 0) or left? */
    fun canPan(dir: Int): Boolean {
        val b = pic ?: return false
        if (!zoomed) return false
        return if (dir > 0) left < -1 else left + b.width * ratio() > width + 1
    }

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            anim?.cancel()
            parent?.requestDisallowInterceptTouchEvent(true)
            return pic != null
        }
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom(scale * d.scaleFactor, d.focusX, d.focusY); return true }
    })

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { anim?.cancel(); return true }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (pic == null) return true
            animate(scale, if (zoomed) 1f else 2.5f) { zoom(it, e.x, e.y) }
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (zoomed && !pinch.isInProgress) { left -= distanceX; top -= distanceY; place() }
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (!zoomed) { if (abs(velocityY) > abs(velocityX) * 1.5f) onFlick?.invoke(if (velocityY < 0) 1 else -1); return true }
            val x = left
            val y = top
            animate(0f, 0.16f) { left = x + velocityX * it; top = y + velocityY * it; place() }
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    private fun animate(from: Float, to: Float, step: (Float) -> Unit) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(from, to).apply {
            duration = 280
            interpolator = EASE
            addUpdateListener { step(it.animatedValue as Float) }
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        taps.onTouchEvent(e)
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = place()

    override fun onDraw(c: Canvas) { pic?.let { c.drawBitmap(it, matrix, paint) } }

    companion object { private const val MAX = 8f }
}

/**
 * One page at a time, any number of them: swipe sideways for the next. Only three views exist (the
 * page on screen and its neighbours), so a list of thousands of photos is fine.
 */
class SwipePager<V : View>(
    ctx: Context, make: () -> V, private val bind: (V, Int) -> Unit,
    /** The page itself uses a finger that moves right (1) or left (-1), because it is zoomed in. 0: it cannot be pushed up. */
    private val holds: (V, Int) -> Boolean,
) : ViewGroup(ctx) {
    private val cells: List<V> = List(3) { make().also { v -> addView(v) } }
    private val bound = IntArray(3) { NONE }
    var count = 0
        private set
    var at = 0
        private set
    var onPage: ((Int) -> Unit)? = null
    /** The page on screen is pushed up: how far (0 to 1, FAR and more = letting go counts), and that it was let go there. */
    var onPush: ((Float) -> Unit)? = null
    var onPushed: (() -> Unit)? = null

    private val slop = ViewConfiguration.get(ctx).scaledPagingTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var holdsRight = false
    private var holdsLeft = false
    private var holdsUp = false
    private var pushing = false
    private val back = Runnable { push(0f) }
    private var speed: VelocityTracker? = null
    private var anim: ValueAnimator? = null

    private fun index(p: Int) = Math.floorMod(p, 3)
    val current: V get() = cells[index(at)]
    fun each(what: (V) -> Unit) = cells.forEach(what)

    /** Shows page [p] of [n] pages; everything is filled again. */
    fun show(n: Int, p: Int) {
        anim?.cancel()
        count = n
        at = p.coerceIn(0, maxOf(0, n - 1))
        bound.fill(NONE)
        settle()
    }

    private fun settle() {
        dragging = false
        pushing = false
        removeCallbacks(back)
        for (c in cells) c.translationY = 0f
        onPush?.invoke(0f)
        scrollTo(0, 0)
        for (p in listOf(at, at + 1, at - 1)) {
            val i = index(p)
            val real = p in 0 until count
            cells[i].visibility = if (real) VISIBLE else INVISIBLE
            if (!real) bound[i] = NONE else if (bound[i] != p) { bound[i] = p; bind(cells[i], p) }
        }
        place()
        if (count > 0) onPage?.invoke(at)
    }

    private fun place() { for (p in at - 1..at + 1) cells[index(p)].layout((p - at) * width, 0, (p - at + 1) * width, height) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        for (c in cells) c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()

    /** Slides to the next (1) or previous (-1) page, or back to this one (0). */
    private fun slide(dir: Int) {
        val step = if (at + dir in 0 until count) dir else 0
        anim = ValueAnimator.ofInt(scrollX, step * width).apply {
            duration = 260
            interpolator = EASE
            addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var stopped = false
                override fun onAnimationCancel(a: android.animation.Animator) { stopped = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (stopped) return
                    if (step != 0) { at += step; settle() }
                }
            })
            start()
        }
    }

    /** Moves the page on screen up to [to] (0 = back to its place). */
    private fun push(to: Float, done: () -> Unit = {}) {
        val c = current
        anim = ValueAnimator.ofFloat(c.translationY, to).apply {
            duration = 200
            interpolator = EASE
            addUpdateListener { c.translationY = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var stopped = false
                override fun onAnimationCancel(a: android.animation.Animator) { stopped = true }
                override fun onAnimationEnd(a: android.animation.Animator) { if (!stopped) done() }
            })
            start()
        }
        onPush?.invoke(0f)
    }

    private fun pushes(e: MotionEvent): Boolean {
        if (pushing) return true
        if (dragging || holdsUp || e.pointerCount > 1 || count == 0) return false
        val dy = e.y - downY
        if (dy > -slop || abs(dy) < abs(e.x - downX) * 1.5f) return false
        pushing = true
        downY = e.y
        parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    private fun remember(e: MotionEvent) {
        anim?.let { if (it.isRunning) it.end() }
        downX = e.x
        downY = e.y
        dragging = false
        holdsRight = holds(current, 1)
        holdsLeft = holds(current, -1)
        holdsUp = holds(current, 0)
        pushing = false
        speed?.recycle()
        speed = VelocityTracker.obtain()
    }

    private fun drags(e: MotionEvent): Boolean {
        if (dragging) return true
        if (pushing || e.pointerCount > 1 || count == 0) return false
        val dx = e.x - downX
        if (abs(dx) <= slop || abs(dx) < abs(e.y - downY) || (if (dx > 0) holdsRight else holdsLeft)) return false
        dragging = true
        downX = e.x
        parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) remember(e)
        speed?.addMovement(e)
        return e.actionMasked == MotionEvent.ACTION_MOVE && (drags(e) || pushes(e))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        speed?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (drags(e)) {
                val x = downX - e.x
                val open = if (x > 0) at < count - 1 else at > 0
                scrollTo((if (open) x else x / 3).toInt().coerceIn(-width, width), 0) // the first and the last page give way a little
            } else if (pushes(e)) {
                current.translationY = (e.y - downY).coerceIn(-height.toFloat(), 0f)
                onPush?.invoke(-current.translationY / maxOf(1, height))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                speed?.computeCurrentVelocity(1000)
                val v = speed?.xVelocity ?: 0f
                val quick = abs(v) > Ui.dp(context, 400)
                slide(
                    if (e.actionMasked == MotionEvent.ACTION_CANCEL) 0
                    else if (quick && scrollX != 0 && (v < 0) == (scrollX > 0)) (if (v < 0) 1 else -1)
                    else if (abs(scrollX) > width / 3) (if (scrollX > 0) 1 else -1) else 0,
                )
            } else if (pushing) {
                pushing = false
                // Only a clear push counts, not a quick flick: it deletes the file.
                if (e.actionMasked == MotionEvent.ACTION_CANCEL || -current.translationY < height * FAR) push(0f)
                else push(-height.toFloat()) {
                    onPushed?.invoke()
                    postDelayed(back, 900) // still the same page then: the file was not moved, or a question is open
                }
            }
        }
        return true
    }

    companion object {
        private const val NONE = Int.MIN_VALUE
        /** So much of the height must a page be pushed up. */
        const val FAR = 0.22f
    }
}
