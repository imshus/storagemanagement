package com.sift.clean

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** The design's ease-out curve, used by the bars, the pages and the sheets. */
val EASE = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)

/** A frame as tall as it is wide (review and trash tiles). */
class SquareFrame(ctx: Context) : FrameLayout(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}

/** The design's switch: a 44x26 pill with a white knob that slides. */
class Toggle(ctx: Context) : View(ctx) {
    var checked = false
        set(v) {
            if (field == v) return
            field = v
            stateDescriptionCompat()
            if (isAttachedToWindow && isShown) {
                ValueAnimator.ofFloat(at, if (v) 1f else 0f).apply {
                    duration = 300
                    interpolator = EASE
                    addUpdateListener { at = it.animatedValue as Float; invalidate() }
                }.start()
            } else {
                at = if (v) 1f else 0f
                invalidate()
            }
        }
    var onChange: ((Boolean) -> Unit)? = null

    private var at = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
        stateDescriptionCompat()
        setOnClickListener {
            checked = !checked
            onChange?.invoke(checked)
        }
    }

    private fun stateDescriptionCompat() {
        if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = if (checked) "On" else "Off"
    }

    override fun getAccessibilityClassName(): CharSequence = android.widget.Switch::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        @Suppress("DEPRECATION")
        info.isChecked = checked
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(Ui.dp(context, 44), Ui.dp(context, 26))
    }

    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = mix(Ui.SWITCH_OFF, Ui.ACCENT, at)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)
        val pad = Ui.dp(context, 3).toFloat()
        val r = (h - 2 * pad) / 2
        paint.color = Color.WHITE
        canvas.drawCircle(pad + r + (w - 2 * (pad + r)) * at, h / 2, r, paint)
    }
}

/** The design's round tick. [onPicture] is the smaller one with a white ring, for photo tiles. */
class CheckDot(ctx: Context, private val onPicture: Boolean = false) : View(ctx) {
    var checked = false
        set(v) {
            if (field == v) return
            field = v
            if (v && isAttachedToWindow && isShown && pop) { // the tick pops in; not while a list is being filled
                scaleX = .7f
                scaleY = .7f
                animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(EASE).start()
            }
            pop = false
            invalidate()
        }
    /** The next change comes from a finger. */
    var pop = false

    private val size = Ui.dp(ctx, if (onPicture) 22 else 24)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(ctx, 2).toFloat() }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Ui.ON_ACCENT; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    override fun getAccessibilityClassName(): CharSequence = android.widget.CheckBox::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        @Suppress("DEPRECATION")
        info.isChecked = checked
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(size, size)

    override fun onDraw(canvas: Canvas) {
        val c = size / 2f
        val r = c - ring.strokeWidth / 2
        if (checked) {
            fill.color = Ui.ACCENT
            canvas.drawCircle(c, c, c, fill)
            val u = size * 14f / 24f / 24f // a 14px tick in a 24px circle, drawn on a 24 grid
            val o = c - 12 * u
            tick.strokeWidth = 3 * u
            path.reset()
            path.moveTo(o + 5 * u, o + 12 * u)
            path.lineTo(o + 10 * u, o + 17 * u)
            path.lineTo(o + 19 * u, o + 7 * u)
            canvas.drawPath(path, tick)
        }
        if (!checked && onPicture) { fill.color = 0x66080A19; canvas.drawCircle(c, c, c, fill) } // the ring is seen on a white picture too
        if (!checked || onPicture) {
            ring.color = if (onPicture) Color.WHITE else Ui.CHECK_OFF
            canvas.drawCircle(c, c, r, ring)
        }
    }
}

