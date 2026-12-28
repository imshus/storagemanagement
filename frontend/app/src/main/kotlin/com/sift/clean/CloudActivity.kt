package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.concurrent.Executors

/** The cloud: sign in, the storage of this login by kind, opening files straight from there, how a move is going, and bringing files back. */
class CloudActivity : Activity() {
    private lateinit var kit: Kit
    private lateinit var content: FrameLayout
    private lateinit var menu: View
    private lateinit var loading: View
    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private var working = 0

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(v: Int) = Ui.dp(this, v)
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        CleanLog.init(this)
        kit = Kit(this)
        val root = kit.column().apply { setBackgroundColor(Ui.BG); fitsSystemWindows = true }
        val top = kit.across().apply { setPadding(dp(16), dp(14), dp(16), dp(6)) }
        top.addView(Ui.header(this, kit.text("Cloud", 22f, weight = 700)), LinearLayout.LayoutParams(0, WRAP, 1f))
        menu = Ui.iconButton(this, R.drawable.ic_dots, "Cloud account") { accountMenu() }
        top.addView(menu, LinearLayout.LayoutParams(dp(36), dp(36)))
        root.addView(top)
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        val all = FrameLayout(this)
        all.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
        loading = FrameLayout(this).apply {
            setBackgroundColor(Ui.VEIL)
            isClickable = true
            visibility = View.GONE
            contentDescription = "Loading"
            addView(ProgressBar(context).apply { indeterminateTintList = ColorStateList.valueOf(Ui.ACCENT) }, FrameLayout.LayoutParams(dp(40), dp(40), android.view.Gravity.CENTER))
        }
        all.addView(loading, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(all)
        buildFiles()
        show()
        ask()
    }

    override fun onStart() {
        super.onStart()
        Cloud.listeners.add(told)
        poll.run()
        if (ViewerActivity.takeGone().isNotEmpty()) reload() // deleted while it was open
    }
    override fun onStop() { Cloud.listeners.remove(told); ui.removeCallbacks(poll); super.onStop() }
    override fun onDestroy() {
        pool.shutdownNow()
        if (isFinishing) Cloud.takeLater()
        super.onDestroy()
    }

    /** A run has ended: what it sent is in the list now. */
    private var seen = Cloud.note
    private val told = { _: Set<String> ->
        if (!Cloud.running && Cloud.note !== seen) { seen = Cloud.note; if (seen != null) reload() }
        showProgress()
    }
    private val poll = object : Runnable { override fun run() { showProgress(); ui.postDelayed(this, 700) } }

    private fun <T> work(job: () -> T, failed: () -> Unit = {}, done: (T) -> Unit) {
        working++
        loading.visibility = View.VISIBLE
        Thread {
            val r = try { Result.success(job()) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (--working == 0) loading.visibility = View.GONE
                r.onSuccess(done).onFailure {
                    toast(if (it is Backend.ApiException) it.plain else if (it is java.io.IOException) "No connection to the server. Try again." else "That did not work: ${it.message}")
                    if (it is Backend.ApiException && it.code == 403 && Cloud.email(this) != null) ask() // signed out from another phone
                    failed()
                }
            }
        }.start()
    }

    /** Asks the server for the account and shows the right page. */
    private fun ask() = work({ Cloud.check(applicationContext) }) { show(); if (Cloud.email(this) != null) reload() }

    // ---------------------------------------------------------------- pages

    private var asked: String? = "" // which page is on screen: "off", "in", "files"

    private fun show() {
        val want = if (!Cloud.on(this)) "off" else if (Cloud.email(this) == null) "in" else "files"
        menu.visibility = if (want == "files") View.VISIBLE else View.GONE
        if (want == asked) return head()
        asked = want
        content.removeAllViews()
        content.addView(when (want) { "off" -> off(); "in" -> form(); else -> files }, FrameLayout.LayoutParams(MATCH, MATCH))
        head()
    }

    private fun off(): View {
        val b = kit.column()
        val c = kit.card(b)
        c.addView(kit.h2("Not available yet"))
        c.addView(kit.text("Here you can keep photos, videos and files in your own storage and open them straight from there. The server (${Cloud.host}) does not offer it yet, or it cannot be reached.", 14f, Ui.MUTED), kit.lp(t = 6, b = 14))
        c.addView(kit.button("Check again", Kit.Style.PRIMARY) { asked = ""; ask() })
        return kit.page(b)
    }

