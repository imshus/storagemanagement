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
 * Colours and shapes from the design (sift-clean/preview/index.html), light and dark.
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
    var GOOD = 0; private set
    var BAD = 0; private set
    /** Behind white text ("Delete forever"): the same red in light and dark. */
    val BAD_FILL = Color.parseColor("#E11D48")
    /** The part of the wheel that is free space. */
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

    // The wheel: same colours in light and dark.
    val PHOTOS = Color.parseColor("#4F46E5")
    val VIDEOS = Color.parseColor("#EC4899")
    val AUDIO = Color.parseColor("#F59E0B")
    val DOCS = Color.parseColor("#10B981")
    val OTHER = Color.parseColor("#94A3B8")
    val TRASH = Color.parseColor("#F43F5E")
    val SKY = Color.parseColor("#0EA5E9")
    val VIOLET = Color.parseColor("#7C3AED")

    init { paint(false) }

    private fun paint(d: Boolean) {
        fun c(light: String, night: String) = Color.parseColor(if (d) night else light)
        dark = d
        BG = c("#F4F5FA", "#0B0D17")
        CARD = c("#FFFFFF", "#161929")
        INK = c("#0E1330", "#EEF0FB")
        MUTED = c("#6B7191", "#9AA0C3")
        LINE = c("#E9EBF3", "#262A40")
        ACCENT = c("#4F46E5", "#8B85FF")
        SOFT = c("#EEEDFD", "#24234A")
        GOOD = c("#059669", "#34D399")
        BAD = c("#E11D48", "#FB7185")
        FREE = c("#E6E8F2", "#262A40")
        THUMB = c("#DDE0EC", "#262A40")
        LOG_BG = c("#0E1330", "#05060C")
        LOG_INK = Color.parseColor("#DDE1F7")
        SWITCH_OFF = c("#CFD3E2", "#3A3F5C")
        CHECK_OFF = c("#CFD3E2", "#474D6E")
        SEG = c("#E9EAF3", "#1F2236")
        SEG_ON = c("#FFFFFF", "#373C5C")
        TOAST = c("#0E1330", "#EEF0FB")
        TOAST_INK = c("#FFFFFF", "#0E1330")
        TOAST_LINK = c("#B4B0FF", "#4F46E5")
        SCRIM = c("#730E1330", "#A6000000")
        VEIL = c("#A6F4F5FA", "#A60B0D17")
        OFF_BG = c("#D9DBE8", "#23263A")
        OFF_INK = c("#8A8FA8", "#6B7093")
        GRAD_FROM = c("#4F46E5", "#5B52EE")
        GRAD_TO = Color.parseColor("#7C3AED")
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
        act.setTheme(if (dark) R.style.App_Dark else R.style.App_Light)
        act.window.statusBarColor = BG
        act.window.navigationBarColor = CARD
        act.window.decorView.systemUiVisibility =
            if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** "1 photo", "2 photos", "1,284 photos". */
    fun count(n: Int, one: String, many: String = one + "s") =
        String.format(java.util.Locale.US, "%,d %s", n, if (n == 1) one else many)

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

    /** The main button: indigo to violet. */
    fun primary(ctx: Context, radiusDp: Int = 16): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(GRAD_FROM, GRAD_TO)).apply { cornerRadius = dp(ctx, radiusDp).toFloat() }

    /** [color] at about 10%, behind an icon of that colour. */
    fun tint(color: Int, alpha: Int = 0x1A) = Color.argb(if (dark) alpha + 0x14 else alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** Medium-bold text (weight 600 in the design). */
    fun semi(): Typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /** The top line of a screen opened from the main one: a back button and the name. */
    fun header(act: Activity, title: TextView): View {
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        row.addView(iconButton(act, R.drawable.ic_back, "Back") { act.onBackPressedCompat() }, LinearLayout.LayoutParams(dp(act, 36), dp(act, 36)).apply { rightMargin = dp(act, 10) })
        title.letterSpacing = -0.025f
        row.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    @Suppress("DEPRECATION")
    private fun Activity.onBackPressedCompat() = onBackPressed()

    /** A small square button with an icon (back, bell). */
    fun iconButton(ctx: Context, icon: Int, label: String, onClick: () -> Unit): FrameLayout = FrameLayout(ctx).apply {
        background = shape(ctx, CARD, 12, LINE)
        contentDescription = label
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(ImageView(ctx).apply { setImageResource(icon); setColorFilter(INK) }, FrameLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20), android.view.Gravity.CENTER))
    }
}
