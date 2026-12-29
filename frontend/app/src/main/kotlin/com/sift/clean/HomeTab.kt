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
 * Home from the design: the Phone, WhatsApp and Google wheels and the first switches of auto delete. Below them
 * the schedule and "More" keep what the design has no place for: the AI scans, the lists by kind and the WhatsApp names.
 */
class HomeTab(private val host: MainActivity) : Kit(host), Tab {
    override val title = "Swift"

    private inner class Wheel(val name: String, val keys: List<String>, val note: (Stock.Snapshot) -> String) {
        val card = column().apply { background = Ui.shape(ctx, Ui.CARD, 18, Ui.LINE); setPadding(dp(16), dp(18), dp(16), dp(14)); shadow(this) }
        val ring = WheelView(ctx)
        val legend = column()
        private var s: Stock.Snapshot? = null

        init {
            card.contentDescription = name
            card.addView(ring, LinearLayout.LayoutParams(dp(WheelView.SIZE), dp(WheelView.SIZE)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(12); bottomMargin = dp(18) })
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
            // Only parts that have something in them; Free is always worth knowing.
            val used = keys.filter { s.size(it) > 0 || s.onCard(it) > 0 || it == Stock.FREE }
            legend(legend, used.map { k ->
                // Photos that are all on the memory card take no space of the phone, but they are there.
                val card = if (s.size(k) == 0L) s.onCard(k) else 0L
                Cell(Stock.NAMES[k] ?: k, if (k == Stock.FREE) Ui.MUTED else Stock.color(k), if (card > 0) "${Ui.size(card)} (SD)" else Ui.size(s.size(k)), ring.picked == k) { if (k == Stock.FREE) ring.pick(k) else host.openKind(k) }
            })
            if (used.isEmpty()) legend.addView(text("No WhatsApp files found on this phone", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }, lp(b = 8))
        }
    }

    private val body = column()
    override val view = page(body)
    private val phone = Wheel("Phone storage", Stock.PHONE_KEYS) { "used of ${Ui.size(it.total).replace(".0 ", " ")}" }
    private val wa = Wheel("WhatsApp storage", Stock.WA_KEYS) { "used by WhatsApp" }
    private val google = GoogleHome(host)
    /** What stands under the first two wheels; under the Google wheel stands its own list. */
    private val local = column()
    private val access = column()
    private val pager = PagerView(ctx)
    private val which = Seg(ctx, NAMES, strong = true) { pager.go(it) }
    /** The way to the chats, on the WhatsApp page. */
    private val chats = column()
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
    private val changeTime = link("Change time") { pickRunTime() }
    private val lastRun = text("", 12f, Ui.MUTED)
    private val needs = column()
    private val plan: Row
    /** How often and when; shown once the row of the schedule is tapped. */
    private val planBox = column()
    private var photoScan: Row? = null
    private var cloudRow: Row? = null
    private var docScan: Row? = null

    init {
        body.addView(access)
        body.addView(across().apply { addView(which, lp(0, WRAP, 1f)); addView(host.bell, LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(8) }) }, lp(t = 6, b = 12))
        // Room for the cards' soft shadow while pages move sideways.
        pager.addView(FrameLayout(ctx).apply { setPadding(dp(2), 0, dp(2), dp(6)); clipToPadding = false; addView(phone.card) })
        pager.addView(FrameLayout(ctx).apply { setPadding(dp(2), 0, dp(2), dp(6)); clipToPadding = false; addView(wa.card) })
        pager.addView(FrameLayout(ctx).apply { setPadding(dp(2), 0, dp(2), dp(6)); clipToPadding = false; addView(google.card) })
        pager.onPage = { pageChanged() }
        body.addView(pager, lp())
        body.addView(local)
        body.addView(google.below)

