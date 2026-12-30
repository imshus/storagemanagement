package com.sift.clean

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast

/**
 * The third page of Home: the storage of the user's Google account, and under it what can be cleaned there. It works in
 * steps, so that somebody whom Google does not let in still gets on: first Google's own pages, which need no connection;
 * then the light access that only shows what fills the account; then the access to clean from here. The last step is left
 * out where Swift may not ask for it ([Google.cleans]): there Google's own pages do the cleaning.
 */
class GoogleHome(private val host: MainActivity) : Kit(host) {
    private val off = column()
    private val storage = StorageCard(this, "Google storage", "google")
    /** Goes into the pager. */
    val card = FrameLayout(ctx).apply { clipChildren = false }
    /** Goes under the pager while this page is on screen. */
    val below = column()
    /** Connecting did not work: then the explanation is open. */
    private var stuck = false

    init {
        off.gravity = Gravity.CENTER
        off.background = Ui.shape(ctx, Ui.CARD, 18, Ui.LINE)
        off.setPadding(dp(24), dp(28), dp(24), dp(24))
        shadow(off)
        off.addView(badge(R.drawable.ic_drive, Ui.ACCENT, Ui.SOFT), LinearLayout.LayoutParams(dp(56), dp(56)).apply { bottomMargin = dp(16) })
        off.addView(text("Clean your Google storage", 18f).apply { typeface = Ui.serif(); gravity = Gravity.CENTER })
        off.addView(text(if (Google.cleans) "See what fills your 15 GB, then delete large files, mails with large attachments and old promotions from here." else "See what fills your 15 GB, then free up space on Google's own pages.", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }, lp(t = 6, b = 18))
        off.addView(button("Connect Google account", Style.PRIMARY) { connect() })
        card.addView(off, FrameLayout.LayoutParams(MATCH, WRAP))
        card.addView(storage.view, FrameLayout.LayoutParams(MATCH, WRAP))
        show()
    }

    private fun connect(vararg more: String) = Google.connect(host, more.toList(), ::says)

    /** What came of connecting. */
    fun says(m: String) {
        host.toast(m)
        stuck = true
        show()
    }

    fun draw() = storage.draw()

    fun show() {
        val linked = Google.isOn(ctx)
        off.visibility = if (linked) View.GONE else View.VISIBLE
        storage.view.visibility = if (linked) View.VISIBLE else View.GONE
        below.removeAllViews()
        if (linked) {
            fill()
            rows()
        } else {
            below.addView(text((if (Google.cleans) "Swift first asks only" else "Swift asks only") + " to see how full your storage is. The connection stays on this phone: your files and mails never go to our server, and you can end it at any time.", 13f, Ui.MUTED), lp(l = 8, t = 14, r = 8))
            pages("Clean without connecting")
            help()
        }
    }

    private fun may(access: String) = Google.can(ctx, access)

    private fun fill() {
        val s = Google.space ?: return storage.show("…", if (Google.loading) "reading…" else "not read", emptyList())
        val parts = listOf(
            StorageCard.Part("Drive", Google.Part.FILES.color, Ui.googleSize(s.drive), s.drive) { open(Google.Part.FILES) },
            StorageCard.Part("Gmail, Photos", Google.Part.MAILS.color, Ui.googleSize(s.rest), s.rest) { open(Google.Part.MAILS) },
            StorageCard.Part("Drive trash", Google.Part.TRASH.color, Ui.googleSize(s.trash), s.trash) { open(Google.Part.TRASH) },
        ).filter { it.bytes > 0 }
        val free = maxOf(0L, s.limit - s.used)
        storage.show(
            Ui.googleSize(s.used), if (s.limit > 0) "used of ${Ui.googleSize(s.limit).replace(".0 ", " ")}" else "used, no limit",
            parts + if (free > 0) listOf(StorageCard.Part("Free", Ui.MUTED, Ui.googleSize(free), free, free = true, tap = null)) else emptyList(),
        )
    }

    /** A part whose cleaning is not allowed yet asks for that first, or opens Google's page for it. */
    private fun open(p: Google.Part) = when {
        may(p.access) -> host.openGoogle(p)
        Google.cleans -> connect(p.access)
        else -> web(if (p == Google.Part.FILES) LARGEST else SPACE)
    }

