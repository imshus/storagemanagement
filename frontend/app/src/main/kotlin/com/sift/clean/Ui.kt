package com.sift.clean

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Colours and shapes from the design (sift-clean/design/swift-3.6.html), light and dark.
 * Every screen calls [start] first: it reads Settings > Appearance and sets the colours below.
 */
object Ui {
    var BG = 0; private set
    var CARD = 0; private set
    var INK = 0; private set
    var MUTED = 0; private set
    var LINE = 0; private set
    var ACCENT = 0; private set
    var SOFT = 0; private set
    /** Text and ticks on [ACCENT]. White does not work there: in the dark the accent is a light gold. */
    var ON_ACCENT = 0; private set
    /** The chosen button of the bottom bar. */
    var GOLD = 0; private set
    var GOOD = 0; private set
    var BAD = 0; private set
    /** Behind white text ("Delete forever"): the same red in light and dark. */
    val BAD_FILL = Color.parseColor("#A44B4B")
    /** The part of the bar that is free space. */
    var FREE = 0; private set
    var THUMB = 0; private set
    var LOG_BG = 0; private set
    var LOG_INK = 0; private set
    var SWITCH_OFF = 0; private set
    var CHECK_OFF = 0; private set
    /** Segmented buttons: the tray and the chosen button. */
    var SEG = 0; private set
    var SEG_ON = 0; private set
    var TOAST = 0; private set
    var TOAST_INK = 0; private set
    var TOAST_LINK = 0; private set
    var SCRIM = 0; private set
    var VEIL = 0; private set
    var OFF_BG = 0; private set
    var OFF_INK = 0; private set
    private var GRAD_FROM = 0
    private var GRAD_TO = 0
    var dark = false; private set

    // The parts of a storage: same colours in light and dark.
    val PHOTOS = Color.parseColor("#3E5C8A")
    val VIDEOS = Color.parseColor("#8E4B5F")
    val AUDIO = Color.parseColor("#B48E4B")
    val DOCS = Color.parseColor("#4F7D69")
    val OTHER = Color.parseColor("#8A8D96")
    val TRASH = Color.parseColor("#9D5B52")
    val SKY = Color.parseColor("#4A7C8B")
    val VIOLET = Color.parseColor("#6C5B85")
    val RED = Color.parseColor("#A44B4B")
    val GREEN = Color.parseColor("#3F7A5B")
    val COPPER = Color.parseColor("#B0693F")
    val OLIVE = Color.parseColor("#7D7A45")

    init { paint(false) }

    private fun paint(d: Boolean) {
        fun c(light: String, night: String) = Color.parseColor(if (d) night else light)
        dark = d
        BG = c("#F6F4EF", "#0D1016")
        CARD = c("#FFFDF9", "#161A22")
        INK = c("#171B26", "#F1EDE3")
        MUTED = c("#676B76", "#9C9A94")
        LINE = c("#E8E3D8", "#272C37")
        ACCENT = c("#22304D", "#D2B373")
        ON_ACCENT = c("#F6E7C4", "#17140C")
        GOLD = c("#A8823F", "#D2B373")
        SOFT = c("#EEEAE0", "#242832")
        GOOD = c("#3F7A5B", "#34D399")
        BAD = c("#A44B4B", "#FB7185")
        FREE = c("#E9E5DA", "#262B36")
        THUMB = c("#E4E0D5", "#232833")
        LOG_BG = c("#171B26", "#07090D")
        LOG_INK = Color.parseColor("#E9E4D8")
        SWITCH_OFF = c("#CBC6B9", "#444A57")
        CHECK_OFF = c("#CBC6B9", "#444A57")
        SEG = c("#EBE7DD", "#1B1F29")
        SEG_ON = c("#FFFDF9", "#2A303D")
        TOAST = c("#171B26", "#F1EDE3")
        TOAST_INK = c("#FFFFFF", "#171B26")
        TOAST_LINK = c("#E2C27E", "#7A5C22")
        SCRIM = c("#73171B26", "#A6000000")
        VEIL = c("#A6F6F4EF", "#A60D1016")
        OFF_BG = c("#E4E0D5", "#232833")
        OFF_INK = c("#8C8B84", "#77766F")
        GRAD_FROM = Color.parseColor("#3E5C8A")
        GRAD_TO = Color.parseColor("#6C5B85")
    }

