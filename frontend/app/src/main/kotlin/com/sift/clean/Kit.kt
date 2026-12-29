package com.sift.clean

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One of the round buttons that float above the end of a page. [red]: it deletes. [hold]: what a long press does. */
class Pill(val text: String, val icon: Int = 0, val red: Boolean = false, val hold: (() -> Unit)? = null, val tap: () -> Unit)

/** One page of the main screen. */
interface Tab {
    val title: String
    val view: View
    /** The page has just come on screen. */
    fun shown() {}
    /** The numbers behind the pages have changed. */
    fun update() {}
    /** The floating buttons; none while nothing is ticked. */
    fun dock(): List<Pill> = emptyList()
    /** Its size and number of files, beside the title. */
    fun meta(): Pair<String, String>? = null
    /** True when Back closed something inside the page. */
    fun back(): Boolean = false
}

/** The building blocks of every page, in the sizes of the design (sift-clean/design/swift-3.6.html). */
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
        background = Ui.shape(ctx, back, 10)
        layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
        addView(icon(res, color, 18))
    }

    @SuppressLint("ObsoleteSdkInt")
    fun shadow(v: View) {
        if (Ui.dark) return
        v.elevation = dp(2).toFloat()
        if (Build.VERSION.SDK_INT >= 28) { v.outlineSpotShadowColor = 0x40171B26; v.outlineAmbientShadowColor = 0x1A171B26 }
    }

    fun card(parent: LinearLayout, pad: Int = 16): LinearLayout = column().apply {
        background = Ui.shape(ctx, Ui.CARD, 18, Ui.LINE)
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        shadow(this)
        parent.addView(this, lp(b = 12))
    }

    /** The card behind the rows of a long list, piece by piece: 1 = its first row, 2 = its last, 3 = both. */
    fun cardPart(shape: Int): android.graphics.drawable.Drawable {
        val first = shape and 1 != 0
        val last = shape and 2 != 0
        fun part(color: Int, r: Float) = GradientDrawable().apply {
            val a = if (first) r else 0f
            val b = if (last) r else 0f
            setColor(color)
            cornerRadii = floatArrayOf(a, a, a, a, b, b, b, b)
        }
        // A thin line around the whole card: at the sides of every row, at the top of the first and below the last.
        val one = maxOf(1, dp(1))
        val r = dp(18).toFloat()
        return android.graphics.drawable.LayerDrawable(arrayOf(part(Ui.LINE, r), part(Ui.CARD, r - one))).apply { setLayerInset(1, one, if (first) one else 0, one, if (last) one else 0) }
    }

    fun list(parent: LinearLayout): LinearLayout = card(parent).apply { setPadding(dp(14), dp(4), dp(14), dp(4)) }

    fun h2(t: String) = text(t, 15f, weight = 700).apply { letterSpacing = -0.013f }

    /** The small heading above a card. */
    fun caps(t: String) = text(t.uppercase(Locale.US), 11f, Ui.MUTED, 700).apply { letterSpacing = 0.09f; contentDescription = t }

    /** [fold]: the arrow at its end; a tap anywhere on the heading folds too. */
    fun head(parent: LinearLayout, title: String, right: View? = null, fold: Fold? = null) {
        val r = across()
        r.addView(caps(title), lp(0, WRAP, 1f))
        if (right != null) r.addView(right)
        if (fold != null) { r.addView(fold.view); r.setOnClickListener { fold.turn() } }
        parent.addView(r, if (fold != null) lp(l = 4, t = 12, r = 0, b = 2) else lp(l = 4, t = 20, r = 4, b = 10))
    }

    /** A small button in the accent colour ("+ Auto", "Allow", "Scan"). */
    fun pill(label: String, onClick: () -> Unit) = text(label, 12.5f, Ui.ACCENT, 700).apply {
        background = Ui.shape(ctx, Ui.SOFT, 12)
        setPadding(dp(14), dp(7), dp(14), dp(7))
        setOnClickListener { onClick() }
        ripple(this)
    }

    fun link(label: String, onClick: () -> Unit) = text(label, 12.5f, Ui.ACCENT, 700).apply {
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
        val r = across().apply { setPadding(0, dp(8), 0, dp(8)); minimumHeight = dp(52) }
        if (lead != null) r.addView(lead, LinearLayout.LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(12) })
        val t = column()
        val a = text(title, 12.5f, weight = 600).oneLine()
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

    /** The trash can at the end of a category: everything in it, with Undo. */
    fun bin(name: String, onClick: () -> Unit) = mini(R.drawable.ic_trash, "Delete $name", onClick)

    fun arrow() = text("›", 20f, Ui.MUTED).apply { setPadding(0, 0, dp(2), dp(2)) }

    enum class Style { PLAIN, PRIMARY, DANGER }

    fun button(label: String, style: Style = Style.PLAIN, onClick: () -> Unit) = text(label, 13.5f, weight = 700).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(14), dp(14), dp(14))
        Ui.press(this)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        paintButton(this, style, true)
    }

    fun paintButton(b: TextView, style: Style, on: Boolean) {
        b.isEnabled = on
        b.setTextColor(if (!on) Ui.OFF_INK else when (style) { Style.PRIMARY -> Color.WHITE; Style.DANGER -> Ui.BAD; else -> Ui.INK })
        b.background = if (!on) Ui.shape(ctx, Ui.OFF_BG, 14) else if (style == Style.PRIMARY) Ui.primary(ctx) else Ui.shape(ctx, Ui.CARD, 14, Ui.LINE)
        ripple(b)
    }

    /** One tile of a storage card: a part, and under its name how much of it there is. */
    class Cell(val name: String, val color: Int, val sub: String, val tap: (() -> Unit)?)

    /** The tiles, two in a row; when one is left over, the first is as wide as two. */
    fun legend(box: LinearLayout, cells: List<Cell>) {
        box.removeAllViews()
        val odd = cells.size % 2
        val rows = (if (odd == 1) listOf(cells.take(1)) else emptyList()) + cells.drop(odd).chunked(2)
        rows.forEachIndexed { i, part ->
            val r = LinearLayout(ctx)
            part.forEachIndexed { c, x -> r.addView(cell(x), lp(0, WRAP, 1f, l = if (c > 0) 8 else 0)) }
            box.addView(r, lp(t = if (i > 0) 8 else 0))
        }
    }

    private fun cell(c: Cell): View {
        val v = LinearLayout(ctx).apply {
            background = Ui.shape(ctx, Ui.BG, 14)
            setPadding(dp(12), dp(9), dp(10), dp(9))
            minimumHeight = dp(52)
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "${c.name}, ${c.sub}"
            c.tap?.let { go -> setOnClickListener { go() }; Ui.press(this) }
        }
        ripple(v)
        v.addView(View(ctx).apply { background = Ui.shape(ctx, c.color, 5) }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) })
        val t = column()
        t.addView(text(c.name, 12.5f, weight = 700).oneLine())
        t.addView(text(c.sub, 11f, Ui.MUTED).oneLine().apply { fontFeatureSettings = "tnum" }, lp(t = 1))
        v.addView(t, lp(0, WRAP, 1f))
        return v
    }

    /** The tick at the start of a row or above a list, in an area the size of a finger. */
    fun hit(check: CheckDot) = FrameLayout(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(44)).apply { leftMargin = dp(-6); rightMargin = dp(4) }
        addView(check, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
    }

    /** "Select all" above a list. */
    fun selectAll(check: CheckDot, label: String = "Select all", onClick: () -> Unit) = across().apply {
        setPadding(dp(4), 0, dp(8), 0)
        addView(hit(check))
        addView(text(label, 12.5f, weight = 700))
        isFocusable = true
        contentDescription = label
        setOnClickListener { check.pop = true; onClick() }
    }

    /** "Select all" with the order at the end of the same line. */
    fun orderLine(all: LinearLayout, order: View) {
        all.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        all.addView(order, LinearLayout.LayoutParams(WRAP, dp(36)))
    }

    /** A field that opens a small menu: "Newest ▾". */
    class Drop(val view: TextView, names: List<String>) {
        var names = names
            private set
        var at = 0
            set(v) { field = v; view.text = names.getOrElse(v) { "" } }
        fun set(l: List<String>, now: Int) { names = l; at = now }
    }

    /** The size and the number of files at the end of the header of a page. */
    class Meta(kit: Kit) {
        private val size = kit.text("", 14f, weight = 700).apply { gravity = Gravity.END; fontFeatureSettings = "tnum" }
        private val count = kit.text("", 11f, Ui.MUTED).apply { gravity = Gravity.END }
        val view = kit.column().apply { gravity = Gravity.END; addView(size, LinearLayout.LayoutParams(kit.WRAP, kit.WRAP)); addView(count, LinearLayout.LayoutParams(kit.WRAP, kit.WRAP)) }
        fun show(m: Pair<String, String>?) { size.text = m?.first ?: ""; count.text = m?.second ?: "" }
    }

    fun drop(says: String, names: List<String>, now: Int, onPick: (Int) -> Unit): Drop {
        val v = text("", 13f, weight = 600).oneLine().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.shape(ctx, Ui.CARD, 14, Ui.LINE)
            setPadding(dp(12), 0, dp(10), 0)
            val down = ctx.getDrawable(R.drawable.ic_down)?.mutate()?.apply { setTint(Ui.MUTED); setBounds(0, 0, dp(16), dp(16)) }
            setCompoundDrawablesRelative(null, null, down, null)
            isFocusable = true
            Ui.press(this)
        }
        val d = Drop(v, names).apply { at = now }
        v.setOnClickListener {
            val m = android.widget.PopupMenu(ctx, v)
            d.names.forEachIndexed { i, n -> m.menu.add(1, i, i, n).isChecked = i == d.at }
            m.menu.setGroupCheckable(1, true, true)
            m.setOnMenuItemClickListener { x -> if (x.itemId != d.at) { d.at = x.itemId; onPick(x.itemId) }; true }
            m.show()
        }
        v.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.contentDescription = "$says: ${v.text}" }
        }
        return d
    }

    /** Search and order next to each other. */
    fun tools(find: SearchBox, order: View) = two(find.view, order, 1.35f)

    fun two(a: View, b: View, wide: Float = 1f) = across().apply {
        addView(a, lp(0, dp(44), wide, r = 8))
        addView(b, lp(0, dp(44), 1f))
    }

    /** The parts of a page rise into place, one after the other. */
    fun enter(v: View) {
        val inside = (v as? ScrollView)?.getChildAt(0) as? ViewGroup
        val parts = if (inside == null) listOf(v) else (0 until inside.childCount).map { inside.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        parts.forEachIndexed { i, x ->
            x.animate().cancel()
            x.alpha = 0f
            x.translationY = dp(10).toFloat()
            x.animate().alpha(1f).translationY(0f).setStartDelay(minOf(i, 3) * 60L).setDuration(450).setInterpolator(EASE).start()
        }
    }

    /** Room below the last row, more while buttons float over the page, and while the [panel] of the cloud does. */
    fun room(v: View, pills: Boolean, panel: Boolean = false) {
        val more = (if (pills) 72 else 0) + (if (panel) CloudPanel.HIGH else 0)
        val b = when (v) { is ListView, is android.widget.GridView -> 24 + more; is ScrollView -> if (v.getChildAt(0) is TextView) -1 else more; else -> -1 }
        if (b < 0) { if (v is ViewGroup) for (i in 0 until v.childCount) room(v.getChildAt(i), pills, panel); return }
        (v as ViewGroup).clipToPadding = false
        if (v.paddingBottom != dp(b)) v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, dp(b))
    }

    fun none(t: String) = text(t, 12.5f, Ui.MUTED).apply { gravity = Gravity.CENTER; setPadding(dp(10), dp(34), dp(10), dp(34)) }
}

