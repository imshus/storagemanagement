package com.sift.clean

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.abs

/** A row of a list with the cloud button (green with a tick: it is in the cloud) and a trash can at its end; swiping the row to the left deletes too. [front] is the row itself; it needs its own click listener. */
@SuppressLint("ViewConstructor")
class SwipeRow(ctx: Context, val front: LinearLayout) : FrameLayout(ctx) {
    private val kit = Kit(ctx)
    private val cloud = CloudMark(ctx).apply { setOnClickListener { if (!leaving && !dragging) toCloud?.tap?.invoke() } }
    private val bin = kit.bin("") { if (!leaving && !dragging) leave() }
    private var key: Any? = null
    /** Null: this row cannot be deleted, so it does not move. */
    private var delete: (() -> Unit)? = null
    /** Null: the server has no cloud. */
    private var toCloud: Cloud.Act? = null

    private val red = Paint().apply { color = Ui.BAD_FILL }
    private val can = ctx.getDrawable(R.drawable.ic_trash)?.mutate()?.apply { setTint(Color.WHITE) }
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var leaving = false
    private var far = false
    private var speed: VelocityTracker? = null
    private var anim: ValueAnimator? = null
    private val back = Runnable { if (leaving) { leaving = false; slide(0f) } }

    init {
        setWillNotDraw(false)
        addView(front, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        kit.ripple(front)
        front.addView(cloud, LinearLayout.LayoutParams(kit.dp(36), kit.dp(44)))
        front.addView(bin)
    }

    /** Shows another file ([key], called [name]) in this row; the same file again leaves a swipe that is under way alone. */
    fun bind(key: Any, name: String, toCloud: Cloud.Act?, delete: (() -> Unit)?) {
        this.toCloud = toCloud
        cloud.show(toCloud, name)
        this.delete = delete
        bin.visibility = if (delete == null) View.GONE else View.VISIBLE
        bin.contentDescription = "Delete $name"
        if (key == this.key) return
        this.key = key
        removeCallbacks(back)
        anim?.cancel()
        dragging = false
        leaving = false
        move(0f)
    }

    private fun move(x: Float) {
        front.translationX = x
        val now = -x > width * FAR
        if (now != far) { far = now; if (dragging) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        invalidate()
    }

    /** The row slides out, then the file goes. */
    private fun leave() {
        val go = delete ?: return
        leaving = true
        slide(-width.toFloat()) {
            go()
            // Still here after a moment: the file was not moved, or a question is open.
            postDelayed(back, 900)
        }
    }

    private fun slide(to: Float, done: () -> Unit = {}) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(front.translationX, to).apply {
            duration = 180
            interpolator = EASE
            addUpdateListener { move(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var stopped = false
                override fun onAnimationCancel(a: Animator) { stopped = true }
                override fun onAnimationEnd(a: Animator) { if (!stopped) done() }
            })
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val open = -front.translationX
        if (open <= 0f) return
        c.save()
        c.clipRect(width - open, 0f, width.toFloat(), height.toFloat())
        c.drawPaint(red)
        val s = Ui.dp(context, if (far) 26 else 22)
        val x = width - Ui.dp(context, 32)
        can?.setBounds(x - s / 2, (height - s) / 2, x + s / 2, (height + s) / 2)
        can?.draw(c)
        c.restore()
    }

    private fun drags(e: MotionEvent): Boolean {
        if (dragging) return true
        if (delete == null || leaving || e.pointerCount > 1) return false
        val dx = e.x - downX
        if (dx > -slop || abs(dx) < abs(e.y - downY) * 1.5f) return false
        dragging = true
        downX = e.x
        parent?.requestDisallowInterceptTouchEvent(true) // or the list starts to scroll
        return true
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = e.x
            downY = e.y
            dragging = false
            speed?.recycle()
            speed = VelocityTracker.obtain()
        }
        speed?.addMovement(e)
        return e.actionMasked == MotionEvent.ACTION_MOVE && drags(e)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(e)
        speed?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> move((e.x - downX).coerceIn(-width.toFloat(), 0f))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                speed?.computeCurrentVelocity(1000)
                val quick = (speed?.xVelocity ?: 0f) < -Ui.dp(context, 700) && -front.translationX > Ui.dp(context, 40)
                dragging = false
                if (e.actionMasked == MotionEvent.ACTION_UP && (far || quick)) leave() else slide(0f)
            }
        }
        return true
    }

    companion object { private const val FAR = 0.38f }
}

/** A file in a list: a tick, what it is, its name with one or two small lines, the cloud and a trash can. */
class FileRow(kit: Kit, card: LinearLayout) {
    private val ctx = kit.ctx
    val check = CheckDot(ctx)
    /** The finger-sized area around the tick. */
    val tick: View
    private val pic = kit.icon(R.drawable.ic_doc, Ui.ACCENT, 18)
    private val word = kit.text("", 10.5f, weight = 700).apply { gravity = android.view.Gravity.CENTER; setSingleLine(true) }
    val lead = FrameLayout(ctx).apply { addView(pic); addView(word, FrameLayout.LayoutParams(kit.MATCH, kit.MATCH)) }
    private val row = kit.rowView(lead, "", "")
    val name = row.title
    val sub = with(kit) { row.sub.oneLine() }
    /** One more line, hidden while it is empty. */
    val more = with(kit) { text("", 11.5f, Ui.ACCENT, 600).oneLine() }
    val root: LinearLayout = row.root
    val swipe: SwipeRow

    init {
        (name.parent as LinearLayout).addView(more)
        tick = kit.hit(check)
        root.addView(tick, 0)
        swipe = SwipeRow(ctx, root)
        card.addView(swipe)
    }

    fun icon(res: Int, color: Int, back: Int = Ui.tint(color)) {
        word.text = ""
        pic.visibility = View.VISIBLE
        pic.setImageResource(res)
        pic.setColorFilter(color)
        lead.background = Ui.shape(ctx, back, 10)
    }

    /** "PDF" */
    fun letters(t: String, color: Int) {
        pic.visibility = View.INVISIBLE
        word.text = t
        word.setTextColor(color)
        lead.background = Ui.shape(ctx, Ui.tint(color), 10)
    }

    fun more(t: String, color: Int = Ui.ACCENT) {
        more.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE
        more.text = t
        more.setTextColor(color)
    }
}