        row(list(chats), badge(R.drawable.ic_people, Ui.SKY), "Groups and people", null, listOf(arrow())) { host.openWhatsApp(WhatsAppActivity.GROUPS) }
        local.addView(chats, lp(t = 6))
        head(local, "Auto delete")
        val find = across().apply {
            background = Ui.shape(ctx, Ui.CARD, 16, Ui.LINE)
            setPadding(dp(14), 0, dp(14), 0)
            contentDescription = "Search auto delete"
            isFocusable = true
            addView(icon(R.drawable.ic_search, Ui.MUTED), LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(10) })
            addView(text("Search", 12.5f, Ui.MUTED), lp(0, WRAP, 1f))
            setOnClickListener { host.searchAuto() }
            Ui.press(this)
        }
        ripple(find)
        local.addView(find, lp(MATCH, dp(46), b = 12))
        cats = list(local)

        head(local, "Schedule")
        onOff.contentDescription = "Scheduled cleanup"
        onOff.onChange = { on -> schedule(if (on) Scheduler.Freq.DAILY else Scheduler.Freq.OFF) }
        plan = row(list(local), badge(R.drawable.ic_clock, Ui.ACCENT, Ui.SOFT), "Automatic cleanup", "", listOf(onOff)) {
            planBox.visibility = if (planBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            showSchedule()
        }
        plan.sub.maxLines = 2
        planBox.visibility = View.GONE
        local.addView(planBox, lp())
        seg = Seg(ctx, FREQS.map { it.second }) { schedule(FREQS[it].first) }
        planBox.addView(seg, lp())
        at.timeInMillis = Scheduler.firstRun(ctx, Scheduler.Freq.DAILY)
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
        planBox.addView(holder, lp(t = 10))
        customBox = holder
        val run = across()
        run.addView(icon(R.drawable.ic_clock, Ui.MUTED), LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
        run.addView(text("Next run ", 13f, Ui.MUTED))
        run.addView(next, lp(0, WRAP, 1f))
        run.addView(changeTime)
        planBox.addView(run, lp(l = 4, t = 4, r = 4))
        planBox.addView(lastRun, lp(l = 32, r = 4))
        local.addView(needs)

        head(local, "More")
        more = list(local)

        Stock.last(ctx)?.let { phone.show(it); wa.show(it) }
        showCustom()
        pageChanged()
    }

    val page: Int get() = pager.page
    fun openPage(i: Int, smooth: Boolean = true) = pager.go(i, smooth)

    override fun shown() { showAccess(); showSchedule(); showGoogle() }

    /** Something changed in the Google account. */
    fun googleChanged() = google.show()

    /** Reads the account when its page comes on screen; [Google] then tells about every change. */
    private fun showGoogle() {
        google.show()
        if (pager.page == GOOGLE) Google.load(ctx)
    }

    override fun update() {
        host.snap?.let { phone.show(it); wa.show(it) }
        showAccess()
        showSchedule()
        showAuto()
        showMore()
    }

    private fun pageChanged() {
        which.choose(pager.page)
        local.visibility = if (pager.page == GOOGLE) View.GONE else View.VISIBLE
        google.below.visibility = if (pager.page == GOOGLE) View.VISIBLE else View.GONE
        chats.visibility = if (pager.page == 1) View.VISIBLE else View.GONE
        if (pager.page == GOOGLE) { showGoogle(); google.draw(); return host.dockChanged() }
        (if (pager.page == 1) wa else phone).ring.draw()
        showAuto()
        showMore()
        host.dockChanged()
    }

    /** Only while a permission is missing: without it the wheels would be empty. */
    private fun showAccess() {
        access.removeAllViews()
        if (host.allFiles() && host.galleryOk()) {
            val missing = host.snap?.failed.orEmpty()
            if (missing.isEmpty()) return
            val c = card(access)
            c.addView(text("Could not read: ${missing.joinToString()}", 15f, weight = 700))
            c.addView(text("The phone's file list did not answer, so these numbers are missing here.", 13f, Ui.MUTED), lp(t = 2, b = 12))
            c.addView(button("Try again", Style.PRIMARY) { access.removeAllViews(); host.refresh() })
            return
        }
        val c = card(access)
        c.addView(text("Allow access to see your storage", 15f, weight = 700))
        c.addView(text("Tap Allow, then turn on All files access for Swift. It covers photos, videos and audio.", 13f, Ui.MUTED), lp(t = 2, b = 12))
        c.addView(button("Allow", Style.PRIMARY) { if (!host.allFiles()) host.requestAllFiles() else host.requestRuntimePerms() })
    }

    // ---------------------------------------------------------- auto delete

    /** The switches may have changed: works them out again and then shows them. */
    fun showCats() = host.readAuto()

    /** The first switches for this wheel: those that are on, then what takes the most space. */
    fun showAuto() {
        if (pager.page == GOOGLE) return
        cats.removeAllViews()
        val l = host.autoList(pager.page)
        if (l == null) return cats.addView(none(if (host.allFiles()) "Reading your files…" else "Allow access first"))
        for (e in l.take(FIRST)) {
            val t = Toggle(ctx)
            host.auto.listen(t, e)
            val b = badge(R.drawable.ic_doc, e.color)
            val letter = text("", 13f, weight = 700).apply { gravity = Gravity.CENTER }
            b.addView(letter, FrameLayout.LayoutParams(MATCH, MATCH))
            host.auto.mark(b, letter, e)
            row(cats, b, e.name, null, listOf(t), e.open)
        }
        if (l.isEmpty()) cats.addView(none(if (host.allFiles()) "Nothing to clean here yet" else "Allow access first"))
        if (cats.childCount > 0) cats.addView(line(), LinearLayout.LayoutParams(MATCH, maxOf(1, dp(1))))
        cats.addView(link(if (l.size > FIRST) "Show all ${fmt(l.size)}" else "Open auto delete") { host.go(MainActivity.Page.AUTO) }.apply { gravity = Gravity.CENTER; minimumHeight = dp(50) }, lp())
    }

    // ------------------------------------------------------------- schedule

    fun showSchedule() {
        if (customBox.visibility == View.VISIBLE && planBox.visibility == View.VISIBLE) return // a date is being chosen: leave the form alone
        val f = Scheduler.freq(ctx)
        val next = Scheduler.nextAt(ctx)
        val live = f != Scheduler.Freq.OFF && next > 0
        onOff.checked = live
        seg.choose(if (live) FREQS.indexOfFirst { it.first == f } else -1)
        this.next.text = if (Cleaner.running) "running now" else if (live && next > System.currentTimeMillis()) time(next) else if (live) "soon" else "off"
        changeTime.visibility = if (live && f != Scheduler.Freq.CUSTOM) View.VISIBLE else View.INVISIBLE
        val last = prefs().getLong("last_run_at", 0L)
        plan.sub.text = if (Cleaner.running) "Running now" else if (!live) "Off. Tap to choose how often" else "${FREQS.firstOrNull { it.first == f }?.second ?: "On"} · next run ${this.next.text}"
        lastRun.visibility = if (last > 0) View.VISIBLE else View.GONE
        lastRun.text = "Last run ${time(last)} · ${prefs().getString("last_run", "")}"
        // Without these two, many phones run the clean late or not at all.
        needs.removeAllViews()
        // Set when a run was missed or cut off: then the phone has stopped Swift, whatever it says about the battery.
        val stops = prefs().getBoolean("phone_stops", false)
        if (!live || !host.allFiles() || Scheduler.canExact(ctx) && host.batteryOk() && !stops) return
        val l = list(needs)
        if (!host.batteryOk()) row(l, badge(R.drawable.ic_clock, Ui.AUDIO), "Let Swift run in the background", "The phone's battery saver can stop the schedule", listOf(pill("Allow") { host.requestBattery() })).sub.maxLines = 2
        if (stops) row(l, badge(R.drawable.ic_clock, Ui.RED), "Your phone stopped a cleanup", "In App info, open Battery and allow background activity and auto launch", listOf(pill("Open") {
            prefs().edit().remove("phone_stops").apply() // back if it happens again
            host.appInfo()
        })).sub.maxLines = 3
        if (!Scheduler.canExact(ctx)) row(l, badge(R.drawable.ic_clock, Ui.AUDIO), "Run at the exact time", "Without it Android may start the clean later", listOf(pill("Allow") { host.requestExact() })).sub.maxLines = 2
    }

    /** The time of day for Daily, 3 days and Weekly. */
    private fun pickRunTime() {
        val m = Scheduler.minute(ctx)
        TimePickerDialog(ctx, { _, h, min ->
            val f = Scheduler.freq(ctx)
            if (f == Scheduler.Freq.OFF || f == Scheduler.Freq.CUSTOM) return@TimePickerDialog
            Scheduler.plan(ctx, f, Scheduler.firstRun(ctx, f, h * 60 + min))
            saved(f)
        }, m / 60, m % 60, false).show()
    }

    fun schedule(f: Scheduler.Freq) {
        if (f == Scheduler.Freq.CUSTOM) {
            planBox.visibility = View.VISIBLE
            customBox.visibility = View.VISIBLE
            customBox.post { view.smoothScrollBy(0, maxOf(0, bottomOf(customBox) - view.height)) }
            return
        }
        customBox.visibility = View.GONE
        // The first run is after the chosen number of days, at the chosen time (2:00 AM at first).
        Scheduler.plan(ctx, f)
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
        if (pager.page == GOOGLE) return
        more.removeAllViews()
        val s = host.snap
        if (pager.page == 0) {
            photoScan = row(more, badge(R.drawable.ic_scan, Ui.ACCENT, Ui.SOFT), "Scan photos with AI", "", listOf(pill("Scan") { host.scanPhotos() }))
            docScan = row(more, badge(R.drawable.ic_doc, Ui.ACCENT, Ui.SOFT), "Sort documents with AI", "", listOf(pill("Sort") { host.scanDocs() }))
            showScans()
            deleteRow(s)
            twinsRow()
            row(more, badge(R.drawable.ic_apps, Ui.VIOLET), "Apps", "Clear every cache with one tap, uninstall", listOf(arrow())) { host.go(MainActivity.Page.APPS) }
            cloudRow = if (!Cloud.on(ctx)) null else row(more, badge(R.drawable.ic_cloud, Ui.ACCENT, Ui.SOFT), "Cloud", "", listOf(arrow())) { ctx.startActivity(Intent(ctx, CloudActivity::class.java)) }
            showCloud()
            val cam = s?.catalog?.count { it.isCamera } ?: 0
            if (s == null || cam > 0) row(more, badge(R.drawable.ic_camera, Ui.GOOD), "Camera", if (s == null) "Only deleted by you" else "${Ui.count(cam, "photo")} · only deleted by you", listOf(arrow())) { host.openPhotos(Rules.CAMERA) }
            row(more, badge(R.drawable.ic_photo, Ui.PHOTOS), "All photos", if (s == null) "By kind, with search in the text" else "${Ui.count(s.catalog.size, "photo")} · by kind, with search", listOf(arrow())) { host.openPhotos(null) }
            row(more, badge(R.drawable.ic_audio, Ui.AUDIO), "Audio by kind", "Auto delete per kind", listOf(arrow())) { host.go(MainActivity.Page.AUDIO_KINDS) }
            row(more, badge(R.drawable.ic_doc, Ui.DOCS), "Documents by kind", "Auto delete per kind", listOf(arrow())) { host.go(MainActivity.Page.DOC_KINDS) }
        } else {
            deleteRow(s)
            twinsRow()
            row(more, badge(R.drawable.ic_key, Ui.ACCENT, Ui.SOFT), "Names from WhatsApp backup", if (WaBackup.hasKey(ctx)) "On: new backups are read automatically" else "Every chat, old files too. Set up once", listOf(arrow())) {
                ctx.startActivity(Intent(ctx, WaBackupActivity::class.java))
            }
            row(more, badge(R.drawable.ic_chat, Ui.ACCENT, Ui.SOFT), "Add names from a chat", "From a chat you export in WhatsApp", listOf(arrow())) {
                ctx.startActivity(Intent(ctx, ChatImportActivity::class.java))
            }
        }
    }

    /** The Cloud row: how a move is going, or what is there. */
    fun showCloud() {
        if (pager.page == 0 && Cloud.on(ctx) != (cloudRow != null) && host.snap != null) return showMore()
        val r = cloudRow ?: return
        val left = Cloud.left(ctx)
        val p = Cloud.now
        r.sub.text = when {
            p != null -> "${p.doing.text} ${fmt(p.at)} of ${fmt(p.of)} · ${p.percent}%"
            Cloud.email(ctx) == null -> "Your own storage. Sign in once"
            left > 0 -> "${Ui.count(left, "file")} waiting"
            else -> "${Ui.count(Cloud.count(ctx), "file")} · ${Ui.size(Cloud.used(ctx))} of ${Ui.size(Cloud.quota(ctx))}"
        }
        // Counts on while something is moving and this page is there.
        more.removeCallbacks(cloudTick)
        if (Cloud.running) more.postDelayed(cloudTick, 1000)
    }
    private val cloudTick = Runnable { if (more.isShown) showCloud() }

    private fun deleteRow(s: Stock.Snapshot?) {
        if (s == null) return
        row(more, badge(R.drawable.ic_trash, Ui.BAD), "Delete files", if (pager.page == 0) "All photos, videos, documents or everything at once" else "All WhatsApp photos, videos, voice notes or everything", listOf(arrow())) { host.sheets.deleteParts(pager.page) }
    }

    private var twins: Row? = null
    private fun twinsRow() { twins = row(more, badge(R.drawable.ic_copy, Ui.COPPER), "Duplicates", TwinScan.line(host.snap), listOf(arrow())) { host.go(MainActivity.Page.TWINS) } }
    /** How many copies there are, or how far the comparing is. */
    fun showTwins() { twins?.sub?.text = TwinScan.line(host.snap) }

    /** The scan rows: how far the AI has read, or what the running scan is doing. */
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

    override fun dock(): List<Pill> {
        if (pager.page != 0) return emptyList()
        val s = host.snap ?: return emptyList()
        val plan = host.plan ?: return emptyList()
        return when {
            plan.isNotEmpty() -> listOf(Pill("Review next cleanup · ${Ui.size(plan.sumOf { it.item.size })}", R.drawable.ic_sweep) { host.sheets.review(plan) })
            Scans.photosRunning -> emptyList()
            s.labeled == 0 && s.unread.any { it.group == Engine.UNREAD } && host.galleryOk() -> listOf(Pill("Scan photos with AI", R.drawable.ic_scan) { host.scanPhotos() })
            else -> emptyList()
        }
    }

    companion object {
        private val NAMES = listOf("Phone", "WhatsApp", "Google")
        private const val GOOGLE = 2
        private val FREQS = listOf(
            Scheduler.Freq.DAILY to "Daily", Scheduler.Freq.EVERY_3_DAYS to "3 days",
            Scheduler.Freq.WEEKLY to "Weekly", Scheduler.Freq.CUSTOM to "Custom",
        )
        /** So many switches of auto delete are shown here. */
        private const val FIRST = 4
    }
}