/** The small arrow that folds a part of a page away. [key]: it is remembered under this name. [changed] gets true when the part is open now. */
class Fold(kit: Kit, private val key: String?, private val says: String, private val changed: (Boolean) -> Unit) {
    private val prefs = kit.prefs()
    var open = key == null || prefs.getBoolean("open_$key", true)
        private set
    private val arrow = kit.icon(R.drawable.ic_down, Ui.MUTED, 16)
    val view = FrameLayout(kit.ctx).apply {
        layoutParams = LinearLayout.LayoutParams(kit.dp(32), kit.dp(32))
        addView(arrow)
        isFocusable = true
        setOnClickListener { turn() }
    }

    init { arrow.rotation = if (open) 0f else -90f; say() }

    private fun say() { view.contentDescription = if (open) "Fold $says" else "Open $says" }

    fun turn() {
        open = !open
        if (key != null) prefs.edit().putBoolean("open_$key", open).apply()
        arrow.animate().rotation(if (open) 0f else -90f).setDuration(200).setInterpolator(EASE).start()
        say()
        changed(open)
    }
}

/** The round buttons that float above the end of a page: at most two, side by side. */
class PillBar(private val kit: Kit) {
    private val ctx = kit.ctx
    val view: LinearLayout = kit.across().apply {
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
        setPadding(kit.dp(8), kit.dp(8), kit.dp(8), kit.dp(12))
        visibility = View.GONE
    }

