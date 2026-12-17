package com.sift.clean

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/** Colours and shapes from the design (sift-clean/preview/index.html). */
object Ui {
    val BG = Color.parseColor("#F6F7F9")
    val CARD = Color.WHITE
    val INK = Color.parseColor("#0F172A")
    val MUTED = Color.parseColor("#64748B")
    val LINE = Color.parseColor("#E7EAF0")
    val ACCENT = Color.parseColor("#2563EB")
    val SOFT = Color.parseColor("#EFF4FF")
    val GOOD = Color.parseColor("#16A34A")
    val BAD = Color.parseColor("#DC2626")
    val THUMB = Color.parseColor("#DDE3EC")
    val LOG_BG = Color.parseColor("#0F172A")
    val LOG_INK = Color.parseColor("#E2E8F0")
    val SWITCH_OFF = Color.parseColor("#CBD5E1")

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** "1 photo", "2 photos", "1,284 photos". */
    fun count(n: Int, one: String, many: String = one + "s") =
        String.format(java.util.Locale.US, "%,d %s", n, if (n == 1) one else many)

    /** Readable size: 820 B, 45 KB, 3.4 MB, 1.25 GB. */
    fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024L * 1024 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1_048_576.0)
        else -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1_073_741_824.0)
    }

    fun shape(ctx: Context, fill: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(ctx, radiusDp).toFloat()
        if (stroke != null) setStroke(dp(ctx, 1), stroke)
    }
}

/** Lays children left to right and wraps to a new line, with [gap] px between them (for chips). */
class FlowLayout(ctx: Context, private val gap: Int) : ViewGroup(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            measureChild(c, MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (x > 0 && x + c.measuredWidth > maxW) {
                x = 0
                y += lineH + gap
                lineH = 0
            }
            x += c.measuredWidth + gap
            lineH = maxOf(lineH, c.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + lineH + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) {
                x = 0
                y += lineH + gap
                lineH = 0
            }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gap
            lineH = maxOf(lineH, c.measuredHeight)
        }
    }
}

/** A frame as tall as it is wide (trash grid tiles). */
class SquareFrame(ctx: Context) : FrameLayout(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}

/** The design's switch: a 44x26 pill, blue when on, with a white knob. */
class Toggle(ctx: Context) : View(ctx) {
    var checked = false
        set(v) {
            if (field != v) {
                field = v
                contentDescription = if (v) "On" else "Off"
                invalidate()
            }
        }
    var onChange: ((Boolean) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Off"
        setOnClickListener {
            checked = !checked
            onChange?.invoke(checked)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(Ui.dp(context, 44), Ui.dp(context, 26))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = if (checked) Ui.ACCENT else Ui.SWITCH_OFF
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)
        val pad = Ui.dp(context, 3).toFloat()
        val r = (h - 2 * pad) / 2
        val cx = if (checked) w - pad - r else pad + r
        paint.color = Color.WHITE
        canvas.drawCircle(cx, h / 2, r, paint)
    }
}
