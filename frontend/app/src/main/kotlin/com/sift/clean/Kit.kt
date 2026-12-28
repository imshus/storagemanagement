package com.sift.clean

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The button above the bottom bar ("Review next cleanup", "Move 3 to Trash"). */
class Dock(val text: String, val enabled: Boolean = true, /** "To cloud" next to it, when these files can go there. */ val cloud: (() -> Unit)? = null, val action: () -> Unit = {})

/** One page of the main screen. */
interface Tab {
    val title: String
    val view: View
    /** The page has just come on screen. */
    fun shown() {}
    /** The numbers behind the pages have changed. */
    fun update() {}
    fun dock(): Dock? = null
    /** True when Back closed something inside the page. */
    fun back(): Boolean = false
}

/** The building blocks of every page, in the sizes of the design (sift-clean/preview/index.html). */
open class Kit(val ctx: Context) {
    val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    fun dp(v: Int) = Ui.dp(ctx, v)
    fun prefs() = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)
    fun fmt(n: Int): String = String.format(Locale.US, "%,d", n)
    fun day(ms: Long): String = SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(ms))
    fun time(ms: Long): String = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(ms))

    /** "2:00 AM" from minutes after midnight. */
    fun clock(minute: Int): String = String.format(Locale.US, "%d:%02d %s", (minute / 60 + 11) % 12 + 1, minute % 60, if (minute < 12 * 60) "AM" else "PM")

    /** [weight] 400 normal, 600 half bold, 700 bold. */
    fun text(t: CharSequence, size: Float, color: Int = Ui.INK, weight: Int = 400) = TextView(ctx).apply {
        text = t
        textSize = size
        setTextColor(color)
        typeface = when (weight) { 700 -> Typeface.DEFAULT_BOLD; 600 -> Ui.semi(); else -> Typeface.DEFAULT }
    }

    fun TextView.oneLine() = apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.END }

    fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun across() = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun lp(w: Int = MATCH, h: Int = WRAP, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    /** A page that scrolls; add to [body]. */
    fun page(body: LinearLayout): ScrollView = ScrollView(ctx).apply {
        body.setPadding(dp(16), dp(8), dp(16), dp(24))
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        addView(body)
    }

    fun icon(res: Int, color: Int, size: Int = 20) = ImageView(ctx).apply {
        setImageResource(res)
        setColorFilter(color)
        layoutParams = FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER)
    }

    /** The rounded square with an icon at the start of a row. */
    fun badge(res: Int, color: Int, back: Int = Ui.tint(color)) = FrameLayout(ctx).apply {
        background = Ui.shape(ctx, back, 14)
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        addView(icon(res, color))
    }

    @SuppressLint("ObsoleteSdkInt")
    fun shadow(v: View) {
        if (Ui.dark) return
        v.elevation = dp(3).toFloat()
        if (Build.VERSION.SDK_INT >= 28) { v.outlineSpotShadowColor = Color.parseColor("#660E1330"); v.outlineAmbientShadowColor = Color.parseColor("#330E1330") }
    }

    fun card(parent: LinearLayout, pad: Int = 16): LinearLayout = column().apply {
        background = Ui.shape(ctx, Ui.CARD, 22)
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        shadow(this)
        parent.addView(this, lp(b = 12))
    }

    fun list(parent: LinearLayout): LinearLayout = card(parent).apply { setPadding(dp(14), dp(4), dp(14), dp(4)) }

    fun h2(t: String) = text(t, 15f, weight = 700).apply { letterSpacing = -0.013f }

    fun head(parent: LinearLayout, title: String, right: View? = null) {
        val r = across()
        r.addView(h2(title), lp(0, WRAP, 1f))
        if (right != null) r.addView(right)
        parent.addView(r, lp(l = 4, t = 20, r = 4, b = 10))
    }

    /** A small button in the accent colour ("+ Auto", "Allow", "Scan"). */
    fun pill(label: String, onClick: () -> Unit) = text(label, 13f, Ui.ACCENT, 700).apply {
        background = Ui.shape(ctx, Ui.SOFT, 12)
        setPadding(dp(14), dp(7), dp(14), dp(7))
        setOnClickListener { onClick() }
        ripple(this)
    }

    fun link(label: String, onClick: () -> Unit) = text(label, 13f, Ui.ACCENT, 700).apply {
        setPadding(dp(8), dp(10), dp(4), dp(10))
        setOnClickListener { onClick() }
    }

    fun ripple(v: View) {
        val out = TypedValue()
        if (ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)) v.foreground = ctx.getDrawable(out.resourceId)
        v.clipToOutline = v.background != null
    }

    fun line() = View(ctx).apply { setBackgroundColor(Ui.LINE) }

    class Row(val root: LinearLayout, val title: TextView, val sub: TextView)

    /** Row content without the card around it: an icon, a title with a small line under it, things on the right. */
    fun rowView(lead: View?, title: CharSequence, sub: CharSequence?, right: List<View> = emptyList(), onClick: (() -> Unit)? = null): Row {
        val r = across().apply { setPadding(0, dp(12), 0, dp(12)); minimumHeight = dp(48) }
        if (lead != null) r.addView(lead, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })
        val t = column()
        val a = text(title, 14f, weight = 600).oneLine()
        val b = text(sub ?: "", 12f, Ui.MUTED).apply { visibility = if (sub == null) View.GONE else View.VISIBLE }
        t.addView(a)
        t.addView(b)
        r.addView(t, lp(0, WRAP, 1f))
        for (v in right) r.addView(v, (v.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(WRAP, WRAP)).apply { leftMargin = dp(12) })
        if (onClick != null) { r.setOnClickListener { onClick() }; ripple(r) }
        return Row(r, a, b)
    }

    fun row(list: LinearLayout, lead: View?, title: CharSequence, sub: CharSequence?, right: List<View> = emptyList(), onClick: (() -> Unit)? = null): Row {
        if (list.childCount > 0) list.addView(line(), LinearLayout.LayoutParams(MATCH, maxOf(1, dp(1))))
        return rowView(lead, title, sub, right, onClick).also { list.addView(it.root) }
    }

    /** "Move 3 to Trash", or "Delete 3" when files are deleted without the Trash. */
    fun toTrash(what: String) = if (Engine.direct(ctx)) "Delete $what" else "Move $what to Trash"

    /** "4.2 MB · 12 Dec": the first part stands out. */
    fun lead(first: String, vararg rest: String?): CharSequence = android.text.SpannableStringBuilder(first).apply {
        setSpan(android.text.style.ForegroundColorSpan(Ui.INK), 0, first.length, 0)
        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, first.length, 0)
        rest.forEach { if (!it.isNullOrEmpty()) append(" · ").append(it) }
    }

    /** A small button at the end of a row, such as the trash can; [says] is read aloud. */
    fun mini(pic: Int, says: String = "", onClick: () -> Unit) = FrameLayout(ctx).apply {
        contentDescription = says
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(44))
        addView(icon(pic, Ui.MUTED))
        setOnClickListener { onClick() }
        ripple(this)
    }

    /** The trash can at the end of a category: everything in it, after a question. */
    fun bin(name: String, onClick: () -> Unit) = mini(R.drawable.ic_trash, "Delete $name", onClick)

    fun arrow() = text("›", 20f, Ui.MUTED).apply { setPadding(0, 0, dp(2), dp(2)) }

    enum class Style { PLAIN, PRIMARY, DANGER }

    fun button(label: String, style: Style = Style.PLAIN, onClick: () -> Unit) = text(label, 15f, weight = 700).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(14), dp(14), dp(14))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        paintButton(this, style, true)
    }

    fun paintButton(b: TextView, style: Style, on: Boolean) {
        b.isEnabled = on
        b.setTextColor(if (!on) Ui.OFF_INK else when (style) { Style.PRIMARY -> Color.WHITE; Style.DANGER -> Ui.BAD; else -> Ui.INK })
        b.background = if (!on) Ui.shape(ctx, Ui.OFF_BG, 16) else if (style == Style.PRIMARY) Ui.primary(ctx) else Ui.shape(ctx, Ui.CARD, 16, Ui.LINE)
        ripple(b)
    }

    /** The big number at the top of a page with a small one on the right. */
    class Total(val root: LinearLayout, val big: TextView, val small: TextView)

    fun total(): Total {
        val r = LinearLayout(ctx).apply { gravity = Gravity.BOTTOM; setPadding(dp(4), 0, dp(4), dp(12)) }
        val a = text("…", 28f, weight = 700).apply { letterSpacing = -0.036f }
        val b = text("", 13f, Ui.MUTED).apply { setPadding(0, 0, 0, dp(5)) }
        r.addView(a, lp(0, WRAP, 1f))
        r.addView(b, lp(WRAP, WRAP))
        return Total(r, a, b)
    }

    fun none(t: String) = text(t, 14f, Ui.MUTED).apply { gravity = Gravity.CENTER; setPadding(dp(10), dp(34), dp(10), dp(34)) }
}