    fun show(l: List<Pill>) {
        val was = view.visibility == View.VISIBLE
        view.visibility = if (l.isEmpty()) View.GONE else View.VISIBLE
        if (view.childCount != l.size) {
            view.removeAllViews()
            for (i in l.indices) view.addView(make(), LinearLayout.LayoutParams(kit.WRAP, kit.dp(46)).apply { if (i > 0) leftMargin = kit.dp(10) })
        }
        l.forEachIndexed { i, p -> fill(view.getChildAt(i) as LinearLayout, p) }
        if (was || l.isEmpty()) return
        view.alpha = 0f
        view.translationY = kit.dp(10).toFloat()
        view.animate().alpha(1f).translationY(0f).setDuration(320).setInterpolator(EASE).start()
    }

    private fun make() = kit.across().apply {
        gravity = Gravity.CENTER
        setPadding(kit.dp(18), 0, kit.dp(18), 0)
        elevation = kit.dp(6).toFloat()
        isFocusable = true
        addView(kit.icon(R.drawable.ic_trash, Ui.INK), LinearLayout.LayoutParams(kit.dp(19), kit.dp(19)).apply { rightMargin = kit.dp(8) })
        addView(kit.text("", 12.5f, weight = 700).apply { setSingleLine(true) })
        Ui.press(this)
    }

