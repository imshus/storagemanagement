package com.sift.clean

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * How far files are on their way to the cloud or back: a small panel above the end of every page that has
 * files. It says when all is done, and leaves by itself. [changed]: it has come or gone.
 */
class CloudPanel(private val act: Activity, private val changed: () -> Unit) {
    private val kit = Kit(act)
    private val main = Handler(Looper.getMainLooper())
    private val title = kit.text("", 13f, weight = 700)
    private val percent = kit.text("", 13f, weight = 700).apply { fontFeatureSettings = "tnum" }
    private val bar = ThinBar(act)
    private val line = with(kit) { text("", 11.5f, Ui.MUTED).oneLine() }.apply { fontFeatureSettings = "tnum" }
    private val pause = kit.text("Pause", 12.5f, Ui.ACCENT, 700).apply {
        gravity = Gravity.CENTER
        setPadding(kit.dp(14), kit.dp(8), 0, kit.dp(6))
        setOnClickListener { Cloud.stop() }
    }
    private val box: LinearLayout = kit.column().apply {
        background = Ui.shape(act, Ui.CARD, 18, Ui.LINE)
        setPadding(kit.dp(14), kit.dp(12), kit.dp(14), kit.dp(6))
        elevation = kit.dp(8).toFloat()
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(kit.across().apply { addView(title, kit.lp(0, kit.WRAP, 1f)); addView(percent) })
        addView(bar, kit.lp(kit.MATCH, kit.dp(6), t = 9))
        addView(kit.across().apply { minimumHeight = kit.dp(34); addView(line, kit.lp(0, kit.WRAP, 1f)); addView(pause) }, kit.lp(t = 1))
        setOnClickListener { Cloud.page(act) }
    }
    val view = FrameLayout(act).apply {
        tag = TAG
        visibility = View.GONE
        clipChildren = false
        clipToPadding = false
        setPadding(kit.dp(14), kit.dp(4), kit.dp(14), kit.dp(10))
        addView(box, FrameLayout.LayoutParams(kit.MATCH, kit.WRAP))
    }
    val up: Boolean get() = view.visibility == View.VISIBLE

    private val told = { _: Set<String> -> look() }
    private val tick = Runnable { look() }
    /** Until then it says that all is done. */
    private var until = 0L

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { Cloud.listeners.add(told); look() }
            override fun onViewDetachedFromWindow(v: View) { Cloud.listeners.remove(told); main.removeCallbacks(tick) }
        })
    }

    private fun look() {
        main.removeCallbacks(tick)
        val now = System.currentTimeMillis()
        if (Cloud.running) {
            until = 0
            val p = Cloud.now
            title.text = if (if (p != null) p.doing == Cloud.Doing.BACK else Cloud.onlyBack) "Downloading" else "Uploading to cloud"
            percent.text = "${p?.whole ?: 0}%"
            bar.show(p?.whole ?: 0, Ui.GOLD)
            line.text = if (p == null) "Starting…" else "${kit.fmt(p.at)} of ${Ui.count(p.of, "file")} · ${Ui.size(p.done)} of ${Ui.size(p.total)}"
            pause.visibility = View.VISIBLE
            show(true)
            main.postDelayed(tick, 400)
            return
        }
        // Each end is told once, on the page that is on screen then.
        Cloud.last?.takeIf { it.clean && it !== shown && act.hasWindowFocus() }?.let { e ->
            shown = e
            until = now + 2600
            title.text = if (e.back) "Back on phone" else "Saved to cloud"
            percent.text = "100%"
            bar.show(100, Ui.GOOD)
            line.text = "${Ui.count(e.files, "file")} · ${Ui.size(e.bytes)}"
            pause.visibility = View.GONE
        }
        show(now < until)
        if (now < until) main.postDelayed(tick, until - now + 20)
    }

    private fun show(on: Boolean) {
        if (on == up) return
        view.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            view.alpha = 0f
            view.translationY = kit.dp(12).toFloat()
            view.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(EASE).start()
        }
        changed()
    }

    companion object {
        const val TAG = "cloud panel"
        /** Its height, for what has to stand above it. */
        const val HIGH = 100
        /** The last end of a run that was told. */
        private var shown: Cloud.End? = null
    }
}