/**
 * A long list that looks like one white card: rows are made as they scroll in, so thousands of
 * files are fine. [make] fills a row and returns its views; [bind] shows one item in them.
 */
class CardList<T, H : Any>(private val kit: Kit, private val make: (LinearLayout) -> H, private val bind: (H, T) -> Unit) : BaseAdapter() {
    var items: List<T> = emptyList()
        private set
    private var empty = "Nothing here"
    val view = ListView(kit.ctx).apply {
        divider = null
        selector = ColorDrawable(Color.TRANSPARENT)
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        setPadding(0, kit.dp(8), 0, kit.dp(24))
    }

    private class Cell<H>(val card: LinearLayout, val line: View, val holder: H) { var shape = -1 }

    /** Things above the card that scroll with it. Call before [start]. */
    fun header(v: View) {
        val box = FrameLayout(kit.ctx).apply { setPadding(kit.dp(16), 0, kit.dp(16), 0); addView(v) }
        view.addHeaderView(box, null, false)
    }

    fun footer(v: View) {
        val box = FrameLayout(kit.ctx).apply { setPadding(kit.dp(16), kit.dp(12), kit.dp(16), 0); addView(v) }
        view.addFooterView(box, null, false)
    }

    fun start() { view.adapter = this }

    fun show(l: List<T>, whenEmpty: String = "Nothing here") {
        items = l
        empty = whenEmpty
        notifyDataSetChanged()
    }