    private fun fill(v: LinearLayout, p: Pill) {
        val color = if (p.red) Ui.BAD else Ui.ON_ACCENT
        v.background = Ui.shape(ctx, if (p.red) Ui.CARD else Ui.ACCENT, 23, if (p.red) Ui.LINE else null)
        kit.ripple(v)
        (v.getChildAt(0) as ImageView).apply { visibility = if (p.icon == 0) View.GONE else View.VISIBLE; if (p.icon != 0) setImageResource(p.icon); setColorFilter(color) }
        (v.getChildAt(1) as TextView).apply { text = p.text; setTextColor(color) }
        v.contentDescription = p.text
        v.setOnClickListener { p.tap() }
        v.setOnLongClickListener(p.hold?.let { go -> View.OnLongClickListener { go(); true } })
        v.isLongClickable = p.hold != null
    }
}

/** The search field at the top of a page. [changed] is called after every letter. */
class SearchBox(kit: Kit, hint: String, private val changed: (String) -> Unit) {
    val text: String get() = input.text.toString()

    private val clear = kit.text("×", 22f, Ui.MUTED).apply {
        gravity = Gravity.CENTER
        contentDescription = "Clear search"
        visibility = View.GONE
        setOnClickListener { input.setText("") }
    }
    private val input: EditText = EditText(kit.ctx).apply {
        this.hint = hint
        textSize = 12.5f
        setTextColor(Ui.INK)
        setHintTextColor(Ui.MUTED)
        background = null
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setPadding(0, 0, 0, 0)
        setOnEditorActionListener { _, _, _ -> keyboard().hideSoftInputFromWindow(windowToken, 0); clearFocus(); true }
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE; changed(s.toString()) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }
    val view: View = kit.across().apply {
        background = Ui.shape(kit.ctx, Ui.CARD, 14, Ui.LINE)
        setPadding(kit.dp(12), 0, kit.dp(2), 0)
        addView(kit.icon(R.drawable.ic_search, Ui.MUTED), LinearLayout.LayoutParams(kit.dp(20), kit.dp(20)).apply { rightMargin = kit.dp(8) })
        addView(input, kit.lp(0, kit.dp(44), 1f))
        addView(clear, LinearLayout.LayoutParams(kit.dp(36), kit.dp(44)))
    }

    private fun keyboard() = input.context.getSystemService(InputMethodManager::class.java)
    fun empty() { if (input.text.isNotEmpty()) input.setText("") }
    fun hint(t: String) { input.hint = t }