    /** "system", "light" or "dark" (Settings > Appearance). */
    fun mode(ctx: Context): String = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).getString("theme", "system") ?: "system"

    fun setMode(ctx: Context, mode: String) {
        ctx.getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putString("theme", mode).apply()
    }

    private fun wantsDark(act: Activity): Boolean = when (mode(act)) {
        "dark" -> true
        "light" -> false
        else -> act.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    /** With which colours each open screen was built. */
    private val built = java.util.WeakHashMap<Activity, Boolean>()
    private var watching = false

    /** The colours are shared by all screens, so one that was built before the theme changed is built again when it comes back. */
    private fun watch(app: android.app.Application) {
        if (watching) return
        watching = true
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) {
                val was = built[a] ?: return
                val want = wantsDark(a)
                if (dark != want) paint(want)
                if (was != want && !a.isFinishing) a.recreate()
            }
            override fun onActivityCreated(a: Activity, state: android.os.Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, state: android.os.Bundle) {}
            override fun onActivityDestroyed(a: Activity) { built.remove(a) }
        })
    }

    /** First line of every screen's onCreate: colours, dialog style and the bars of the phone. */
    @Suppress("DEPRECATION")
    fun start(act: Activity) {
        paint(wantsDark(act))
        built[act] = dark
        watch(act.application)
        act.setTheme(if (dark) R.style.AppDark else R.style.AppLight)
        act.window.statusBarColor = BG
        act.window.navigationBarColor = CARD
        act.window.decorView.systemUiVisibility =
            if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** "1 photo", "2 photos", "1,284 photos". */
    fun count(n: Int, one: String, many: String = one + "s") =
        String.format(java.util.Locale.US, "%,d %s", n, if (n == 1) one else many)

    /** The same for Google, which counts in steps of 1024: its 15 GB would be 16.1 GB in the phone's Settings. */
    fun googleSize(bytes: Long): String {
        var n = bytes.toDouble()
        var u = 0
        while (n >= 1000 && u < 4) { n /= 1024; u++ }
        val unit = listOf("B", "KB", "MB", "GB", "TB")[u]
        return if (u >= 3 || u == 2 && n < 10) String.format(java.util.Locale.US, "%.1f %s", n, unit) else String.format(java.util.Locale.US, "%.0f %s", n, unit)
    }

    /** Readable size, counted the way the phone's own Settings do: 45 KB, 486 MB, 18.4 GB. */
    fun size(bytes: Long): String = when {
        bytes < 1000 -> "$bytes B"
        bytes < 1_000_000 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1e3)
        bytes < 10_000_000 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1e6)
        bytes < 1_000_000_000 -> String.format(java.util.Locale.US, "%.0f MB", bytes / 1e6)
        else -> String.format(java.util.Locale.US, "%.1f GB", bytes / 1e9)
    }

    fun shape(ctx: Context, fill: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(ctx, radiusDp).toFloat()
        if (stroke != null) setStroke(dp(ctx, 1), stroke)
    }

    /** The main button: blue to violet. */
    fun primary(ctx: Context, radiusDp: Int = 14): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(GRAD_FROM, GRAD_TO)).apply { cornerRadius = dp(ctx, radiusDp).toFloat() }

    /** [color] at about 10%, behind an icon of that colour. */
    fun tint(color: Int, alpha: Int = 0x1A) = Color.argb(if (dark) alpha + 0x14 else alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** Medium-bold text (weight 600 in the design). */
    fun semi(): Typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /** Titles and big numbers. */
    fun serif(): Typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.SERIF, 600, false) else Typeface.create(Typeface.SERIF, Typeface.BOLD)

    /** Gives a little under the finger. The tap itself is not touched. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun press(v: View) = v.setOnTouchListener { x, e ->
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> if (x.isEnabled) x.animate().scaleX(.97f).scaleY(.97f).setDuration(90).start()
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> x.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }
        false
    }

    /** The top line of a screen opened from the main one: a back button and the name. */
    fun header(act: Activity, title: TextView, /** At the end of the line. */ end: View? = null): View {
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        row.addView(iconButton(act, R.drawable.ic_back, "Back") { act.onBackPressedCompat() }, LinearLayout.LayoutParams(dp(act, 36), dp(act, 36)).apply { rightMargin = dp(act, 10) })
        title.textSize = 18f
        title.setSingleLine(true)
        title.ellipsize = android.text.TextUtils.TruncateAt.END
        row.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (end != null) row.addView(end, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(act, 10) })
        return row
    }

    @Suppress("DEPRECATION")
    private fun Activity.onBackPressedCompat() = onBackPressed()

    /** A small square button with an icon (back, bell). */
    fun iconButton(ctx: Context, icon: Int, label: String, onClick: () -> Unit): FrameLayout = FrameLayout(ctx).apply {
        background = shape(ctx, CARD, 12, LINE)
        press(this)
        contentDescription = label
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(ImageView(ctx).apply { setImageResource(icon); setColorFilter(INK) }, FrameLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20), android.view.Gravity.CENTER))
    }
}