    override fun getCount() = maxOf(1, items.size)
    override fun getItem(position: Int): Any? = items.getOrNull(position)
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = 2
    override fun getItemViewType(position: Int) = if (items.isEmpty()) 1 else 0
    override fun isEnabled(position: Int) = false

    /** Rounded at the top of the first row and at the bottom of the last one. */
    private fun back(pos: Int): GradientDrawable {
        val r = kit.dp(22).toFloat()
        val a = if (pos and 1 != 0) r else 0f
        val b = if (pos and 2 != 0) r else 0f
        return GradientDrawable().apply { setColor(Ui.CARD); cornerRadii = floatArrayOf(a, a, a, a, b, b, b, b) }
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        if (items.isEmpty()) {
            return FrameLayout(kit.ctx).apply {
                setPadding(kit.dp(16), 0, kit.dp(16), 0)
                addView(kit.none(empty).apply { background = back(3) }, FrameLayout.LayoutParams(kit.MATCH, kit.WRAP))
            }
        }
        val out = convertView as? FrameLayout ?: FrameLayout(kit.ctx).apply {
            setPadding(kit.dp(16), 0, kit.dp(16), 0)
            val card = kit.column().apply { setPadding(kit.dp(14), 0, kit.dp(14), 0) }
            val line = kit.line()
            card.addView(line, LinearLayout.LayoutParams(kit.MATCH, maxOf(1, kit.dp(1))))
            addView(card, FrameLayout.LayoutParams(kit.MATCH, kit.WRAP))
            tag = Cell(card, line, make(card))
        }
        @Suppress("UNCHECKED_CAST")
        val c = out.tag as Cell<H>
        val shape = (if (position == 0) 1 else 0) or (if (position == items.size - 1) 2 else 0)
        if (c.shape != shape) {
            c.shape = shape
            c.card.background = back(shape)
            c.card.setPadding(kit.dp(14), if (shape and 1 != 0) kit.dp(4) else 0, kit.dp(14), if (shape and 2 != 0) kit.dp(4) else 0)
            c.line.visibility = if (shape and 1 != 0) View.INVISIBLE else View.VISIBLE
        }
        bind(c.holder, items[position])
        return out
    }
}
