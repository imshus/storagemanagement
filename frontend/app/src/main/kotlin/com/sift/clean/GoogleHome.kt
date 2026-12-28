package com.sift.clean

import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** The third wheel of Home: the storage of the user's Google account, and under it what can be cleaned there. */
class GoogleHome(private val host: MainActivity) : Kit(host) {
    private val off = column()
    private val on = column()
    private val ring = WheelView(ctx, Ui::googleSize)
    private val legend = column()
    /** Goes into the pager. */
    val card = FrameLayout(ctx).apply {
        background = Ui.shape(ctx, Ui.CARD, 18, Ui.LINE)
        setPadding(dp(16), dp(18), dp(16), dp(14))
        shadow(this)
    }
    /** Goes under the pager while this page is on screen. */
    val below = column()

    init {
        off.gravity = Gravity.CENTER
        off.setPadding(dp(8), dp(16), dp(8), dp(16))
        off.addView(badge(R.drawable.ic_drive, Ui.ACCENT, Ui.SOFT), LinearLayout.LayoutParams(dp(56), dp(56)).apply { bottomMargin = dp(16) })
        off.addView(text("Clean your Google storage", 18f).apply { typeface = Ui.serif(); gravity = Gravity.CENTER })
        off.addView(text("See what fills Google Drive and Gmail, and delete large files, mails with large attachments and old promotions from here.", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }, lp(t = 6, b = 18))
        off.addView(button("Connect Google account", Style.PRIMARY) { connect() })
        on.addView(ring, LinearLayout.LayoutParams(dp(WheelView.SIZE), dp(WheelView.SIZE)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(12); bottomMargin = dp(18) })
        on.addView(legend)
        card.addView(off, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))
        card.addView(on, FrameLayout.LayoutParams(MATCH, WRAP))
        ring.onPicked = { wheel() }
        show()
    }

    private fun connect() = Google.connect(host) { host.toast(it) }

    fun draw() = ring.draw()

    fun show() {
        val linked = Google.isOn(ctx)
        off.visibility = if (linked) View.GONE else View.VISIBLE
        on.visibility = if (linked) View.VISIBLE else View.GONE
        below.removeAllViews()
        if (!linked) {
            below.addView(text("Google asks which account to use and what Swift may do. The connection stays on this phone: your files and mails never go to our server, and you can end it at any time.", 13f, Ui.MUTED), lp(l = 8, t = 14, r = 8))
            return
        }
        wheel()
        rows()
    }

    private fun wheel() {
        val s = Google.space
        val parts = if (s == null) emptyList() else listOf(
            WheelView.Part("drive", "Drive", Ui.DOCS, s.drive),
            WheelView.Part("rest", "Gmail, Photos", Ui.RED, s.rest),
            WheelView.Part("trash", "Drive trash", Ui.TRASH, s.trash),
        )
        val limit = s?.limit ?: 0L
        val free = if (s != null && limit > 0) maxOf(0L, limit - s.used) else 0L
        ring.set(parts, if (limit > 0) limit else maxOf(1L, s?.used ?: 1L), s?.used ?: 0L, if (s == null) (if (Google.loading) "reading…" else "not read") else if (limit > 0) "used of ${Ui.googleSize(limit).replace(".0 ", " ")}" else "used, no limit")
        val cells = parts.filter { it.bytes > 0 }.map { p -> Cell(p.name, p.color, Ui.googleSize(p.bytes), ring.picked == p.key) { open(p.key) } }
        legend(legend, cells + if (free > 0) listOf(Cell("Free", Ui.MUTED, Ui.googleSize(free), false, null)) else emptyList())
    }

    private fun open(key: String) = when (key) {
        "drive" -> host.openGoogle(Google.Part.FILES)
        "rest" -> if (Google.can(ctx, GoogleApi.MAIL_ACCESS)) host.openGoogle(Google.Part.MAILS) else photos()
        else -> host.openGoogle(Google.Part.TRASH)
    }

    private fun rows() {
        if (Google.problem != null || Google.ended) {
            val c = card(below.also { it.addView(View(ctx), lp(MATCH, dp(14))) })
            c.addView(text(Google.problem ?: "Connect again", 15f, weight = 700))
            c.addView(button(if (Google.ended) "Connect again" else "Try again", Style.PRIMARY) { if (Google.ended) connect() else Google.load(ctx, now = true) }, lp(t = 12))
        }
        head(below, "Clean Google", if (Google.loading) text("Reading…", 13f, Ui.MUTED) else link("Read again") { Google.load(ctx, now = true) })
        val l = list(below)
        for (p in Google.Part.entries) {
            if (!Google.can(ctx, p.access)) continue
            val f = Google.found(p)
            val unread = f != null && (f.more || f.items.size < f.ids.size)
            val n = f?.ids?.size ?: 0
            val sub = when {
                f == null -> if (Google.loading) "Reading…" else "Not read"
                n == 0 -> if (p == Google.Part.TRASH) "Empty" else "Nothing found"
                else -> Ui.count(n, p.unit).let { if (f.more) it.replaceFirst(" ", "+ ") else it } + if (p == Google.Part.PROMOS) " · older than 6 months" else if (p == Google.Part.TRASH) " · still takes space" else ""
            }
            val size = if (f == null || n == 0) emptyList() else listOf(text((if (unread) "over " else "") + Ui.googleSize(f.bytes), 13f, weight = 700).apply { fontFeatureSettings = "tnum" })
            row(l, badge(p.icon, p.color), p.title, sub, size + arrow()) { host.openGoogle(p) }.sub.oneLine()
        }
        row(l, badge(R.drawable.ic_photo, Ui.PHOTOS), "Google Photos", "Only Google's own app can clean it. Opens it", listOf(arrow())) { photos() }
        for ((access, name) in listOf(GoogleApi.DRIVE_ACCESS to "Google Drive", GoogleApi.MAIL_ACCESS to "Gmail")) {
            if (!Google.can(ctx, access)) row(l, badge(if (access == GoogleApi.MAIL_ACCESS) R.drawable.ic_mail else R.drawable.ic_drive, Ui.MUTED), name, "Not allowed at Google", listOf(pill("Allow") { connect() }))
        }
        below.addView(text("What you delete goes to Google's own Trash for 30 days. Its space is free when that Trash is emptied.", 12f, Ui.MUTED), lp(l = 4, r = 4, b = 12))
        val who = Google.email(ctx) ?: "Google account"
        val first = text(who.take(1).uppercase(), 16f, Ui.ACCENT, 700).apply { gravity = Gravity.CENTER; background = Ui.shape(ctx, Ui.SOFT, 10) }
        row(list(below), first, who, "Connected", listOf(text("Disconnect", 13f, Ui.MUTED, 600).apply { setPadding(dp(8), dp(12), 0, dp(12)); setOnClickListener { leave() } }))
    }

    private fun leave() = Google.disconnect(ctx) { ok ->
        if (!host.isDestroyed) host.toast(if (ok) "Google account disconnected" else "Disconnected here. To be sure, remove Swift at myaccount.google.com too")
    }

    private fun photos() {
        android.widget.Toast.makeText(ctx, "Tap your picture, Photos settings, Backup, Manage storage", android.widget.Toast.LENGTH_LONG).show()
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://photos.google.com/"))) } catch (_: Exception) { host.toast("Open Google Photos on your phone") }
    }
}