/** Buttons side by side in a tray; one is chosen, or several with [multi]. */
@SuppressLint("ViewConstructor")
class Seg(
    ctx: Context, labels: List<String>, columns: Int = labels.size, private val multi: Boolean = false,
    /** The chosen button is filled: the three tabs of Home. */ private val strong: Boolean = false,
    private val onPick: (Int) -> Unit,
) : LinearLayout(ctx) {
    private val on = BooleanArray(labels.size)
    private val buttons = ArrayList<TextView>()

    init {
        orientation = VERTICAL
        background = Ui.shape(ctx, Ui.SEG, 14)
        val p = Ui.dp(ctx, 4)
        setPadding(p, p, p, p)
        labels.chunked(columns).forEachIndexed { r, part ->
            val row = LinearLayout(ctx)
            part.forEachIndexed { c, name ->
                val i = r * columns + c
                val b = TextView(ctx).apply {
                    text = name
                    textSize = if (strong) 12.5f else 11.5f
                    typeface = Ui.semi()
                    gravity = Gravity.CENTER
                    setSingleLine(true)
                    minHeight = Ui.dp(ctx, 36)
                    setPadding(p, Ui.dp(ctx, 7), p, Ui.dp(ctx, 7))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        if (multi) on[i] = !on[i] else on.fill(false).also { on[i] = true }
                        paintAll()
                        onPick(i)
                    }
                }
                buttons.add(b)
                row.addView(b, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { if (c > 0) leftMargin = Ui.dp(ctx, 2) })
            }
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { if (r > 0) topMargin = Ui.dp(ctx, 2) })
        }
        paintAll()
    }

    /** Shows button [i] as chosen (-1: none) without calling onPick. */
    fun choose(i: Int) {
        on.fill(false)
        if (i in on.indices) on[i] = true
        paintAll()
    }

    fun chooseAll() { on.fill(true); paintAll() }

    fun chosen(): List<Int> = on.indices.filter { on[it] }

    private fun paintAll() = buttons.forEachIndexed { i, b ->
        b.setTextColor(if (!on[i]) Ui.MUTED else if (strong) Ui.ON_ACCENT else Ui.INK)
        b.background = if (on[i]) Ui.shape(context, if (strong) Ui.ACCENT else Ui.SEG_ON, 11) else null
        b.isSelected = on[i]
    }
}

/** One straight bar cut into coloured parts: what fills a storage or a page. Every part can be seen, however small it is. */
class SplitBar(ctx: Context) : View(ctx) {
    private var parts: List<Pair<Int, Long>> = emptyList()
    private val paint = Paint()
    private val clip = Path()
    private val d = resources.displayMetrics.density
    /** How much of it is drawn, from the left. */
    private var shown = 1f
    private var anim: ValueAnimator? = null

    fun set(p: List<Pair<Int, Long>>) { parts = p.filter { it.second > 0 }; invalidate() }

    /** Grows from the left. */
    fun grow() {
        if (parts.isEmpty()) return
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700
            interpolator = EASE
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        clip.reset()
        clip.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), h / 2f, h / 2f, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (parts.isEmpty()) return
        canvas.clipPath(clip)
        paint.color = Ui.FREE
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.color = Ui.CARD
        canvas.clipRect(0f, 0f, width * shown, height.toFloat())
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint) // shows between the parts
        val gap = 2 * d
        var x = 0f
        widths(parts.map { it.second }, width - gap * (parts.size - 1), 4 * d).forEachIndexed { i, w ->
            paint.color = parts[i].first
            canvas.drawRect(x, 0f, x + w, height.toFloat(), paint)
            x += w + gap
        }
    }

    companion object {
        /** [all] shared out by [sizes], but nobody gets less than [least]: the large ones give it. */
        fun widths(sizes: List<Long>, all: Float, least: Float): List<Float> {
            if (sizes.isEmpty()) return emptyList()
            if (least * sizes.size >= all) return sizes.map { all / sizes.size }
            val small = HashSet<Int>()
            while (true) {
                val sum = sizes.indices.filter { it !in small }.sumOf { sizes[it] }.toDouble()
                val left = all - least * small.size
                fun of(i: Int) = if (i in small) least else (sizes[i] / sum * left).toFloat()
                val more = sizes.indices.filter { it !in small && of(it) < least }
                if (more.isEmpty()) return sizes.indices.map(::of)
                small.addAll(more)
            }
        }
    }
}