    private fun rows() {
        if (Google.problem != null || Google.ended) {
            val c = card(below.also { it.addView(View(ctx), lp(MATCH, dp(14))) })
            c.addView(text(Google.problem ?: "Connect again", 15f, weight = 700))
            c.addView(button(if (Google.ended) "Connect again" else "Try again", Style.PRIMARY) { if (Google.ended) connect() else Google.load(ctx, now = true) }, lp(t = 12))
        }
        val drive = may(GoogleApi.DRIVE_ACCESS)
        val mail = may(GoogleApi.MAIL_ACCESS)
        if (drive || mail) {
            head(below, "Clean Google", if (Google.loading) text("Reading…", 13f, Ui.MUTED) else link("Read again") { Google.load(ctx, now = true) })
            val l = list(below)
            for (p in Google.Part.entries) if (may(p.access)) part(l, p)
            if (!drive && Google.cleans) row(l, badge(R.drawable.ic_drive, Ui.MUTED), "Google Drive", "Not allowed yet", listOf(pill("Allow") { connect(GoogleApi.DRIVE_ACCESS) }))
            if (!mail && Google.cleans) row(l, badge(R.drawable.ic_mail, Ui.MUTED), "Gmail", "Not allowed yet", listOf(pill("Allow") { connect(GoogleApi.MAIL_ACCESS) }))
            below.addView(text("What you delete goes to Google's own Trash for 30 days. Its space is free when that Trash is emptied.", 12f, Ui.MUTED), lp(l = 4, r = 4, b = 4))
        } else if (Google.cleans) {
            val c = card(below.also { it.addView(View(ctx), lp(MATCH, dp(14))) })
            c.addView(text("Clean from here too", 15f, weight = 700))
            c.addView(text("Swift then finds large files, mails with large attachments and old promotions. Google asks you once more; tick every box there.", 13f, Ui.MUTED), lp(t = 2, b = 12))
            c.addView(button("Allow cleaning", Style.PRIMARY) { connect(GoogleApi.DRIVE_ACCESS, GoogleApi.MAIL_ACCESS) })
        }
        pages(if (Google.cleans) "At Google itself" else "Clean at Google")
        if (stuck || Google.cleans && !(drive && mail)) help()
        val who = Google.email(ctx) ?: "Google account"
        val first = text(who.take(1).uppercase(), 16f, Ui.ACCENT, 700).apply { gravity = Gravity.CENTER; background = Ui.shape(ctx, Ui.SOFT, 10) }
        below.addView(View(ctx), lp(MATCH, dp(14)))
        row(list(below), first, who, "Connected", listOf(text("Disconnect", 13f, Ui.MUTED, 600).apply { setPadding(dp(8), dp(12), 0, dp(12)); setOnClickListener { leave() } }))
    }

    private fun part(l: LinearLayout, p: Google.Part) {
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

    /** Google's own pages: they work for every account, with or without a connection. What a connection does better is left out. */
    private fun pages(title: String) {
        head(below, title)
        val l = list(below)
        row(l, badge(R.drawable.ic_cloud, Ui.ACCENT, Ui.SOFT), "Free up space", "Drive, Gmail and Photos on one page", listOf(arrow())) { web(SPACE) }
        if (!may(GoogleApi.DRIVE_ACCESS)) row(l, badge(Google.Part.FILES.icon, Google.Part.FILES.color), "Largest files in Drive", "Opens Drive, the largest first", listOf(arrow())) { web(LARGEST) }
        if (!may(GoogleApi.MAIL_ACCESS)) row(l, badge(Google.Part.MAILS.icon, Google.Part.MAILS.color), "Mails with large files", "Opens Gmail. Paste the search there", listOf(arrow())) { mails() }
        row(l, badge(R.drawable.ic_photo, Ui.PHOTOS), "Google Photos", "Only Google's own app can clean it", listOf(arrow())) { photos() }
    }

    /** What Google's pages mean when they do not let somebody in. */
    private fun help() {
        val l = list(below.also { b -> b.addView(View(ctx), lp(MATCH, dp(10))) })
        val more = column()
        val arrow = arrow().apply { rotation = if (stuck) 90f else 0f }
        row(l, badge(R.drawable.ic_info, Ui.MUTED), "Google does not let you in?", "What its messages mean, and what helps", listOf(arrow)) {
            val open = more.visibility != View.VISIBLE
            more.visibility = if (open) View.VISIBLE else View.GONE
            arrow.animate().rotation(if (open) 90f else 0f).setDuration(200).start()
        }
        more.visibility = if (stuck) View.VISIBLE else View.GONE
        more.setPadding(dp(2), 0, dp(2), dp(14))
        l.addView(more, lp())
        fun say(title: String, words: String) {
            more.addView(text(title, 13.5f, weight = 700), lp(t = 12))
            more.addView(text(words, 13f, Ui.MUTED), lp(t = 2))
        }
        say("Not connected", "Google's page was closed before the last step. Connect again and go on until you have tapped Continue or Allow at the end.")
        if (Google.cleans) say("“Google hasn't verified this app”", "Google shows this when Swift asks for cleaning, because it has not checked Swift yet. If you trust Swift, tap Advanced and then Go to Swift.")
        if (Google.cleans) say("“Access blocked” or “This app is blocked”", "Connecting is open to every private Google account. Until Google has checked Swift, only a limited number of people can allow cleaning. If Google stops you there, use Google's own pages on this screen. They always work.")
        say("It asks to connect again", "Google ended the connection, for example after you changed your password. Connect again, nothing is lost.")
        say("A work or school account", "Its administrator can block other apps. Use your private Google account.")
    }

    private fun leave() = Google.disconnect(ctx) { ok ->
        if (!host.isDestroyed) host.toast(if (ok) "Google account disconnected" else "Disconnected here. To be sure, remove Swift at myaccount.google.com too")
    }

    private fun web(page: String) = try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) } catch (_: Exception) { host.toast("No browser found") }

    private fun mails() {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Gmail search", "larger:10M"))
        Toast.makeText(ctx, "Copied: larger:10M. Paste it into the search of Gmail", Toast.LENGTH_LONG).show()
        val app = ctx.packageManager.getLaunchIntentForPackage("com.google.android.gm")
        if (app != null) try { return ctx.startActivity(app) } catch (_: Exception) { }
        web("https://mail.google.com/")
    }

    private fun photos() {
        Toast.makeText(ctx, "Tap your picture, Photos settings, Backup, Manage storage", Toast.LENGTH_LONG).show()
        web("https://photos.google.com/")
    }

    private companion object {
        /** Google's page for everything that fills the account, its trash too. */
        const val SPACE = "https://one.google.com/storage/management"
        /** Drive with the largest files first. */
        const val LARGEST = "https://drive.google.com/drive/quota"
    }
}
