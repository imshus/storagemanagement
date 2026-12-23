package com.sift.clean

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Home from the design: the Phone and WhatsApp wheels, Auto cleanup, Schedule. Below them "More"
 * keeps what the design has no place for: the AI scans, the lists by kind and the WhatsApp names.
 */
class HomeTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Swift"

    private inner class Wheel(val name: String, val keys: List<String>, val note: (Stock.Snapshot) -> String) {
        val card = column().apply { background = Ui.shape(ctx, Ui.CARD, 22); setPadding(dp(16), dp(20), dp(16), dp(14)); shadow(this) }
        val ring = WheelView(ctx)
        val legend = column()
        private var s: Stock.Snapshot? = null

        init {
            card.addView(text(name, 16f, weight = 700), lp(l = 4, b = 16))
            card.addView(ring, LinearLayout.LayoutParams(dp(236), dp(236)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14) })
            card.addView(legend)
            ring.onPicked = { labels() }
        }

        fun show(s: Stock.Snapshot) {
            this.s = s
            val phone = keys == Stock.PHONE_KEYS
            ring.set(
                keys.map { WheelView.Part(it, Stock.NAMES[it] ?: it, Stock.color(it), s.size(it)) },
                if (phone) s.total else s.waTotal, if (phone) s.used else s.waTotal, note(s),
            )
            labels()
        }

        private fun labels() {
            val s = s ?: return
            legend.removeAllViews()
            keys.filter { it != Stock.TRASH || s.size(it) > 0 }.chunked(3).forEachIndexed { i, part ->
                val r = LinearLayout(ctx)
                for (c in 0 until 3) {
                    val k = part.getOrNull(c)
                    r.addView(if (k == null) View(ctx) else label(s, k), lp(0, WRAP, 1f, l = if (c > 0) 6 else 0))
                }
                legend.addView(r, lp(t = if (i > 0) 6 else 0))
            }
        }

        private fun label(s: Stock.Snapshot, k: String): View {
            val on = ring.picked == k
            val v = column().apply {
                background = Ui.shape(ctx, if (on) Ui.SOFT else 0, 14, if (on) Ui.tint(Ui.ACCENT, 0x38) else null)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener { if (k == Stock.FREE) ring.pick(k) else host.openKind(k) }
            }
            ripple(v)
            val top = across()
            top.addView(View(ctx).apply { background = Ui.shape(ctx, if (k == Stock.FREE) Ui.MUTED else Stock.color(k), 3) }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(6) })
            top.addView(text(Stock.NAMES[k] ?: k, 11f, Ui.MUTED).oneLine())
            v.addView(top)
            v.addView(text(Ui.size(s.size(k)), 13f, weight = 700).apply { fontFeatureSettings = "tnum" }, lp(WRAP, WRAP, t = 2))
            return v
        }
    }

    private val body = column()
    override val view = page(body)
    private val phone = Wheel("Phone storage", Stock.PHONE_KEYS) { "used of ${Ui.size(it.total).replace(".0 ", " ")}" }
    private val wa = Wheel("WhatsApp storage", Stock.WA_KEYS) { "used by WhatsApp" }
    private val access = column()
    private val pager = PagerView(ctx)
    private val which = Seg(ctx, listOf("Phone", "WhatsApp")) { pager.go(it) }
    private val dots = across().apply { gravity = Gravity.CENTER }
    private val cats: LinearLayout
    private val seg: Seg
    private val onOff = Toggle(ctx)
    private val custom: LinearLayout
    private val customBox: LinearLayout
    private val next = text("", 13f, Ui.INK, 700)
    private val at: Calendar = Calendar.getInstance()
    private val date: TextView
    private val clock: TextView
    private val days: EditText
    private val more: LinearLayout
    private var photoScan: Row? = null
    private var docScan: Row? = null

    init {
        body.addView(access)
        body.addView(which, lp(b = 12))
        // Room for the cards' soft shadow while pages move sideways.
        pager.addView(FrameLayout(ctx).apply { setPadding(dp(2), 0, dp(2), dp(6)); clipToPadding = false; addView(phone.card) })
        pager.addView(FrameLayout(ctx).apply { setPadding(dp(2), 0, dp(2), dp(6)); clipToPadding = false; addView(wa.card) })
        pager.onPage = { pageChanged() }
        body.addView(pager, lp())
        body.addView(dots, lp(t = 4))

        head(body, "Auto cleanup", pill("+ Auto") { host.sheets.addRule(pager.page) })
        cats = list(body)

        onOff.contentDescription = "Scheduled cleanup"
        onOff.onChange = { on -> schedule(if (on) Scheduler.Freq.DAILY else Scheduler.Freq.OFF) }
        head(body, "Schedule", onOff)
        seg = Seg(ctx, FREQS.map { it.second }) { schedule(FREQS[it].first) }
        body.addView(seg, lp())
        at.timeInMillis = Scheduler.nextNight()
        date = input().apply { setOnClickListener { pickDate() } }
        clock = input().apply { setOnClickListener { pickTime() } }
        days = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("3")
            style(this)
            contentDescription = "Repeat every how many days"
        }
        val holder = column()
        custom = card(holder)
        form("Date", date)
        form("Time", clock)
        form("Repeat every (days)", days)
        custom.addView(button("Save", Style.PRIMARY) { saveCustom() }, lp(t = 12))
        holder.visibility = View.GONE
        body.addView(holder, lp(t = 10))
        customBox = holder
        val run = across()
        run.addView(icon(R.drawable.ic_clock, Ui.MUTED), LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
        run.addView(text("Next run ", 13f, Ui.MUTED))
        run.addView(next)
        body.addView(run, lp(l = 4, t = 12, r = 4))

        head(body, "More")
        more = list(body)

        Stock.last(ctx)?.let { phone.show(it); wa.show(it) }
        showCustom()
        pageChanged()
    }

    val page: Int get() = pager.page
    fun openPage(i: Int, smooth: Boolean = true) = pager.go(i, smooth)

    override fun shown() { showAccess(); showSchedule() }

    override fun update() {
        host.snap?.let { phone.show(it); wa.show(it) }
        showAccess()
        showSchedule()
        showCats()
        showMore()
    }

    private fun pageChanged() {
        which.choose(pager.page)
        dots.removeAllViews()
        for (i in 0..1) {
            val on = i == pager.page
            val hit = FrameLayout(ctx).apply {
                contentDescription = if (i == 0) "Phone storage" else "WhatsApp storage"
                isSelected = on
                setOnClickListener { pager.go(i) }
                addView(View(ctx).apply { background = Ui.shape(ctx, if (on) Ui.ACCENT else Ui.CHECK_OFF, 4) }, FrameLayout.LayoutParams(dp(if (on) 22 else 8), dp(8), Gravity.CENTER))
            }
            dots.addView(hit, LinearLayout.LayoutParams(dp(if (on) 28 else 14), dp(24)))
        }
        showCats()
        showMore()
        host.dockChanged()
    }

    /** Only while a permission is missing: without it the wheels would be empty. */
    private fun showAccess() {
        access.removeAllViews()
        if (host.allFiles() && host.galleryOk()) return
        val c = card(access)
        val files = host.allFiles()
        c.addView(text(if (files) "One more step: photos" else "Allow access to see your storage", 15f, weight = 700))
        c.addView(
            text(if (files) "Step 2 of 2: Android asks for photos separately. Tap Allow, then Allow again." else "Step 1 of 2: tap Allow, then turn on All files access for Swift.", 13f, Ui.MUTED),
            lp(t = 2, b = 12),
        )
        c.addView(button("Allow", Style.PRIMARY) { if (!host.allFiles()) host.requestAllFiles() else host.requestRuntimePerms() })
    }

    // --------------------------------------------------------- auto cleanup

    private fun catRow(icon: Int, color: Int, name: String, info: String, on: Boolean, extra: View? = null, open: (() -> Unit)? = null, change: (Boolean) -> Unit) {
        val t = Toggle(ctx).apply { checked = on; contentDescription = name; onChange = change }
        row(cats, badge(icon, color), name, info, listOfNotNull(extra, t), open)
    }

    fun showCats() {
        cats.removeAllViews()
        val s = host.snap
        if (pager.page == 0) {
            val on = Rules.load(ctx).map { it.category }.toSet()
            val min = ServerSync.minConfPct(ctx) / 100.0
            for (k in KIND_ORDER) {
                val name = Rules.TRASHABLE[k] ?: continue
                val hit = s?.catalog?.filter { it.wouldClean(k, min) }.orEmpty()
                val all = if (k == Rules.SCREENSHOT) s?.catalog?.count { it.group == k } ?: 0 else hit.size
                val info = when {
                    s == null -> "…"
                    all > hit.size -> "${Ui.count(all, "photo")} · ${fmt(hit.size)} can go · ${Ui.size(hit.sumOf { it.size })}"
                    else -> "${Ui.count(all, "photo")} · ${Ui.size(hit.sumOf { it.size })}"
                }
                catRow(Kinds.icon(k), Kinds.color(k), name, info, k in on, open = { host.openPhotos(k, if (k == Rules.SCREENSHOT) 0 else ServerSync.minConfPct(ctx)) }) { host.setKind(k, it) }
            }
        }
        for (r in Stock.rules(ctx).filter { it.page == pager.page }) {
            val go = s?.let { Stock.going(it, r.type, r.days) }
            val info = (if (r.days > 0) "older than ${r.days} days" else "any age") + (if (go == null) "" else " · ${Ui.count(go.size, "item")} · ${Ui.size(go.sumOf { it.size })}")
            val x = if (r.base) null else text("×", 20f, Ui.MUTED).apply {
                contentDescription = "Remove rule"
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(40))
                setOnClickListener {
                    Stock.saveRules(ctx, AutoRules.remove(Stock.rules(ctx), r))
                    CleanLog.add("auto rule removed: ${r.type} > ${r.days} days")
                    showCats()
                    host.replan()
                }
            }
            val name = AutoRules.NAMES[r.type] ?: r.type
            catRow(Stock.icon(r.type), if (r.base) Ui.GOOD else Ui.ACCENT, if (r.base) "WhatsApp ${name.lowercase(Locale.ROOT)}" else name, info, r.on, x, { host.openKind(r.type) }) { on ->
                Stock.saveRules(ctx, AutoRules.set(Stock.rules(ctx), r, on))
                CleanLog.add("auto rule ${if (on) "on" else "off"}: ${r.type} > ${r.days} days")
                host.replan()
                if (on && Scheduler.freq(ctx) == Scheduler.Freq.OFF) host.toast("Switch on Schedule below, so it can run")
            }
        }
    }

    // ------------------------------------------------------------- schedule

    fun showSchedule() {
        if (customBox.visibility == View.VISIBLE) return // a date is being chosen: leave the form alone
        val f = Scheduler.freq(ctx)
        val next = prefs().getLong("next_at", 0L)
        val live = f != Scheduler.Freq.OFF && next > 0
        onOff.checked = live
        seg.choose(if (live) FREQS.indexOfFirst { it.first == f } else -1)
        this.next.text = if (live && next > System.currentTimeMillis()) time(next) else if (live) "soon" else "off"
    }

    private fun schedule(f: Scheduler.Freq) {
        if (f == Scheduler.Freq.CUSTOM) {
            customBox.visibility = View.VISIBLE
            customBox.post { view.smoothScrollBy(0, maxOf(0, bottomOf(customBox) - view.height)) }
            return
        }
        customBox.visibility = View.GONE
        // The first run is after the chosen number of days, at 2:00 AM.
        val first = Scheduler.nextNight() + maxOf(0, f.days - 1) * 24L * 3600 * 1000
        Scheduler.plan(ctx, f, first)
        saved(f)
    }

    private fun bottomOf(v: View): Int {
        val a = IntArray(2)
        val b = IntArray(2)
        v.getLocationInWindow(a)
        view.getLocationInWindow(b)
        return a[1] - b[1] + v.height + dp(12)
    }

    private fun saveCustom() {
        val every = (days.text.toString().toIntOrNull() ?: 0).coerceIn(0, 365)
        if (at.timeInMillis <= System.currentTimeMillis()) { next.text = "Pick a future time"; return }
        Scheduler.plan(ctx, Scheduler.Freq.CUSTOM, at.timeInMillis, every)
        customBox.visibility = View.GONE
        host.hideKeyboard()
        saved(Scheduler.Freq.CUSTOM)
    }

    private fun saved(f: Scheduler.Freq) {
        CleanLog.add("schedule: ${f.name}")
        showSchedule()
        Feed.add(ctx, "clock", if (f == Scheduler.Freq.OFF) "Schedule switched off" else "Schedule changed", if (f == Scheduler.Freq.OFF) "Nothing is cleaned automatically" else "Next run ${next.text}")
        if (f != Scheduler.Freq.OFF && !Scheduler.canExact(ctx)) host.toast("For the exact time, allow Exact alarms in Settings")
        ServerSync.pushSettings(ctx)
    }

    private fun pickDate() = DatePickerDialog(ctx, { _, y, m, d -> at.set(y, m, d); showCustom() }, at.get(Calendar.YEAR), at.get(Calendar.MONTH), at.get(Calendar.DAY_OF_MONTH)).apply {
        datePicker.minDate = System.currentTimeMillis() - 1000
    }.show()

    private fun pickTime() = TimePickerDialog(ctx, { _, h, m ->
        at.set(Calendar.HOUR_OF_DAY, h)
        at.set(Calendar.MINUTE, m)
        at.set(Calendar.SECOND, 0)
        showCustom()
    }, at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE), false).show()

    private fun showCustom() {
        date.text = SimpleDateFormat("EEE, d MMM yyyy", Locale.US).format(at.time)
        clock.text = SimpleDateFormat("h:mm a", Locale.US).format(at.time)
    }

    private fun style(v: TextView) {
        v.textSize = 13f
        v.setTextColor(Ui.INK)
        v.background = Ui.shape(ctx, Ui.CARD, 10, Ui.LINE)
        v.setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    private fun input() = text("", 13f).also { style(it) }

    private fun form(label: String, v: View) {
        val r = across().apply { setPadding(dp(4), dp(9), dp(4), dp(9)) }
        r.addView(text(label, 14f), lp(0, WRAP, 1f))
        r.addView(v, lp(dp(160), WRAP))
        custom.addView(r)
        custom.addView(line(), LinearLayout.LayoutParams(MATCH, maxOf(1, dp(1))))
    }

    // ----------------------------------------------------------------- more

    private fun showMore() {
        more.removeAllViews()
        val s = host.snap
        if (pager.page == 0) {
            photoScan = row(more, badge(R.drawable.ic_scan, Ui.ACCENT, Ui.SOFT), "Scan photos with AI", "", listOf(pill("Scan") { host.scanPhotos() }))
            docScan = row(more, badge(R.drawable.ic_doc, Ui.ACCENT, Ui.SOFT), "Sort documents with AI", "", listOf(pill("Sort") { host.scanDocs() }))
            showScans()
            val cam = s?.catalog?.count { it.isCamera } ?: 0
            row(more, badge(R.drawable.ic_camera, Ui.GOOD), "Camera", if (s == null) "Never cleaned" else "${Ui.count(cam, "photo")} · never cleaned", listOf(arrow())) { host.openPhotos(Rules.CAMERA, 0) }
            row(more, badge(R.drawable.ic_photo, Ui.PHOTOS), "All photos", "By kind, with search in the text", listOf(arrow())) { host.openPhotos(null, 0) }
            row(more, badge(R.drawable.ic_audio, Ui.AUDIO), "Audio by kind", "Auto delete per kind", listOf(arrow())) { host.go(MainActivity.Page.AUDIO_KINDS) }
            row(more, badge(R.drawable.ic_doc, Ui.DOCS), "Documents by kind", "Auto delete per kind", listOf(arrow())) { host.go(MainActivity.Page.DOC_KINDS) }
        } else {
            val known = s?.wa.orEmpty().filter { it.known }
            for ((name, group) in listOf("Groups" to true, "People" to false)) {
                val l = known.filter { it.isGroup == group }
                val n = l.distinctBy { it.chat }.size
                val sub = if (n == 0) "No names yet" else "${if (group) Ui.count(n, "group") else "${fmt(n)} people"} · ${Ui.count(l.size, "file")} · auto delete per chat"
                row(more, badge(if (group) R.drawable.ic_people else R.drawable.ic_person, Ui.GOOD), name, sub, listOf(arrow())) { host.openWhatsApp(if (group) WhatsAppActivity.GROUPS else WhatsAppActivity.PEOPLE) }
            }
            row(more, badge(R.drawable.ic_key, Ui.ACCENT, Ui.SOFT), "Names from WhatsApp backup", if (WaBackup.hasKey(ctx)) "On: new backups are read automatically" else "Every chat, old files too. Set up once", listOf(arrow())) {
                ctx.startActivity(Intent(ctx, WaBackupActivity::class.java))
            }
            row(more, badge(R.drawable.ic_chat, Ui.ACCENT, Ui.SOFT), "Add names from a chat", "From a chat you export in WhatsApp", listOf(arrow())) {
                ctx.startActivity(Intent(ctx, ChatImportActivity::class.java))
            }
        }
    }

    /** The two scan rows: how far the AI has read, or what the running scan is doing. */
    fun showScans() {
        val s = host.snap
        fun set(r: Row?, running: Boolean, busy: String?, idle: String, label: String) {
            if (r == null) return
            r.sub.text = if (busy != null) (if (running) busy else "$busy · $idle") else idle
            r.sub.visibility = View.VISIBLE
            r.sub.maxLines = 2
            (r.root.getChildAt(r.root.childCount - 1) as TextView).apply { text = if (running) "Stop" else label; setTextColor(if (running) Ui.BAD else Ui.ACCENT) }
        }
        set(photoScan, Scans.photosRunning, Scans.photoText, if (s == null) "…" else "${fmt(s.labeled)} of ${Ui.count(s.galleryTotal, "photo")} read", "Scan")
        set(docScan, Scans.docsRunning, Scans.docText, if (s == null) "…" else "${fmt(s.docs.count { it.label != null })} of ${Ui.count(s.docs.size, "document")} sorted", "Sort")
    }

    // ----------------------------------------------------------------- dock

    override fun dock(): Dock? {
        if (pager.page != 0) return null
        val s = host.snap ?: return null
        val plan = host.plan ?: return null
        return when {
            plan.isNotEmpty() -> Dock("Review next cleanup · ${Ui.size(plan.sumOf { it.item.size })}") { host.sheets.review(plan) }
            s.labeled == 0 && host.galleryOk() -> if (Scans.photosRunning) Dock("Scanning photos…", enabled = false) else Dock("Scan photos with AI") { host.scanPhotos() }
            else -> Dock("Nothing to clean", enabled = false)
        }
    }

    companion object {
        private val FREQS = listOf(
            Scheduler.Freq.DAILY to "Daily", Scheduler.Freq.EVERY_3_DAYS to "3 days",
            Scheduler.Freq.WEEKLY to "Weekly", Scheduler.Freq.CUSTOM to "Custom",
        )
        /** Order of the design, then the kinds it does not show. */
        private val KIND_ORDER = listOf("wishes_greeting", "festival", "god_religious", Rules.SCREENSHOT, "meme_forward", "food", "nature", "other")
    }
}