/** A gold ring that fills: how far one file is on its way. While it waits, only its pale track is there. */
class Ring(ctx: Context, private val onPicture: Boolean) : View(ctx) {
    /** Asked again while the ring is on screen: the percent that is there. */
    var part: (() -> Int)? = null
        set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    private val back = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val p = part ?: return
        val c = width / 2f
        val r = c - 2 * d
        if (onPicture) { back.color = 0x80080A19.toInt(); canvas.drawCircle(c, c, c, back) }
        paint.color = if (onPicture) 0x59FFFFFF else Ui.FREE
        canvas.drawCircle(c, c, r, paint)
        paint.color = if (onPicture) 0xFFE2C27E.toInt() else Ui.GOLD
        val now = p()
        if (now > 0) canvas.drawArc(c - r, c - r, c + r, c + r, -90f, 3.6f * now.coerceAtMost(100), false, paint)
        postInvalidateDelayed(300)
    }
}

/** A thin bar that fills from the left: how far something is. */
class ThinBar(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var part = 0f
    private var color = Ui.GOLD

    /** [percent] of it, in this [color]. */
    fun show(percent: Int, color: Int) {
        val p = percent.coerceIn(0, 100) / 100f
        if (p == part && color == this.color) return
        part = p
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        paint.color = Ui.FREE
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, paint)
        if (part <= 0) return
        paint.color = color
        canvas.drawRoundRect(0f, 0f, maxOf(h, width * part), h, h / 2, h / 2, paint)
    }
}

/** Two or more pages side by side: swipe between them. As tall as the page on screen; while they move, as the taller of the two. */
class PagerView(ctx: Context) : ViewGroup(ctx) {
    var page = 0
        private set
    var onPage: ((Int) -> Unit)? = null

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var startScroll = 0
    private var dragging = false
    private var anim: ValueAnimator? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val exact = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(exact, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val h = if (w == 0) 0 else {
            val left = (scrollX / w).coerceIn(0, maxOf(0, childCount - 1))
            val moving = dragging || anim?.isRunning == true
            (0 until childCount).filter { it == page || moving && (it == left || it == left + 1) }.maxOfOrNull { getChildAt(it).measuredHeight } ?: 0
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        for (i in 0 until childCount) getChildAt(i).layout(i * w, 0, (i + 1) * w, getChildAt(i).measuredHeight)
        if (!dragging && anim?.isRunning != true) scrollTo(page * w, 0)
    }

    fun go(to: Int, smooth: Boolean = true) {
        val next = to.coerceIn(0, maxOf(0, childCount - 1))
        val changed = next != page
        page = next
        anim?.cancel()
        if (smooth && width > 0) {
            anim = ValueAnimator.ofInt(scrollX, next * width).apply {
                duration = 320
                interpolator = EASE
                addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
                addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { post { requestLayout() } } })
                start()
            }
        } else {
            scrollTo(next * width, 0)
        }
        requestLayout()
        if (changed) onPage?.invoke(next)
    }

    private fun remember(e: MotionEvent) {
        anim?.cancel()
        downX = e.x
        downY = e.y
        startScroll = scrollX
        dragging = false
    }

    private fun drags(e: MotionEvent): Boolean {
        val dx = abs(e.x - downX)
        if (!dragging && dx > slop && dx > abs(e.y - downY)) {
            dragging = true
            requestLayout()
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return dragging
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { remember(e); false }
        MotionEvent.ACTION_MOVE -> drags(e)
        // A tap that stopped the page halfway: let it slide on.
        else -> { if (scrollX != page * width) go(page); false }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> remember(e)
            MotionEvent.ACTION_MOVE -> if (drags(e)) scrollTo((startScroll - (e.x - downX)).toInt().coerceIn(0, (childCount - 1) * width), 0)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dx = e.x - downX
                val far = dragging && abs(dx) > Ui.dp(context, 40)
                dragging = false
                go(if (far) page + (if (dx < 0) 1 else -1) else page)
            }
        }
        return true
    }
}
