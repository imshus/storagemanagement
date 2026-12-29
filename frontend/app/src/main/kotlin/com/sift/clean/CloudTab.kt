package com.sift.clean

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.os.PersistableBundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import org.json.JSONObject

/**
 * The page Cloud, one of the buttons of the bottom bar, and the only place that shows files of the cloud: pictures and
 * documents by day, audio below them. They open straight from there; ticked, they go back to the phone. Before that:
 * sign in, for every login has its own storage.
 */
class CloudTab(private val host: MainActivity) : Kit(host), Tab, PhotoGrid.Page {
    override val title = "Cloud"
    private val box = FrameLayout(ctx)
    override val view: View = box
    /** What is on screen: "off", "in" (sign in) or "files". */
    private var what = ""

    private val say = { m: String -> host.toast(m) }

    override fun shown() {
        show()
        secret?.let(::showCode)
        ask(now = false)
    }

    /** Files went to the cloud or left it, or the account changed. */
    override fun update() { if (host.page == MainActivity.Page.CLOUD) show() }

    private fun show() {
        val want = if (!Cloud.on(ctx)) "off" else if (Cloud.email(ctx) == null) "in" else "files"
        if (want != what) {
            what = want
            box.removeAllViews()
            box.addView(when (want) { "off" -> off(); "in" -> form(); else -> files }, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        if (want == "files") fill()
        host.metaChanged()
        host.dockChanged()
    }

    override fun meta(): Pair<String, String>? = if (what != "files") null else Ui.size(all.sumOf { it.size }) to Ui.count(all.size, "file")

    // -------------------------------------------------------------- server

    private var asking = false
    /** The server could not be reached: said where the files would be. */
    private var trouble: String? = null

    /** Asks the server for the account and its files; [now]: also when that was a moment ago. */
    private fun ask(now: Boolean) {
        if (asking || !now && System.currentTimeMillis() - askedAt < 20_000) return
        asking = true
        val app = ctx.applicationContext
        Thread {
            // The whole list once in every start of the app, then only when the number or the size differs.
            val e = try { Cloud.check(app, full = askedAt == 0L); null } catch (e: Exception) { CleanLog.add("CLOUD: not asked (${e.javaClass.simpleName}: ${e.message})"); e }
            host.runOnUiThread {
                asking = false
                if (host.isDestroyed) return@runOnUiThread
                if (e == null) askedAt = System.currentTimeMillis()
                trouble = if (e == null) null else plain(e)
                update()
            }
        }.start()
    }

    private fun plain(e: Throwable) = if (e is Backend.ApiException) e.plain else if (e is java.io.IOException) "No connection to the server. Try again." else "That did not work: ${e.message ?: e.javaClass.simpleName}"

    private fun <T> work(job: () -> T, done: (T) -> Unit) = host.work(job, { e ->
        say(plain(e))
        update()
        if (e is Backend.ApiException && e.code == 403 && Cloud.email(ctx) != null) ask(now = true) // signed out from another phone
    }, done)

    private fun off(): View {
        val b = column()
        val c = card(b)
        c.addView(h2("Not available yet"))
        c.addView(text("Here you can keep photos, videos and files in your own storage and open them straight from there. The server (${Cloud.host}) does not offer it yet, or it cannot be reached.", 14f, Ui.MUTED), lp(t = 6, b = 14))
        c.addView(button("Check again", Style.PRIMARY) { ask(now = true); say("Asking the server…") })
        return page(b)
    }

    // ------------------------------------------------------------- sign in

    private fun field(hint: String, type: Int, fill: String?) = EditText(ctx).apply {
        this.hint = hint
        textSize = 16f
        setTextColor(Ui.INK)
        setHintTextColor(Ui.MUTED)
        inputType = InputType.TYPE_CLASS_TEXT or type
        setSingleLine(true)
        if (fill != null) setAutofillHints(fill)
        background = Ui.shape(context, Ui.CARD, 14, Ui.LINE)
        setPadding(dp(14), dp(13), dp(14), dp(13))
    }

    private fun form(): View {
        val b = column()
        b.addView(text("Every login has its own storage on ${Cloud.host}. Keep photos, videos and files there, open them straight from the cloud, and bring them back when you need them. Nobody sees the files of another login.", 14f, Ui.MUTED), lp(l = 4, r = 4, b = 14))
        val email = field("Email", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, View.AUTOFILL_HINT_EMAIL_ADDRESS)
        val code = field("Recovery code", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, null)
        val pass = field("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD, View.AUTOFILL_HINT_PASSWORD).apply { typeface = Typeface.DEFAULT }
        val info = text("", 13f, Ui.MUTED)
        val go = button("", Style.PRIMARY) {}
        lateinit var forgot: TextView
        var mode = 0 // 0 sign in, 1 create, 2 forgotten
        fun paint() {
            code.visibility = if (mode == 2) View.VISIBLE else View.GONE
            pass.hint = if (mode == 0) "Password" else "New password, at least 8 characters"
            pass.setAutofillHints(if (mode == 0) View.AUTOFILL_HINT_PASSWORD else "newPassword")
            go.text = listOf("Sign in", "Create account", "Set new password")[mode]
            info.text = if (mode == 1) "Your files are encrypted on the way and where they are stored. Use a password you have nowhere else." else if (mode == 2) "The recovery code was shown when you made the account. Other phones are signed out." else ""
            info.visibility = if (info.text.isEmpty()) View.GONE else View.VISIBLE
            forgot.visibility = if (mode == 0) View.VISIBLE else View.GONE
        }
        val seg = Seg(ctx, listOf("Sign in", "Create account")) { mode = it; paint() }
        forgot = link("Forgot the password?") { mode = 2; paint(); code.requestFocus() }
        seg.choose(0)
        for (v in listOf(seg, email, code, pass)) b.addView(v, lp(b = 10))
        b.addView(info, lp(l = 4, r = 4, b = 12))
        b.addView(go)
        b.addView(forgot, lp(WRAP, WRAP, t = 4))
        go.setOnClickListener {
            val e = email.text.toString().trim()
            val p = pass.text.toString()
            if ('@' !in e) return@setOnClickListener say("Type your email address")
            if (p.length < if (mode == 0) 1 else 8) return@setOnClickListener say(if (mode == 0) "Type your password" else "The password needs at least 8 characters")
            if (mode == 2 && code.text.isBlank()) return@setOnClickListener say("Type the recovery code")
            val body = JSONObject().put("email", e).put("password", p)
            if (mode == 2) body.put("recovery_code", code.text.toString())
            val path = listOf("/login", "/account", "/reset")[mode]
            host.hideKeyboard()
            val app = ctx.applicationContext
            work({ Backend.cloud(app, "POST", path, body).also { Cloud.save(app, it); keep(it) } }) {
                show()
                ask(now = true)
                secret?.let(::showCode) ?: goOn()
            }
        }
        paint()
        return page(b)
    }

    /** Goes on with the files that were chosen before signing in. */
    private fun goOn() { Cloud.takeLater()?.let { Cloud.send(host, it, say) } }

    /** The server tells a recovery code only once: it is kept until somebody has seen it, also when the phone turns meanwhile. */
    private fun keep(answer: JSONObject) { if (answer.has("recovery_code")) secret = answer.getString("recovery_code") }

    private var dialog: AlertDialog? = null
    private fun showCode(code: String) {
        if (dialog?.isShowing == true) return
        val b = column().apply { setPadding(dp(24), dp(8), dp(24), 0) }
        b.addView(text("If you forget your password, only this code opens your cloud again. It is not shown a second time, so keep it somewhere safe, not only on this phone.", 14f, Ui.MUTED))
        b.addView(text(code, 18f, weight = 700).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(0, dp(16), 0, dp(8)) })
        val d = AlertDialog.Builder(host).setTitle("Your recovery code").setView(b).setCancelable(false)
            .setPositiveButton("I have saved it") { _, _ -> secret = null; goOn() }.setNeutralButton("Copy", null).show()
        dialog = d
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val clip = ClipData.newPlainText("Swift", code)
            // Android 13 and later hide it in the little preview then; older ones do not know the word.
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            android.widget.Toast.makeText(ctx, "Copied", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------- account

    private fun accountMenu(at: View) {
        val m = PopupMenu(ctx, at)
        for ((i, t) in listOf("Read again", "New recovery code", "Sign out", "Delete account").withIndex()) m.menu.add(0, i, i, t)
        m.setOnMenuItemClickListener { when (it.itemId) { 0 -> { askedAt = 0; ask(now = true) }; 1 -> newCode(); 2 -> signOut(); else -> deleteAccount() }; true }
        m.show()
    }

    private fun password(title: String, msg: String, yes: String, then: (JSONObject) -> Unit) {
        val f = field("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD, View.AUTOFILL_HINT_PASSWORD).apply { typeface = Typeface.DEFAULT }
        val b = FrameLayout(ctx).apply { setPadding(dp(24), dp(12), dp(24), 0); addView(f) }
        AlertDialog.Builder(host).setTitle(title).setMessage(msg).setView(b)
            .setPositiveButton(yes) { _, _ -> then(JSONObject().put("password", f.text.toString())) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun newCode() = password("New recovery code", "The old code stops working. Type your password.", "Show code") { b ->
        val app = ctx.applicationContext
        work({ keep(Backend.cloud(app, "POST", "/account/code", b)) }) { secret?.let(::showCode) }
    }

    private fun signOut() {
        val n = Cloud.left(ctx)
        AlertDialog.Builder(host).setTitle("Sign out?")
            .setMessage("Your files stay in the cloud. You need your email and password to reach them again." + if (n > 0) "\n\n${Ui.count(n, "file")} still waiting will stay where they are." else "")
            .setPositiveButton("Sign out") { _, _ ->
                val app = ctx.applicationContext
                Cloud.stop()
                Cloud.clear(app)
                work({ Cloud.save(app, Backend.cloud(app, "POST", "/logout")); Cloud.forget(app) }) { forget() }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun deleteAccount() {
        if (Cloud.running) return say("Pause the move first")
        password("Delete your cloud account?", "All ${Ui.count(Cloud.count(ctx), "file")} in the cloud (${Ui.size(Cloud.used(ctx))}) are deleted for good. Files you moved there are no longer on this phone, so bring back first what you want to keep. This cannot be undone.", "Delete everything") { b ->
            val app = ctx.applicationContext
            work({ Cloud.clear(app); Cloud.save(app, Backend.cloud(app, "POST", "/account/delete", b)); Cloud.forget(app) }) { forget(); say("Your cloud account and its files are deleted") }
        }
    }

    private fun forget() {
        askedAt = 0
        picked.clear()
        kind = 0
        kinds.choose(0)
        show()
    }

    // --------------------------------------------------------------- files

    private val picked = HashSet<String>()
    private var all: List<CloudStored> = emptyList()
    /** What is on screen, in its order. */
    private var shown: List<Stock.Item> = emptyList()
    private var kind = 0
    private var newest = prefs().getString("cloud_order", "new") == "new"

    private val space = text("", 12.5f, weight = 700)
    private val who = text("", 11.5f, Ui.MUTED).oneLine()
    private val spaceBar = ThinBar(ctx)
    /** Only while a move waits: to go on with it, or to give it up. */
    private val job = column()
    private val jobText = text("", 12.5f)
    private val jobGo = pill("Go on") { Cloud.goOn(ctx); show() }
    private val jobDrop = link("Keep the rest on the phone") { Cloud.clear(ctx); show() }
    private val kinds = Seg(ctx, KINDS) { kind = it; picked.clear(); show(); list.setSelection(0) }
    private val check = CheckDot(ctx)
    private val allRow = selectAll(check) { tick(shown, !allTicked()) }
    private val order = drop("Order", listOf("Newest", "Largest"), if (newest) 0 else 1) { i ->
        newest = i == 0
        prefs().edit().putString("cloud_order", if (newest) "new" else "size").apply()
        show()
        list.setSelection(0)
    }
    private val grid = PhotoGrid(host, this)
    private val list = ListView(ctx)
    private val files: View = build()

    private fun build(): View {
        val head = column().apply { setPadding(dp(16), dp(4), dp(16), 0) }
        val c = card(head, 14)
        val top = across()
        top.addView(column().apply { addView(space); addView(who, lp(t = 1)) }, lp(0, WRAP, 1f))
        top.addView(mini(R.drawable.ic_dots, "Cloud account") {}.apply { setOnClickListener { accountMenu(this) } })
        c.addView(top)
        c.addView(spaceBar, lp(MATCH, dp(6), t = 6))
        val j = card(job, 14)
        j.addView(jobText)
        j.addView(across().apply { addView(jobGo); addView(jobDrop, lp(WRAP, WRAP, l = 8)) }, lp(t = 10))
        head.addView(job)
        kinds.choose(0)
        head.addView(kinds, lp(b = 4))
        orderLine(allRow, order.view)
        head.addView(allRow)
        list.divider = null
        list.addHeaderView(head, null, false)
        list.adapter = grid
        return list
    }

    private fun kindOf(f: CloudStored) = when {
        f.kind in Audio.KINDS || f.name.substringAfterLast('.', "").lowercase() in FileType.SOUNDS -> 4
        Thumbs.isImage(f.name) -> 1
        Thumbs.isVideo(f.name) -> 2
        else -> 3
    }

    private fun fill() {
        all = Cloud.all(ctx)
        val used = Cloud.used(ctx)
        val quota = Cloud.quota(ctx)
        space.text = if (quota > 0) "${Ui.size(used)} of ${Ui.size(quota)} used" else "${Ui.size(used)} used"
        who.text = Cloud.email(ctx) ?: ""
        spaceBar.show(if (quota > 0) (used * 100 / quota).toInt().coerceAtLeast(if (used > 0) 1 else 0) else 0, Ui.GOLD)

        val left = Cloud.left(ctx)
        val waits = !Cloud.running && left > 0
        job.visibility = if (waits || !Cloud.running && Cloud.note != null && Cloud.last?.clean != true) View.VISIBLE else View.GONE
        jobText.text = Cloud.note ?: "${Ui.count(left, "file")} waiting"
        (jobGo.parent as View).visibility = if (waits) View.VISIBLE else View.GONE

        val some = all.groupBy(::kindOf)
        kinds.visibility = if (some.size > 1 || kind != 0) View.VISIBLE else View.GONE
        val l = (if (kind == 0) all else some[kind].orEmpty()).map { Cloud.item(ctx, it) }
            .sortedWith(compareByDescending<Stock.Item> { if (newest) it.modified else it.size }.thenByDescending { it.path })
        val none = when {
            all.isNotEmpty() -> "No ${KINDS[kind].lowercase()} here"
            asking -> "Reading…"
            trouble != null -> trouble!!
            else -> "Nothing in the cloud yet. Tap the cloud next to a photo, video or file, or tick some on any page."
        }
        shown = grid.show(l, newest, none, audioLast = true)
        val here = shown.mapNotNullTo(HashSet()) { it.cloud?.id }
        picked.retainAll(here)
        allRow.visibility = if (shown.size > 1) View.VISIBLE else View.GONE
        check.checked = allTicked()
    }

    private fun allTicked() = shown.isNotEmpty() && shown.all(::ticked)
    private fun chosen() = shown.filter(::ticked).mapNotNull { it.cloud }

    override fun open(f: Stock.Item) = shown.mapNotNull { it.cloud }.let { l -> ViewerActivity.openCloud(host, l, l.indexOfFirst { it.id == f.cloud?.id }) }
    override fun ticked(f: Stock.Item) = f.cloud?.id in picked
    override fun tick(l: List<Stock.Item>, on: Boolean) {
        for (id in l.mapNotNull { it.cloud?.id }) if (on) picked.add(id) else picked.remove(id)
        check.checked = allTicked()
        grid.notifyDataSetChanged()
        host.dockChanged()
    }
    override fun delete(f: Stock.Item) { f.cloud?.let { remove(listOf(it)) } }
    override fun note(f: Stock.Item): String? = if (newest) null else Ui.size(f.size)
    /** The folder it came from. */
    override fun who(f: Stock.Item): String? = f.cloud?.path?.substringBeforeLast('/', "")?.substringAfterLast('/')?.ifEmpty { null }

    override fun dock(): List<Pill> {
        val l = if (what == "files") chosen() else emptyList()
        return if (l.isEmpty()) emptyList() else listOf(
            Pill("To phone · ${fmt(l.size)}", R.drawable.ic_phone) { Cloud.restore(host, chosen(), say) { picked.clear(); show() } },
            Pill("Delete · ${fmt(l.size)}", R.drawable.ic_trash, red = true) { remove(chosen()) },
        )
    }

    /** This does ask: the cloud has no trash, and there may be no other copy. */
    private fun remove(l: List<CloudStored>) {
        if (l.isEmpty()) return
        AlertDialog.Builder(host).setTitle("Delete ${Ui.count(l.size, "file")} from the cloud?")
            .setMessage("${Ui.size(l.sumOf { it.size })} will be deleted for good. ${if (l.size == 1) "If it is not on the phone too, there" else "For those that are not on the phone too, there"} is no other copy. This cannot be undone.")
            .setPositiveButton("Delete forever") { _, _ ->
                val app = ctx.applicationContext
                work({ Cloud.delete(app, l) }) { say("${Ui.count(l.size, "file")} deleted from the cloud"); show(); ask(now = true) }
            }.setNegativeButton("Cancel", null).show()
    }

    private companion object {
        val KINDS = listOf("All", "Photos", "Videos", "Docs", "Audio")
        /** When the server was asked last in this start of the app. */
        var askedAt = 0L
        /** A recovery code nobody has seen yet. */
        @Volatile var secret: String? = null
    }
}