    // -------------------------------------------------------------- sign in

    private fun field(hint: String, type: Int, fill: String?) = EditText(this).apply {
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
        val b = kit.column()
        b.addView(kit.text("Every login has its own storage on ${Cloud.host}. Keep photos, videos and files there, open them straight from the cloud, and bring them back when you need them. Nobody sees the files of another login.", 14f, Ui.MUTED), kit.lp(l = 4, r = 4, b = 14))
        val email = field("Email", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, View.AUTOFILL_HINT_EMAIL_ADDRESS)
        val code = field("Recovery code", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, null)
        val pass = field("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD, View.AUTOFILL_HINT_PASSWORD).apply { typeface = Typeface.DEFAULT }
        val info = kit.text("", 13f, Ui.MUTED)
        val go = kit.button("", Kit.Style.PRIMARY) {}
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
        val seg = Seg(this, listOf("Sign in", "Create account")) { mode = it; paint() }
        forgot = kit.link("Forgot the password?") { mode = 2; paint(); code.requestFocus() }
        seg.choose(0)
        for (v in listOf(seg, email, code, pass)) b.addView(v, kit.lp(b = 10))
        b.addView(info, kit.lp(l = 4, r = 4, b = 12))
        b.addView(go)
        b.addView(forgot, kit.lp(WRAP, WRAP, t = 4))
        go.setOnClickListener {
            val e = email.text.toString().trim()
            val p = pass.text.toString()
            if ('@' !in e) return@setOnClickListener toast("Type your email address")
            if (p.length < if (mode == 0) 1 else 8) return@setOnClickListener toast(if (mode == 0) "Type your password" else "The password needs at least 8 characters")
            if (mode == 2 && code.text.isBlank()) return@setOnClickListener toast("Type the recovery code")
            val body = JSONObject().put("email", e).put("password", p)
            if (mode == 2) body.put("recovery_code", code.text.toString())
            val path = listOf("/login", "/account", "/reset")[mode]
            hideKeyboard()
            work({ Backend.cloud(applicationContext, "POST", path, body).also { Cloud.save(applicationContext, it) } }) { r ->
                show()
                reload()
                // Goes on with the files that were chosen before signing in.
                val then = { if (!isFinishing) Cloud.takeLater()?.let { l -> Cloud.send(this, l, ::toast) { showProgress() } }; Unit }
                if (r.has("recovery_code")) showCode(r.getString("recovery_code"), then) else then()
            }
        }
        paint()
        return kit.page(b)
    }

    private fun hideKeyboard() {
        val v = currentFocus ?: return
        getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    private fun showCode(code: String, then: () -> Unit = {}) {
        val box = kit.column().apply { setPadding(dp(24), dp(8), dp(24), 0) }
        box.addView(kit.text("If you forget your password, only this code opens your cloud again. It is not shown a second time, so keep it somewhere safe, not only on this phone.", 14f, Ui.MUTED))
        box.addView(kit.text(code, 18f, weight = 700).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(0, dp(16), 0, dp(8)) })
        val d = AlertDialog.Builder(this).setTitle("Your recovery code").setView(box).setCancelable(false)
            .setPositiveButton("I have saved it") { _, _ -> then() }.setNeutralButton("Copy", null).show()
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val clip = ClipData.newPlainText("Swift", code)
            // Android 13 and later hide it in the little preview then; older ones do not know the word.
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            toast("Copied")
        }
    }

    // -------------------------------------------------------------- account

    private fun accountMenu() {
        val m = PopupMenu(this, menu)
        for ((i, t) in listOf("New recovery code", "Sign out", "Delete account").withIndex()) m.menu.add(0, i, i, t)
        m.setOnMenuItemClickListener { when (it.itemId) { 0 -> newCode(); 1 -> signOut(); else -> deleteAccount() }; true }
        m.show()
    }

