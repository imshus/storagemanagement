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
            // Only parts that have something in them; Free is always worth knowing.
            val used = keys.filter { s.size(it) > 0 || s.onCard(it) > 0 || it == Stock.FREE }
            if (used.isEmpty()) legend.addView(text("No WhatsApp files found on this phone", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }, lp(b = 8))
            used.chunked(3).forEachIndexed { i, part ->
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
            // Photos that are all on the memory card take no space of the phone, but they are there.
            val card = if (s.size(k) == 0L) s.onCard(k) else 0L
            v.addView(text(if (card > 0) "${Ui.size(card)} (SD)" else Ui.size(s.size(k)), 13f, weight = 700).apply { fontFeatureSettings = "tnum" }, lp(WRAP, WRAP, t = 2))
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
    private val changeTime = link("Change time") { pickRunTime() }
    private val lastRun = text("", 12f, Ui.MUTED)
    private val needs = column()
    /** Categories without files are hidden until this is tapped. */
    private var showEmpty = false
    private var photoScan: Row? = null
    private var cloudRow: Row? = null
    private var unreadRow: Row? = null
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
        body.addView(holder, lp(t = 10))
        customBox = holder
        val run = across()
        run.addView(icon(R.drawable.ic_clock, Ui.MUTED), LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
        run.addView(text("Next run ", 13f, Ui.MUTED))
        run.addView(next, lp(0, WRAP, 1f))
        run.addView(changeTime)
        body.addView(run, lp(l = 4, t = 4, r = 4))
        body.addView(lastRun, lp(l = 32, r = 4))
        body.addView(needs, lp(t = 10))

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

    // --------------------------------------------------------- auto cleanup

    private fun catRow(icon: Int, color: Int, name: String, info: String, on: Boolean, extra: View? = null, open: (() -> Unit)? = null, change: (Boolean) -> Unit) {
        val t = Toggle(ctx).apply { checked = on; contentDescription = name; onChange = change }
        row(cats, badge(icon, color), name, info, listOfNotNull(extra, t), open).title.apply { isSingleLine = false; maxLines = 2 }
    }

    /** The trash can of a category; none when there is nothing in it that can go. */
    private fun binFor(files: List<Stock.Item>, what: String, name: String): View? =
        if (files.all { it.camera || it.card }) null else bin("all in $name") { host.askMove(files, what, all = true, name = name) }

    fun showCats() {
        cats.removeAllViews()
        unreadRow = null
        val s = host.snap
        var hidden = 0
        if (s == null) return cats.addView(none("Reading your files…"))
        if (pager.page == 0) {
            val on = Rules.load(ctx).map { it.category }.toSet()
            val min = ServerSync.minConfPct(ctx) / 100.0
            // Photos the AI has still to read are in no category yet: said here, or the list looks empty.
            val wait = s.unread.filter { it.group == Engine.UNREAD }
            if (wait.isNotEmpty() || Scans.photosRunning) {
                unreadRow = row(cats, badge(R.drawable.ic_scan, Ui.ACCENT, Ui.SOFT), if (s.labeled == 0) "Sort your photos" else "Not sorted yet", "", listOf(pill("Scan") { host.scanPhotos() })) { host.openPhotos(Engine.UNREAD) }
            }
            val byKind = s.catalog.groupBy { it.group }
            for (k in KIND_ORDER) {
                val name = Rules.TRASHABLE[k] ?: continue
                val all = byKind[k].orEmpty()
                if (all.isEmpty() && !showEmpty) { hidden++; continue }
                val go = all.count { it.wouldClean(k, min) }
                val info = "${Ui.count(all.size, "photo")} · ${Ui.size(all.sumOf { it.size })}" + if (go < all.size) " · ${fmt(go)} can go" else ""
                catRow(Kinds.icon(k), Kinds.color(k), name, info, k in on, binFor(all.map { Stock.ofPhoto(it) }, "Photos", name), open = { host.openPhotos(k) }) { x ->
                    host.setKind(k, x)
                    if (x) host.needSchedule()
                }
            }
        }
        for (r in Stock.rules(ctx).filter { it.page == pager.page }) {
            // The rows that are always there, for a part of WhatsApp this phone has no files of.
            if (r.base && s.files[r.type].isNullOrEmpty() && !showEmpty) { hidden++; continue }
            val go = Stock.going(s, r)
            val info = (if (r.days > 0) "older than ${r.days} days" else "any age") + if (go.isEmpty()) " · nothing to clean now" else " · ${Ui.count(go.size, "item")} · ${Ui.size(go.sumOf { it.size })}"
            val x = if (r.base) binFor(s.files[r.type].orEmpty(), Stock.fullName(r.type), Stock.fullName(r.type)) else text("×", 20f, Ui.MUTED).apply {
                contentDescription = "Remove rule"
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(40))
                setOnClickListener {
                    Stock.saveRules(ctx, AutoRules.remove(Stock.rules(ctx), r))
                    CleanLog.add("auto rule removed: ${r.type}${if (r.group != null) " (one category)" else ""} > ${r.days} days")
                    showCats()
                    host.replan()
                }
            }
            val name = r.group?.let { "${Groups.nameOf(it)} (${Stock.inText(r.type)})" } ?: Stock.fullName(r.type)
            catRow(Stock.icon(r.type), if (r.base) Ui.GOOD else Ui.ACCENT, name, info, r.on, x, { if (r.group == null) host.openKind(r.type) else host.openGroup(r.type, r.group) }) { on ->
                fun save() {
                    Stock.saveRules(ctx, AutoRules.set(Stock.rules(ctx), r, on))
                    CleanLog.add("auto rule ${if (on) "on" else "off"}: ${r.type}${if (r.group != null) " (one category)" else ""} > ${r.days} days")
                    host.replan()
                    if (on) host.needSchedule()
                }
                if (on) host.docsAtNight(listOf(r.type), { save() }, { showCats() }) else save()
            }
        }
        if (cats.childCount == 0) cats.addView(none(if (host.allFiles()) "Nothing to clean here yet" else "Allow access first"))
        if (hidden > 0 || showEmpty) {
            cats.addView(line(), LinearLayout.LayoutParams(MATCH, maxOf(1, dp(1))))
            cats.addView(link(if (showEmpty) "Hide empty categories" else "Show ${Ui.count(hidden, "empty category", "empty categories")}") { showEmpty = !showEmpty; showCats() })
        }
        showScans()
    }

    // ------------------------------------------------------------- schedule

    fun showSchedule() {
        if (customBox.visibility == View.VISIBLE) return // a date is being chosen: leave the form alone
        val f = Scheduler.freq(ctx)
        val next = Scheduler.nextAt(ctx)
        val live = f != Scheduler.Freq.OFF && next > 0
        onOff.checked = live
        seg.choose(if (live) FREQS.indexOfFirst { it.first == f } else -1)
        this.next.text = if (Cleaner.running) "running now" else if (live && next > System.currentTimeMillis()) time(next) else if (live) "soon" else "off"
        changeTime.visibility = if (live && f != Scheduler.Freq.CUSTOM) View.VISIBLE else View.INVISIBLE
        val last = prefs().getLong("last_run_at", 0L)
        lastRun.visibility = if (last > 0) View.VISIBLE else View.GONE
        lastRun.text = "Last run ${time(last)} · ${prefs().getString("last_run", "")}"
        // Without these two, many phones run the clean late or not at all.
        needs.removeAllViews()
        if (!live || !host.allFiles() || Scheduler.canExact(ctx) && host.batteryOk()) return
        val l = list(needs)
        if (!host.batteryOk()) row(l, badge(R.drawable.ic_clock, Ui.AUDIO), "Let Swift run in the background", "The phone's battery saver can stop the schedule", listOf(pill("Allow") { host.requestBattery() })).sub.maxLines = 2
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
        more.removeAllViews()
        val s = host.snap
        if (pager.page == 0) {
            photoScan = row(more, badge(R.drawable.ic_scan, Ui.ACCENT, Ui.SOFT), "Scan photos with AI", "", listOf(pill("Scan") { host.scanPhotos() }))
            docScan = row(more, badge(R.drawable.ic_doc, Ui.ACCENT, Ui.SOFT), "Sort documents with AI", "", listOf(pill("Sort") { host.scanDocs() }))
            showScans()
            deleteRow(s)
            cloudRow = if (!Cloud.on(ctx)) null else row(more, badge(R.drawable.ic_cloud, Ui.ACCENT, Ui.SOFT), "Cloud", "", listOf(arrow())) { ctx.startActivity(Intent(ctx, CloudActivity::class.java)) }
            showCloud()
            val cam = s?.catalog?.count { it.isCamera } ?: 0
            if (s == null || cam > 0) row(more, badge(R.drawable.ic_camera, Ui.GOOD), "Camera", if (s == null) "Never cleaned" else "${Ui.count(cam, "photo")} · never cleaned", listOf(arrow())) { host.openPhotos(Rules.CAMERA) }
            row(more, badge(R.drawable.ic_photo, Ui.PHOTOS), "All photos", if (s == null) "By kind, with search in the text" else "${Ui.count(s.catalog.size, "photo")} · by kind, with search", listOf(arrow())) { host.openPhotos(null) }
            row(more, badge(R.drawable.ic_audio, Ui.AUDIO), "Audio by kind", "Auto delete per kind", listOf(arrow())) { host.go(MainActivity.Page.AUDIO_KINDS) }
            row(more, badge(R.drawable.ic_doc, Ui.DOCS), "Documents by kind", "Auto delete per kind", listOf(arrow())) { host.go(MainActivity.Page.DOC_KINDS) }
        } else {
            deleteRow(s)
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

    /** The Cloud row: how a move is going, or what is there. */
    fun showCloud() {
        if (pager.page == 0 && Cloud.on(ctx) != (cloudRow != null) && host.snap != null) return showMore()
        val r = cloudRow ?: return
        val left = Cloud.left(ctx)
        val p = Cloud.now
        r.sub.text = when {
            p != null -> "${if (p.back) "Bringing back" else "Moving"} ${fmt(p.at)} of ${fmt(p.of)} · ${p.percent}%"
            Cloud.email(ctx) == null -> "Move files off this phone. Sign in once"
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
        val wait = s?.unread.orEmpty().filter { it.group == Engine.UNREAD }
        set(unreadRow, Scans.photosRunning, Scans.photoText, "${Ui.count(wait.size, "photo")} · ${Ui.size(wait.sumOf { it.size })} · the AI has not read them", "Scan")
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
            Scans.photosRunning -> Dock("Scanning photos…", enabled = false)
            s.unread.any { it.group == Engine.UNREAD } && host.galleryOk() -> Dock("Scan photos with AI") { host.scanPhotos() }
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