    /** Ready to type. */
    fun type() {
        empty()
        input.requestFocus()
        input.post { keyboard().showSoftInput(input, 0) }
    }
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
    /** The heading of a part, or an item and its place in the card: 1 = first, 2 = last. */
    private class Line<T>(val head: String?, val item: T?, val shape: Int)
    private var lines: List<Line<T>> = emptyList()
    /** Set for a list with parts, each a card of its own under a small heading: the part an item belongs to. */
    var section: ((T) -> String)? = null
    /** Set when the parts can be folded away: the name under which the page remembers it. */
    var folds: String? = null
    /** While something is searched, folded parts are open too. */
    var allOpen = false

    private fun key(head: String) = "open_${folds}_${head.substringBefore(" · ")}"
    private fun open(head: String) = folds == null || allOpen || kit.prefs().getBoolean(key(head), true)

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
        arrange()
        notifyDataSetChanged()
    }

    private fun arrange() {
        val of = section
        val out = ArrayList<Line<T>>(items.size + 8)
        var i = 0
        while (i < items.size) {
            val name = of?.invoke(items[i])
            var end = i + 1
            while (end < items.size && of?.invoke(items[end]) == name) end++
            if (name != null) out.add(Line(name, null, 0))
            if (name == null || open(name)) for (k in i until end) out.add(Line(null, items[k], (if (k == i) 1 else 0) or (if (k == end - 1) 2 else 0)))
            i = end
        }
        lines = out
    }

    override fun getCount() = maxOf(1, lines.size)
    override fun getItem(position: Int): Any? = lines.getOrNull(position)?.item
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = 3
    override fun getItemViewType(position: Int) = if (lines.isEmpty()) 1 else if (lines[position].head != null) 2 else 0
    override fun isEnabled(position: Int) = false

    /** The heading of a part, with the arrow that folds it. */
    private fun heading(old: View?, name: String): View {
        val row = old as? LinearLayout ?: kit.across().apply {
            addView(kit.caps(""), kit.lp(0, kit.WRAP, 1f))
            addView(FrameLayout(kit.ctx).apply { addView(kit.icon(R.drawable.ic_down, Ui.MUTED, 16)) }, LinearLayout.LayoutParams(kit.dp(32), kit.dp(32)))
        }
        val can = folds != null
        row.setPadding(kit.dp(20), kit.dp(if (can) 8 else 16), kit.dp(20), kit.dp(if (can) 2 else 10))
        val title = row.getChildAt(0) as TextView
        title.text = name.uppercase(Locale.US)
        title.contentDescription = name
        val arrow = row.getChildAt(1) as FrameLayout
        arrow.visibility = if (can) View.VISIBLE else View.GONE
        val on = open(name)
        arrow.getChildAt(0).run { animate().cancel(); rotation = if (on) 0f else -90f }
        row.isClickable = can && !allOpen
        if (can) row.contentDescription = if (on) "Fold $name" else "Open $name"
        if (can) row.setOnClickListener {
            if (allOpen) return@setOnClickListener
            kit.prefs().edit().putBoolean(key(name), !on).apply()
            arrow.getChildAt(0).animate().rotation(if (on) -90f else 0f).setDuration(160).withEndAction { arrange(); notifyDataSetChanged() }.start()
        }
        return row
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        if (lines.isEmpty()) {
            return FrameLayout(kit.ctx).apply {
                setPadding(kit.dp(16), 0, kit.dp(16), 0)
                addView(kit.none(empty).apply { background = kit.cardPart(3) }, FrameLayout.LayoutParams(kit.MATCH, kit.WRAP))
            }
        }
        val at = lines[position]
        if (at.head != null) return heading(convertView, at.head)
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
        val shape = at.shape
        if (c.shape != shape) {
            c.shape = shape
            c.card.background = kit.cardPart(shape)
            c.card.setPadding(kit.dp(14), if (shape and 1 != 0) kit.dp(4) else 0, kit.dp(14), if (shape and 2 != 0) kit.dp(4) else 0)
            c.line.visibility = if (shape and 1 != 0) View.INVISIBLE else View.VISIBLE
        }
        @Suppress("UNCHECKED_CAST")
        bind(c.holder, at.item as T)
        return out
    }
}