    private fun password(title: String, msg: String, yes: String, then: (JSONObject) -> Unit) {
        val f = field("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD, View.AUTOFILL_HINT_PASSWORD).apply { typeface = Typeface.DEFAULT }
        val box = FrameLayout(this).apply { setPadding(dp(24), dp(12), dp(24), 0); addView(f) }
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setView(box)
            .setPositiveButton(yes) { _, _ -> then(JSONObject().put("password", f.text.toString())) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun newCode() = password("New recovery code", "The old code stops working. Type your password.", "Show code") { b ->
        work({ Backend.cloud(applicationContext, "POST", "/account/code", b) }) { showCode(it.getString("recovery_code")) }
    }

    private fun signOut() {
        val n = Cloud.left(this)
        AlertDialog.Builder(this).setTitle("Sign out?")
            .setMessage("Your files stay in the cloud. You need your email and password to reach them again." + if (n > 0) "\n\n${Ui.count(n, "file")} still waiting will stay where they are." else "")
            .setPositiveButton("Sign out") { _, _ ->
                Cloud.stop()
                Cloud.clear(this)
                work({ Cloud.save(applicationContext, Backend.cloud(applicationContext, "POST", "/logout")); Cloud.forget(applicationContext) }) { forget() }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun deleteAccount() {
        if (Cloud.running) return toast("Pause the move first")
        password("Delete your cloud account?", "All ${Ui.count(Cloud.count(this), "file")} in the cloud (${Ui.size(Cloud.used(this))}) are deleted for good. Files you moved there are no longer on this phone, so bring back first what you want to keep. This cannot be undone.", "Delete everything") { b ->
            work({ Cloud.clear(applicationContext); Cloud.save(applicationContext, Backend.cloud(applicationContext, "POST", "/account/delete", b)); Cloud.forget(applicationContext) }) { forget(); toast("Your cloud account and its files are deleted") }
        }
    }

    private fun forget() {
        round++ // an answer that is still on its way is for the old login
        reading = false
        all = emptyList()
        next = null
        picked.clear()
        kind = ALL
        kinds.choose(ALL)
        list.show(emptyList(), "")
        ticks()
        show()
    }

    // ---------------------------------------------------------------- files

    private class Row(val root: LinearLayout, val pic: ImageView, val icon: ImageView, val name: TextView, val sub: TextView, val check: CheckDot)

    private lateinit var files: View
    private lateinit var list: CardList<CloudStored, Row>
    private lateinit var who: TextView
    private lateinit var total: Kit.Total
    private lateinit var bar: SplitBar
    private lateinit var sizes: TextView
    private lateinit var kinds: Seg
    private lateinit var job: LinearLayout
    private lateinit var jobText: TextView
    private lateinit var jobBar: ProgressBar
    private lateinit var jobGo: TextView
    private lateinit var jobDrop: TextView
    private lateinit var pills: PillBar
    private val picked = HashSet<String>()
    /** Everything in this storage, as far as it has been read; the list shows one [kind] of it. */
    private var all: List<CloudStored> = emptyList()
    private var kind = ALL
    private var next: String? = null
    private var reading = false
    /** Counts the readings: an answer for an older one is not shown. */
    private var round = 0
    /** Cloud.mark from before the first page was read. */
    private var since = 0

    private fun line(color: Int) = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progressTintList = ColorStateList.valueOf(color); progressBackgroundTintList = ColorStateList.valueOf(Ui.FREE) }

    private fun buildFiles() {
        val head = kit.column()
        who = kit.text("", 13f, Ui.MUTED).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        head.addView(who, kit.lp(l = 4, r = 4, b = 2))
        total = kit.total()
        head.addView(total.root)
        bar = SplitBar(this)
        head.addView(bar, kit.lp(MATCH, dp(12), l = 4, r = 4, b = 8))
        sizes = kit.text("", 13f, Ui.MUTED)
        head.addView(sizes, kit.lp(l = 4, r = 4, b = 14))
        job = kit.card(head)
        jobText = kit.text("", 14f)
        jobBar = line(Ui.GOOD)
        jobGo = kit.pill("Pause") { if (Cloud.running) Cloud.stop() else Cloud.goOn(this); showProgress() }
        jobDrop = kit.link("Keep the rest on the phone") { Cloud.clear(this); showProgress() }
        job.addView(jobText)
        job.addView(jobBar, kit.lp(MATCH, dp(8), t = 10))
        val r = kit.across()
        r.addView(jobGo)
        r.addView(jobDrop, kit.lp(WRAP, WRAP, l = 8))
        job.addView(r, kit.lp(t = 10))
        kinds = Seg(this, KINDS) { i -> kind = i; picked.clear(); fill(); ticks() }
        kinds.choose(ALL)
        head.addView(kinds, kit.lp(b = 4))
        list = CardList(kit, ::make, ::bind)
        list.header(head)
        list.start()
        list.show(emptyList(), "Reading…")
        pills = PillBar(kit)
        files = FrameLayout(this).apply {
            addView(list.view, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(pills.view, FrameLayout.LayoutParams(MATCH, WRAP, android.view.Gravity.BOTTOM))
        }
    }

    private fun head() {
        val used = Cloud.used(this)
        val quota = Cloud.quota(this)
        total.big.text = Ui.size(used)
        who.text = "Your own storage · ${Cloud.email(this) ?: ""}"
        total.small.text = "of ${Ui.size(quota)} · ${Ui.count(Cloud.count(this), "file")}"
        val by = all.groupBy(::kindOf).mapValues { l -> l.value.sumOf { it.size } }
        val parts = COLORS.mapIndexed { i, c -> c to (by[i + 1] ?: 0L) }
        val known = parts.sumOf { it.second }
        // Grey: used, but not read yet; then what is free.
        bar.set(parts.sortedByDescending { it.second } + listOf(Ui.MUTED to maxOf(0, used - known), Ui.FREE to maxOf(0, quota - maxOf(used, known))))
        sizes.text = (1..4).filter { by.containsKey(it) }.joinToString(" · ") { "${KINDS[it]} ${Ui.size(by.getValue(it))}" }
        sizes.visibility = if (sizes.text.isEmpty()) View.GONE else View.VISIBLE
        kinds.visibility = if (by.size > 1 || kind != ALL) View.VISIBLE else View.GONE
    }

    private fun kindOf(f: CloudStored) = when {
        f.kind in Audio.KINDS || f.name.substringAfterLast('.', "").lowercase() in AUDIO -> 3
        Thumbs.isImage(f.name) -> 1
        Thumbs.isVideo(f.name) -> 2
        else -> 4
    }

    /** The files of the chosen kind. */
    private fun fill() = list.show(
        if (kind == ALL) all else all.filter { kindOf(it) == kind },
        if (next != null || reading) "Reading…" else if (all.isEmpty()) "Nothing in your cloud yet. Tap the cloud next to a photo, video or file, or tick some on any page." else "No ${KINDS[kind].lowercase()} here",
    )

    private fun showProgress() {
        if (asked != "files") return
        val p = Cloud.now
        val left = Cloud.left(this)
        val running = Cloud.running
        if (!running) Cloud.news() // it is on this page already
        job.visibility = if (running || left > 0 || Cloud.note != null) View.VISIBLE else View.GONE
        jobText.text = when {
            p != null -> "${p.doing.text} ${kit.fmt(p.at)} of ${kit.fmt(p.of)} · ${p.percent}%\n${p.name}"
            running -> "Starting…"
            else -> Cloud.note ?: "${Ui.count(left, "file")} waiting"
        }
        jobBar.visibility = if (running) View.VISIBLE else View.GONE
        jobBar.progress = p?.percent ?: 0
        jobGo.text = if (running) "Pause" else "Go on"
        jobGo.visibility = if (running || left > 0) View.VISIBLE else View.GONE
        jobDrop.visibility = if (!running && left > 0) View.VISIBLE else View.GONE
    }

    /** Reads the list from the start. */
    private fun reload() {
        next = null
        round++
        reading = false
        more(first = true)
    }

    private fun more(first: Boolean = false) {
        if (reading || Cloud.email(this) == null) return
        reading = true
        val mine = round
        val from = next
        Thread {
            val r = try {
                if (first) since = Cloud.mark(applicationContext)
                if (first) Cloud.save(applicationContext, Backend.cloud(applicationContext, "GET", ""))
                Cloud.list(applicationContext, from)
            } catch (e: Exception) { CleanLog.add("CLOUD list: ${e.javaClass.simpleName} ${e.message}"); null }
            runOnUiThread {
                if (isDestroyed || mine != round) return@runOnUiThread
                reading = false
                if (r == null) { next = null; if (all.isEmpty()) list.show(emptyList(), "The list could not be read. Go back and open this page again."); return@runOnUiThread show() }
                next = r.second
                all = if (first) r.first else (all + r.first).distinctBy { it.id }
                if (next == null) picked.retainAll(all.mapTo(HashSet()) { it.id })
                fill()
                show()
                ticks()
                val l = all
                if (next != null) more() else pool.execute { try { Cloud.learn(applicationContext, l, since) } catch (e: Exception) { CleanLog.add("CLOUD: ${e.javaClass.simpleName}: ${e.message}") } }
            }
        }.start()
    }

    private fun make(card: LinearLayout): Row {
        val r = kit.rowView(FrameLayout(this), "", "")
        val lead = r.root.getChildAt(0) as FrameLayout
        lead.background = Ui.shape(this, Ui.SOFT, 10)
        lead.clipToOutline = true
        lead.layoutParams = lead.layoutParams.apply { width = dp(44); height = dp(44) }
        val ic = kit.icon(R.drawable.ic_doc, Ui.ACCENT)
        val pic = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        lead.addView(ic)
        lead.addView(pic, FrameLayout.LayoutParams(MATCH, MATCH))
        with(kit) { r.sub.oneLine() }
        val check = CheckDot(this)
        r.root.addView(kit.hit(check), 0)
        kit.ripple(r.root)
        card.addView(r.root)
        return Row(r.root, pic, ic, r.title, r.sub, check)
    }

    private fun bind(h: Row, f: CloudStored) {
        h.name.text = f.name
        h.sub.text = kit.lead(Ui.size(f.size), if (f.taken > 0) kit.day(f.taken) else null, f.path.substringBeforeLast('/', "").substringAfterLast('/'))
        val k = kindOf(f)
        h.icon.setImageResource(listOf(R.drawable.ic_photo, R.drawable.ic_video, R.drawable.ic_audio, R.drawable.ic_doc)[k - 1])
        h.icon.setColorFilter(COLORS[k - 1])
        Cloud.into(this, h.pic, f)
        h.check.checked = f.id in picked
        fun pick() { h.check.pop = true; if (!picked.remove(f.id)) picked.add(f.id); h.check.checked = f.id in picked; ticks() }
        val tick = h.check.parent as View
        tick.contentDescription = "Select ${f.name}"
        tick.setOnClickListener { pick() }
        h.root.contentDescription = "${f.name}, ${Ui.size(f.size)}"
        h.root.setOnLongClickListener { pick(); true }
        h.root.setOnClickListener { list.items.let { l -> ViewerActivity.openCloud(this, l, l.indexOf(f)) } }
    }

    private fun chosen() = all.filter { it.id in picked }

    private fun ticks() {
        val l = chosen()
        pills.show(if (l.isEmpty()) emptyList() else listOf(
            Pill("To phone · ${kit.fmt(l.size)}", R.drawable.ic_phone) { bringBack(chosen()) },
            Pill("Delete · ${kit.fmt(l.size)}", R.drawable.ic_trash, red = true) { remove(chosen()) },
        ))
        kit.room(files, l.isNotEmpty())
    }

    private fun bringBack(l: List<CloudStored>) = Cloud.restore(this, l, ::toast) {
        picked.clear()
        list.notifyDataSetChanged()
        ticks()
        showProgress()
        list.view.setSelection(0)
    }

    private fun remove(l: List<CloudStored>) {
        if (l.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Delete ${Ui.count(l.size, "file")} from the cloud?")
            .setMessage("${Ui.size(l.sumOf { it.size })} will be deleted for good. ${if (l.size == 1) "If it is not on the phone too, there" else "For those that are not on the phone too, there"} is no other copy. This cannot be undone.")
            .setPositiveButton("Delete forever") { _, _ ->
                work({ Cloud.delete(applicationContext, l) }, failed = ::reload) {
                    toast("${Ui.count(l.size, "file")} deleted from the cloud")
                    reload()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private companion object {
        val AUDIO = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "amr", "awb", "flac", "3gpp", "mid")
        const val ALL = 0
        val KINDS = listOf("All", "Photos", "Videos", "Audio", "Files")
        val COLORS = listOf(Ui.PHOTOS, Ui.VIDEOS, Ui.AUDIO, Ui.DOCS)
    }
}
