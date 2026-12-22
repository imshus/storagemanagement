package com.sift.clean

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The app screen, built to the design in sift-clean/preview/index.html:
 * Home (what to clean and how often), Trash (last 7 days) and Settings (permissions, logs).
 */
class MainActivity : Activity() {

    private val PRIVACY_URL = "https://github.com/imshus/storagemanagement/blob/main/PRIVACY.md"
    private enum class Tab { HOME, AUDIO, TRASH, SETTINGS, DEV }
    private val calls = CallsTab(this)

    private var tab = Tab.HOME
    private lateinit var views: Map<Tab, View>
    private val navButtons = LinkedHashMap<Tab, TextView>()
    private lateinit var loading: View

    // Home
    private lateinit var heroSmall: TextView
    private lateinit var heroBig: TextView
    private lateinit var heroNext: TextView
    private lateinit var heroBtn: Button
    private val kindCounts = LinkedHashMap<String, TextView>()
    private lateinit var cameraCount: TextView
    private val kindToggles = LinkedHashMap<String, Toggle>()
    private val chips = LinkedHashMap<Scheduler.Freq, TextView>()
    private lateinit var customBox: LinearLayout
    private lateinit var customDate: TextView
    private lateinit var customTime: TextView
    private lateinit var customDays: EditText
    private val customAt: Calendar = Calendar.getInstance()
    private lateinit var scanText: TextView
    private lateinit var audioText: TextView
    private lateinit var scanPhotosBtn: Button
    private val audioCounts = LinkedHashMap<String, TextView>()
    private lateinit var audioList: LinearLayout
    private lateinit var docText: TextView
    private lateinit var scanDocsBtn: Button
    private lateinit var docList: LinearLayout
    private lateinit var waText: TextView
    private lateinit var waList: LinearLayout
    /** Chat name, number of files, group or not. */
    private var waChats: List<Triple<String, Int, Boolean>> = emptyList()

    // Trash
    private lateinit var trashGrid: LinearLayout
    private lateinit var trashTitle: TextView
    private val thumbPool = Executors.newFixedThreadPool(2)
    private val thumbCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    // Settings
    private class Perm(val state: TextView, val btn: TextView, val ok: () -> Boolean)
    private val perms = ArrayList<Perm>()
    private lateinit var confValue: TextView
    private lateinit var testToggle: Toggle
    private lateinit var logView: TextView

    // Data
    private var catalog: List<Engine.Pick> = emptyList()
    private var galleryTotal = 0
    private var loadedOnce = false
    @Volatile private var scanProgress: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CleanLog.init(this)
        val autoNow = Rules.setUpAuto(this)

        val frame = FrameLayout(this).apply { setBackgroundColor(Ui.BG); fitsSystemWindows = true }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        frame.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))

        column.addView(text("Sift", 22f, Ui.INK, bold = true).apply { setPadding(dp(20), dp(14), dp(20), dp(8)) })

        val content = FrameLayout(this)
        column.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        views = mapOf(
            Tab.HOME to buildHome(),
            Tab.AUDIO to calls.build(),
            Tab.TRASH to buildTrash(),
            Tab.SETTINGS to buildSettings(),
            Tab.DEV to buildDev(),
        )
        for (v in views.values) content.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))

        column.addView(View(this).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(MATCH, dp(1)))
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.WHITE) }
        for ((t, name) in listOf(Tab.HOME to "Home", Tab.AUDIO to "Audio", Tab.TRASH to "Trash", Tab.SETTINGS to "Settings")) {
            val b = text(name, 13f, Ui.MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(14))
                setOnClickListener { show(t) }
            }
            nav.addView(b, LinearLayout.LayoutParams(0, WRAP, 1f))
            navButtons[t] = b
        }
        column.addView(nav)

        loading = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#99FFFFFF"))
            isClickable = true
            visibility = View.GONE
            contentDescription = "Loading"
            addView(ProgressBar(this@MainActivity), FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        }
        frame.addView(loading, FrameLayout.LayoutParams(MATCH, MATCH))

        setContentView(frame)
        show(Tab.HOME)

        // Connect to the backend from frontend/.env on its own; no setup screen.
        // Phones registered before settings sync existed send theirs once.
        Thread {
            try {
                Backend.ensureConnected(this)
                val p = getSharedPreferences("clean", Context.MODE_PRIVATE)
                if (!p.getBoolean("settings_synced", false)) {
                    ServerSync.pullOrPushSettings(this)
                    p.edit().putBoolean("settings_synced", true).apply()
                }
                if (autoNow && !p.getBoolean("auto_declined", false)) {
                    // Settings from the server may be older than the automatic clean: set it again, then save it there.
                    p.edit().remove("auto_clean_set").apply()
                    Rules.setUpAuto(this)
                    ServerSync.pushSettings(this)
                }
                ServerSync.flush(this)
                runOnUiThread { showRules(); showSchedule() }
            } catch (e: Exception) {
                CleanLog.add("server not reachable yet (${e.javaClass.simpleName}: ${e.message}); will retry on scan")
            }
        }.start()
        if (autoNow) autoNotice()
    }

    /** Shown once: what the automatic clean does, with a way out. */
    private fun autoNotice() {
        AlertDialog.Builder(this)
            .setTitle("Automatic clean is on")
            .setMessage(
                "Sift moves these photos to the trash by itself:\n\n" +
                    Rules.AUTO.joinToString("\n") { "•  ${Rules.TRASHABLE[it]}" } +
                    "\n\nThey stay in the trash for 7 days, where you can restore them, and are then deleted for good. " +
                    "Camera photos, ID cards, documents and personal photos are never moved.",
            )
            .setPositiveButton("OK", null)
            .setNegativeButton("Turn off") { _, _ ->
                getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putBoolean("auto_declined", true).apply()
                Scheduler.plan(this, Scheduler.Freq.OFF)
                CleanLog.add("automatic clean turned off")
                showSchedule()
                ServerSync.pushSettings(this)
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshPerms()
        showSchedule()
        loadHome()
        showSavedAudio()
        // Back from the audio list after removing files: recount quietly.
        if (getSharedPreferences("clean", Context.MODE_PRIVATE).getString("audio_summary", null) != null &&
            (audioOk() || allFiles())
        ) scanAudio(open = false)
        showSavedDocs()
        docBusy(Docs.isRunning())
        // Back from the document list: recount quietly.
        if (getSharedPreferences("clean", Context.MODE_PRIVATE).getString("doc_summary", null) != null && allFiles() && !Docs.isRunning()) {
            Thread {
                val items = try { Docs.items(this, Docs.scan(this)) } catch (_: Exception) { null }
                if (items != null) runOnUiThread { showDocs(items) }
            }.start()
        }
        loadWhatsApp()
        if (tab == Tab.TRASH) loadTrash()
        if (tab == Tab.AUDIO) calls.load(force = true)
    }

    override fun onDestroy() {
        thumbPool.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Back from Logs goes to Settings")
    override fun onBackPressed() {
        when {
            tab == Tab.DEV -> show(Tab.SETTINGS)
            tab == Tab.AUDIO && calls.back() -> {}
            tab == Tab.AUDIO -> show(Tab.HOME)
            else -> super.onBackPressed()
        }
    }

    private fun show(t: Tab) {
        tab = t
        for ((k, v) in views) v.visibility = if (k == t) View.VISIBLE else View.GONE
        val navTab = if (t == Tab.DEV) Tab.SETTINGS else t
        for ((k, b) in navButtons) {
            val on = k == navTab
            b.setTextColor(if (on) Ui.ACCENT else Ui.MUTED)
            b.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        when (t) {
            Tab.TRASH -> loadTrash()
            Tab.SETTINGS -> refreshPerms()
            Tab.DEV -> loadLog()
            Tab.AUDIO -> calls.load()
            Tab.HOME -> {}
        }
    }

    // =================================================================== Home

    private fun buildHome(): View {
        val body = page()

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(this@MainActivity, Ui.ACCENT, 18)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        heroSmall = text("Ready to clean", 13f, Color.WHITE).apply { alpha = 0.85f }
        heroBig = text("…", 34f, Color.WHITE, bold = true).apply { setPadding(0, dp(2), 0, dp(2)) }
        heroNext = text("", 13f, Color.WHITE).apply { alpha = 0.85f }
        heroBtn = Button(this).apply {
            text = "Review before cleaning"
            isAllCaps = false
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.ACCENT)
            background = Ui.shape(this@MainActivity, Color.WHITE, 12)
            stateListAnimator = null
            setOnClickListener { heroAction() }
        }
        hero.addView(heroSmall)
        hero.addView(heroBig)
        hero.addView(heroNext)
        hero.addView(heroBtn, LinearLayout.LayoutParams(MATCH, dp(48)).apply { topMargin = dp(14) })
        body.addView(hero, cardParams())

        // Every photo kind with its own switch; Camera has none because it is always kept
        body.addView(h2("Photos (switch on = auto delete)"))
        val auto = listCard(body)
        body.addView(h2("Never deleted"))
        val keep = listCard(body)
        cameraCount = text("Never deleted", 12f, Ui.MUTED)
        listRow(keep, "Camera", cameraCount, text("Always kept", 13f, Ui.GOOD, bold = true)) { openPhotos(group = Rules.CAMERA) }
        for (cat in Rules.AUTO + (Rules.TRASHABLE.keys - Rules.AUTO.toSet())) {
            val name = Rules.TRASHABLE[cat] ?: continue
            val count = text("", 12f, Ui.MUTED)
            val toggle = Toggle(this).apply {
                contentDescription = name
                onChange = { saveRules() }
            }
            listRow(auto, name, count, toggle) { openPhotos(group = cat, minPct = if (cat == Rules.SCREENSHOT) 0 else confPct()) }
            kindCounts[cat] = count
            kindToggles[cat] = toggle
        }

        // How often
        body.addView(h2("How often"))
        val often = card(body)
        val flow = FlowLayout(this, dp(8))
        for ((f, name) in listOf(
            Scheduler.Freq.OFF to "Off",
            Scheduler.Freq.DAILY to "Daily",
            Scheduler.Freq.EVERY_3_DAYS to "Every 3 days",
            Scheduler.Freq.WEEKLY to "Weekly",
            Scheduler.Freq.CUSTOM to "Custom",
        )) {
            val c = text(name, 13f, Ui.INK).apply {
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { chipClicked(f) }
            }
            flow.addView(c)
            chips[f] = c
        }
        often.addView(flow)

        customBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        customAt.timeInMillis = Scheduler.nextNight()
        customDate = valueText().apply { setOnClickListener { pickDate() } }
        customTime = valueText().apply { setOnClickListener { pickTime() } }
        customDays = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("3")
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Ui.INK)
            background = Ui.shape(this@MainActivity, Color.WHITE, 8, Ui.LINE)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        formRow(customBox, "Date", customDate)
        formRow(customBox, "Time", customTime)
        formRow(customBox, "Repeat every (days)", customDays)
        customBox.addView(
            button("Save", primary = true) { saveCustom() },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) },
        )
        often.addView(customBox)
        showCustomValues()

        // Scan: photos with the AI, audio on the phone (no AI)
        body.addView(h2("Scan"))
        val scan = card(body)
        scanText = text("", 13f, Ui.MUTED).apply { setPadding(0, 0, 0, dp(4)) }
        scan.addView(scanText)
        audioText = text("", 13f, Ui.MUTED).apply { setPadding(0, 0, 0, dp(4)) }
        scan.addView(audioText)
        docText = text("", 13f, Ui.MUTED).apply { setPadding(0, 0, 0, dp(10)) }
        scan.addView(docText)
        val scans = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scanPhotosBtn = button(if (Sync.isRunning()) "Stop scan" else "Scan photos", primary = true) { syncNow() }
        if (Sync.isRunning()) scanPhotosBtn.background = Ui.shape(this, Ui.BAD, 12)
        scans.addView(scanPhotosBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(4) })
        scans.addView(button("Scan audio", primary = true) { scanAudio(open = false) }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(4) })
        scan.addView(scans)
        scanDocsBtn = button("Scan documents (AI)", primary = true) { scanDocs() }
        scan.addView(scanDocsBtn, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        docBusy(Docs.isRunning())
        val two = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        two.addView(button("All photos") { openPhotos() }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(4) })
        two.addView(button("Save as CSV") { runInBackground { Engine.exportCsv(this) } }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(4) })
        scan.addView(two)

        // Audio: one row per kind, most files on top
        body.addView(sectionHead("Audio (switch on = auto delete)", "home_audio_desc") { showSavedAudio() })
        audioList = listCard(body)
        renderAudioRows(emptyMap())

        // Documents: sorted by the AI from the words inside, one row per kind, most files on top
        body.addView(sectionHead("Documents (switch on = auto delete)", "home_doc_desc") { showSavedDocs() })
        docList = listCard(body)
        renderDocRows(emptyMap())

        // WhatsApp: which person or group sent each file (from WhatsApp notifications), most files on top
        body.addView(h2("WhatsApp"))
        waList = listCard(body)
        waText = text("", 12f, Ui.MUTED).apply { setPadding(0, dp(10), 0, dp(4)) }
        renderWaRows()

        showRules()
        return body.parent as View
    }

    private fun heroAction() {
        if (LabelStore.get(this).labelCount() == 0) syncNow() else openPhotos(rules = true)
    }

    /** Recounts the hero and the per-kind numbers from the catalog (fast, in memory). */
    private fun showCounts() {
        val rules = Rules.load(this)
        val labeled = catalog.count { it.labeled }
        if (!loadedOnce) return
        if (labeled == 0) {
            heroSmall.text = "Scan your photos first"
            heroBig.text = "0 photos"
            heroBtn.text = "Scan photos"
        } else {
            val ready = catalog.filter { it.matches(rules) != null }
            heroSmall.text = if (Rules.dryRun(this)) "Ready to clean (test mode: nothing is moved)" else "Ready to clean"
            heroBig.text = Ui.count(ready.size, "photo")
            heroBtn.text = "Review before cleaning"
        }
        val min = confPct() / 100.0
        for ((cat, tv) in kindCounts) {
            val n = catalog.count { it.wouldClean(cat, min) }
            // Every screenshot is listed; the ones with an ID, document or person in them stay when it is switched on.
            val all = if (cat == Rules.SCREENSHOT) catalog.count { it.group == cat } else n
            tv.text = Ui.count(all, "photo") + (if (all > n) "  •  $n can be cleaned" else "")
        }
        cameraCount.text = "${Ui.count(catalog.count { it.isCamera }, "photo")}  •  never deleted"
        val prog = scanProgress
        // Labeled photos that are still in the gallery (deleted photos keep their label on the phone).
        scanText.text = "${fmt(labeled)} of ${Ui.count(galleryTotal, "photo")} scanned by the AI" +
            (if (prog != null) "\n$prog" else "")
    }

    private fun loadHome() {
        if (!galleryOk()) {
            loadedOnce = true
            catalog = emptyList()
            showCounts()
            scanText.text = "Allow 'Notifications and gallery' in Settings first."
            return
        }
        if (!loadedOnce) loading.visibility = View.VISIBLE
        Thread {
            val (total, all) = try { Engine.catalog(this) } catch (e: Exception) { 0 to emptyList() }
            runOnUiThread {
                galleryTotal = total
                catalog = all
                loadedOnce = true
                loading.visibility = View.GONE
                showCounts()
            }
        }.start()
    }

    /** Puts the saved rules into the switches. */
    private fun showRules() {
        val on = Rules.load(this).map { it.category }.toSet()
        for ((cat, t) in kindToggles) t.checked = cat in on
        if (::confValue.isInitialized) {
            confValue.text = "${confPct()}%"
            testToggle.checked = Rules.dryRun(this)
        }
        showCounts()
    }

    private fun confPct(): Int {
        val saved = getSharedPreferences("clean", Context.MODE_PRIVATE).getInt("min_conf_pct", 0)
        if (saved > 0) return saved
        return Math.round((Rules.load(this).firstOrNull()?.minConf ?: 0.9) * 100).toInt()
    }

    private fun saveRules() {
        val pct = confPct()
        val rules = kindToggles.filter { it.value.checked }.map { Rules.Rule(it.key, pct / 100.0) }
        Rules.save(this, rules)
        CleanLog.add("rules saved: ${rules.joinToString { it.category }.ifEmpty { "(none)" }} min=$pct%")
        showCounts()
        ServerSync.pushSettings(this)
    }

    // ---------------------------------------------------------------- schedule

    private fun showSchedule() {
        val f = Scheduler.freq(this)
        for ((k, c) in chips) {
            val on = k == f
            c.background = Ui.shape(this, if (on) Ui.SOFT else Color.WHITE, 999, if (on) Ui.ACCENT else Ui.LINE)
            c.setTextColor(if (on) Ui.ACCENT else Ui.INK)
            c.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        if (f != Scheduler.Freq.CUSTOM) customBox.visibility = View.GONE
        val at = getSharedPreferences("clean", Context.MODE_PRIVATE).getLong("next_at", 0L)
        heroNext.text = if (at > System.currentTimeMillis()) "Next run: ${whenText(at)}" else "No clean scheduled"
    }

    private fun chipClicked(f: Scheduler.Freq) {
        if (f == Scheduler.Freq.CUSTOM) {
            for ((k, c) in chips) {
                val on = k == f
                c.background = Ui.shape(this, if (on) Ui.SOFT else Color.WHITE, 999, if (on) Ui.ACCENT else Ui.LINE)
                c.setTextColor(if (on) Ui.ACCENT else Ui.INK)
                c.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            customBox.visibility = View.VISIBLE
            (views[Tab.HOME] as ScrollView).post { (views[Tab.HOME] as ScrollView).fullScroll(View.FOCUS_DOWN) }
            return
        }
        if (!Scheduler.plan(this, f)) {
            toast("Allow Exact alarms in Settings first")
            show(Tab.SETTINGS)
            return
        }
        CleanLog.add("schedule: ${f.name}")
        if (f != Scheduler.Freq.OFF && !Scheduler.canExact(this)) toast("Scheduled. For the exact time, allow Alarms & reminders in Settings.")
        showSchedule()
        ServerSync.pushSettings(this)
    }

    private fun saveCustom() {
        val days = (customDays.text.toString().toIntOrNull() ?: 0).coerceIn(0, 365)
        if (customAt.timeInMillis <= System.currentTimeMillis()) {
            heroNext.text = "Pick a future date and time"
            return
        }
        if (!Scheduler.plan(this, Scheduler.Freq.CUSTOM, customAt.timeInMillis, days)) {
            toast("Allow Exact alarms in Settings first")
            show(Tab.SETTINGS)
            return
        }
        if (!Scheduler.canExact(this)) toast("Scheduled. For the exact time, allow Alarms & reminders in Settings.")
        CleanLog.add("schedule: custom first=${whenText(customAt.timeInMillis)} repeat=$days days")
        showSchedule()
        ServerSync.pushSettings(this)
        customBox.visibility = View.VISIBLE
        (views[Tab.HOME] as ScrollView).smoothScrollTo(0, 0)
    }

    private fun pickDate() {
        DatePickerDialog(this, { _, y, m, d ->
            customAt.set(y, m, d)
            showCustomValues()
        }, customAt.get(Calendar.YEAR), customAt.get(Calendar.MONTH), customAt.get(Calendar.DAY_OF_MONTH)).apply {
            datePicker.minDate = System.currentTimeMillis() - 1000
        }.show()
    }

    private fun pickTime() {
        TimePickerDialog(this, { _, h, m ->
            customAt.set(Calendar.HOUR_OF_DAY, h)
            customAt.set(Calendar.MINUTE, m)
            customAt.set(Calendar.SECOND, 0)
            showCustomValues()
        }, customAt.get(Calendar.HOUR_OF_DAY), customAt.get(Calendar.MINUTE), false).show()
    }

    private fun showCustomValues() {
        customDate.text = SimpleDateFormat("EEE, d MMM yyyy", Locale.US).format(customAt.time)
        customTime.text = SimpleDateFormat("h:mm a", Locale.US).format(customAt.time)
    }

    private fun whenText(at: Long): String {
        val now = Calendar.getInstance()
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val time = SimpleDateFormat("h:mm a", Locale.US).format(Date(at))
        val sameDay = now.get(Calendar.YEAR) == c.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)
        val tomorrow = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
        val isTomorrow = tomorrow.get(Calendar.YEAR) == c.get(Calendar.YEAR) && tomorrow.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)
        return when {
            (sameDay && c.get(Calendar.HOUR_OF_DAY) >= 18) || (isTomorrow && c.get(Calendar.HOUR_OF_DAY) < 6) -> "tonight, $time"
            sameDay -> "today, $time"
            isTomorrow -> "tomorrow, $time"
            else -> SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(at))
        }
    }

    // -------------------------------------------------------------------- scan

    private fun syncNow() {
        // While a scan runs, the same button stops it.
        if (Sync.isRunning()) {
            Sync.cancel()
            scanProgress = "Stopping after the upload in progress…"
            showCounts()
            return
        }
        if (!galleryOk()) {
            toast("Allow 'Notifications, photos and audio' in Settings first")
            show(Tab.SETTINGS)
            return
        }
        scanProgress = "Scan started…"
        scanPhotosBtn.text = "Stop scan"
        scanPhotosBtn.background = Ui.shape(this, Ui.BAD, 12)
        showCounts()
        runInBackground {
            val result = Sync.run(this) { msg ->
                CleanLog.add(msg)
                scanProgress = msg.removePrefix("sync: ")
                runOnUiThread { showCounts() }
            }
            scanProgress = result.lineSequence().last().take(160)
            runOnUiThread {
                scanPhotosBtn.text = "Scan photos"
                scanPhotosBtn.background = Ui.shape(this, Ui.ACCENT, 12)
                loadHome()
            }
            result
        }
    }

    /** Stops scans, the background clean and playback, then closes the app process. */
    private fun confirmForceStop() {
        AlertDialog.Builder(this)
            .setTitle("Force stop Sift?")
            .setMessage(
                "Stops a running scan or clean and closes the app now. Labels and settings already saved are kept. " +
                    "A scheduled clean (How often) stays on; set it to Off on Home to stop that too.",
            )
            .setPositiveButton("Force stop") { _, _ ->
                Sync.cancel()
                CleanLog.add("FORCE STOP by the user")
                try { stopService(Intent(this, CleanService::class.java)) } catch (_: Exception) {}
                finishAffinity()
                android.os.Process.killProcess(android.os.Process.myPid())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------- audio

    @Volatile private var audioScanning = false

    /** Scans audio on the phone (no AI) and fills the Audio section; open=true then shows the list. */
    private fun scanAudio(open: Boolean, kind: String? = null) {
        if (!audioOk() && !allFiles()) {
            toast("Allow 'Audio' in Settings first")
            show(Tab.SETTINGS)
            return
        }
        if (audioScanning) return
        audioScanning = true
        audioText.text = "Scanning audio…"
        Thread {
            val r = try { Audio.scan(this) } catch (e: Exception) { CleanLog.add("AUDIO scan failed: ${e.message}"); null }
            audioScanning = false
            runOnUiThread {
                if (r != null) showAudio(r)
                if (open) openAudio(kind, scanFirst = false)
            }
            if (r != null) {
                val calls = r.byKind["call_recording"]?.size ?: 0
                CleanLog.add("AUDIO scan: ${r.clips.size} files, ${mb(r.totalBytes)}, call recordings=$calls")
            }
        }.start()
    }

    private fun showAudio(r: Audio.Result) {
        val p = getSharedPreferences("clean", Context.MODE_PRIVATE).edit()
        audioText.text = "${Ui.count(r.clips.size, "audio file")}, ${mb(r.totalBytes)} (found on the phone, no AI)"
        p.putString("audio_summary", audioText.text.toString())
        val counts = HashMap<String, Int>()
        for (kind in Audio.KINDS.keys) {
            val l = r.byKind[kind].orEmpty()
            counts[kind] = l.size
            p.putInt("audio_n_$kind", l.size)
            p.putString("audio_$kind", if (l.isEmpty()) "None" else "${Ui.count(l.size, "file")}  •  ${mb(l.sumOf { it.size })}  •  ${Audio.duration(l.sumOf { it.durationMs })}")
        }
        p.apply()
        renderAudioRows(counts)
    }

    /** Last audio scan numbers, so the section is filled without scanning on every start. */
    private fun showSavedAudio() {
        val p = getSharedPreferences("clean", Context.MODE_PRIVATE)
        p.getString("audio_summary", null)?.let { audioText.text = it } ?: run { audioText.text = "Audio not scanned yet" }
        if (p.contains("audio_n_call_recording")) renderAudioRows(Audio.KINDS.keys.associateWith { p.getInt("audio_n_$it", 0) })
    }

    /** One row per audio kind, the kind with the most files on top (ties keep the usual order). */
    private fun renderAudioRows(counts: Map<String, Int>) {
        val p = getSharedPreferences("clean", Context.MODE_PRIVATE)
        audioList.removeAllViews()
        audioCounts.clear()
        for (kind in ordered(Audio.KINDS.keys, counts, "home_audio_desc")) {
            val count = text(p.getString("audio_$kind", null) ?: "Tap Scan audio", 12f, Ui.MUTED)
            listRow(audioList, Audio.KINDS[kind] ?: kind, count, fileToggle(kind)) { openAudio(kind) }
            audioCounts[kind] = count
        }
    }

    private fun openAudio(kind: String?, scanFirst: Boolean = true) {
        if (scanFirst && getSharedPreferences("clean", Context.MODE_PRIVATE).getString("audio_summary", null) == null) {
            scanAudio(open = true, kind = kind)
            return
        }
        startActivity(Intent(this, AudioActivity::class.java).putExtra(AudioActivity.EXTRA_KIND, kind))
    }

    // --------------------------------------------------------------- documents

    /** Finds documents, reads their words on the phone and has the AI sort them; tap again to stop. */
    private fun scanDocs() {
        if (Docs.isRunning()) {
            Docs.cancel()
            docText.text = "Stopping after the upload in progress…"
            return
        }
        if (!allFiles()) {
            toast("Allow 'All files access' in Settings first")
            show(Tab.SETTINGS)
            return
        }
        docText.text = "Starting document scan…"
        Thread {
            val r = try {
                Docs.sortAll(this) { msg -> runOnUiThread { docText.text = msg } }
            } catch (e: Exception) {
                Docs.SortResult(0, 0, 0, 0, false, "${e.javaClass.simpleName}: ${e.message}")
            }
            val items = try { Docs.items(this, Docs.scan(this)) } catch (_: Exception) { null }
            runOnUiThread {
                docBusy(false)
                if (items != null) showDocs(items)
                toast(
                    when {
                        r.error != null -> "Documents: could not sort (${r.error})"
                        r.stopped -> "Document scan stopped; ${r.sorted} sorted this time"
                        else -> "Documents: ${r.sorted} sorted now, ${r.fromCache} already known" + if (r.failed > 0) ", ${r.failed} failed" else ""
                    },
                )
            }
        }.start()
        docBusy(true)
    }

    private fun docBusy(on: Boolean) {
        if (!::scanDocsBtn.isInitialized) return
        scanDocsBtn.text = if (on) "Stop document scan" else "Scan documents (AI)"
        scanDocsBtn.background = Ui.shape(this, if (on) Ui.BAD else Ui.ACCENT, 12)
    }

    private fun showDocs(items: List<Docs.Item>) {
        val p = getSharedPreferences("clean", Context.MODE_PRIVATE).edit()
        val sorted = items.count { it.label != null }
        docText.text = "${Ui.count(items.size, "document")}, ${mb(items.sumOf { it.doc.size })}  •  AI sorted ${fmt(sorted)} of ${fmt(items.size)}"
        p.putString("doc_summary", docText.text.toString())
        val counts = HashMap<String, Int>()
        for (kind in Docs.KINDS.keys + Docs.UNSORTED) {
            val l = items.filter { it.kind == kind }
            counts[kind] = l.size
            p.putInt("doc_n_$kind", l.size)
            p.putString("doc_$kind", "${Ui.count(l.size, "file")}  •  ${mb(l.sumOf { it.doc.size })}")
        }
        p.apply()
        renderDocRows(counts)
    }

    /** Last document scan numbers, so the section is filled without scanning on every start. */
    private fun showSavedDocs() {
        val p = getSharedPreferences("clean", Context.MODE_PRIVATE)
        if (Docs.isRunning()) return
        p.getString("doc_summary", null)?.let { docText.text = it } ?: run { docText.text = "Documents not scanned yet" }
        if (p.contains("doc_n_${Docs.UNSORTED}")) renderDocRows((Docs.KINDS.keys + Docs.UNSORTED).associateWith { p.getInt("doc_n_$it", 0) })
    }

    /** The auto delete switch of one audio or document kind. Switching on asks first. */
    private fun fileToggle(kind: String): Toggle {
        val name = Engine.kindName(kind)
        val t = Toggle(this)
        t.checked = kind in Rules.fileKinds(this)
        t.onChange = { on ->
            if (!on) {
                Rules.setFileKind(this, kind, false)
                CleanLog.add("auto delete off: $kind")
            } else {
                val off = Scheduler.freq(this) == Scheduler.Freq.OFF
                AlertDialog.Builder(this)
                    .setTitle("Auto delete: $name?")
                    .setMessage(
                        "Every automatic clean moves all files of this kind that are more than 1 day old to the trash, old ones too. " +
                            "You can restore them for 7 days; then they are deleted for good." +
                            (if (kind in Docs.KINDS) "\n\nDocuments the AI marked Important always stay." else "") +
                            (if (off) "\n\nThe automatic clean is off now: choose a time under How often." else ""),
                    )
                    .setPositiveButton("Turn on") { _, _ ->
                        Rules.setFileKind(this, kind, true)
                        CleanLog.add("auto delete on: $kind")
                    }
                    .setNegativeButton("Cancel") { _, _ -> t.checked = false }
                    .setOnCancelListener { t.checked = false }
                    .show()
            }
        }
        return t
    }

    /** One row per document kind, most files on top; "Not sorted yet" last. */
    private fun renderDocRows(counts: Map<String, Int>) {
        val p = getSharedPreferences("clean", Context.MODE_PRIVATE)
        docList.removeAllViews()
        val kinds = ordered(Docs.KINDS.keys, counts, "home_doc_desc")
        for (kind in kinds) {
            val count = text(p.getString("doc_$kind", null) ?: "Tap Scan documents (AI)", 12f, Ui.MUTED)
            listRow(docList, Docs.KINDS[kind] ?: kind, count, fileToggle(kind)) { openDocs(kind) }
        }
        val unsorted = counts[Docs.UNSORTED] ?: 0
        if (unsorted > 0 || counts.isEmpty()) {
            val sub = text(if (counts.isEmpty()) "Tap Scan documents (AI)" else Ui.count(unsorted, "file") + " the AI has not read yet", 12f, Ui.MUTED)
            val open = text("›", 22f, Ui.MUTED).apply { setPadding(dp(8), 0, dp(4), 0) }
            listRow(docList, if (counts.isEmpty()) "All documents" else "Not sorted yet", sub, open) {
                openDocs(if (counts.isEmpty()) null else Docs.UNSORTED)
            }
        }
    }

    // ---------------------------------------------------------------- WhatsApp

    private fun loadWhatsApp() {
        if (!allFiles()) return
        Thread {
            val files = try { WhatsApp.files(this) } catch (_: Exception) { null } ?: return@Thread
            val chats = files.filter { it.known }.groupBy { it.chat!! }.map { (c, l) -> Triple(c, l.size, l.any { it.isGroup }) }
            val known = files.count { it.known }
            runOnUiThread {
                waChats = chats
                waText.text = "${Ui.count(files.size, "WhatsApp file")}  •  ${Ui.size(files.sumOf { it.size })}" + (if (known > 0) "  •  sender known for ${fmt(known)}" else "")
                renderWaRows()
            }
            // A backup WhatsApp saved since the last time: read it, then show the new names.
            if (WaBackup.hasKey(this)) {
                WaBackup.schedule(this)
                val r = try { WaBackup.runIfNew(applicationContext) } catch (e: Exception) { CleanLog.add("WHATSAPP BACKUP: ${e.javaClass.simpleName}"); null }
                if (r != null && r.named > 0) runOnUiThread { if (!isDestroyed) loadWhatsApp() }
            }
        }.start()
    }

    /** Status, then two folders: Groups and People. Each opens the full list. */
    private fun renderWaRows() {
        waList.removeAllViews()
        (waText.parent as? ViewGroup)?.removeView(waText)
        waList.addView(waText)
        for ((name, which) in listOf("Groups" to WhatsAppActivity.GROUPS, "People" to WhatsAppActivity.PEOPLE)) {
            val inside = waChats.filter { it.third == (which == WhatsAppActivity.GROUPS) }
            val open = text("›", 22f, Ui.MUTED).apply { setPadding(dp(8), 0, dp(4), 0) }
            val what = if (which == WhatsAppActivity.GROUPS) Ui.count(inside.size, "group") else "${inside.size} people"
            val sub = if (inside.isEmpty()) "No names yet" else "$what  •  ${Ui.count(inside.sumOf { it.second }, "file")}"
            listRow(waList, name, text(sub, 12f, Ui.MUTED), open) { openWhatsApp(which) }
        }
        val bak = text("›", 22f, Ui.MUTED).apply { setPadding(dp(8), 0, dp(4), 0) }
        val bakSub = if (WaBackup.hasKey(this)) "On: new backups are read automatically" else "All chats and old files, automatically. Set up once"
        listRow(waList, "Names from WhatsApp backup", text(bakSub, 12f, Ui.MUTED), bak) {
            startActivity(Intent(this, WaBackupActivity::class.java))
        }
        val imp = text("›", 22f, Ui.MUTED).apply { setPadding(dp(8), 0, dp(4), 0) }
        listRow(waList, "Add names from a chat", text("WhatsApp › chat › ⋮ › More › Export chat › Include media › Sift Clean", 12f, Ui.MUTED), imp) {
            startActivity(Intent(this, ChatImportActivity::class.java))
        }
    }

    private fun openWhatsApp(folder: Int) {
        if (!allFiles()) {
            toast("Allow 'All files access' in Settings first")
            show(Tab.SETTINGS)
            return
        }
        val i = Intent(this, WhatsAppActivity::class.java)
        if (folder != 0) i.putExtra(WhatsAppActivity.EXTRA_SHOW, folder)
        startActivity(i)
    }

    private fun openDocs(kind: String?) {
        if (!allFiles()) {
            toast("Allow 'All files access' in Settings first")
            show(Tab.SETTINGS)
            return
        }
        startActivity(Intent(this, DocumentsActivity::class.java).putExtra(DocumentsActivity.EXTRA_KIND, kind))
    }

    private fun audioOk() =
        granted(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun openPhotos(group: String? = null, minPct: Int = 0, rules: Boolean = false) {
        startActivity(
            Intent(this, PhotosActivity::class.java)
                .putExtra(PhotosActivity.EXTRA_GROUP, group)
                .putExtra(PhotosActivity.EXTRA_MIN_PCT, minPct)
                .putExtra(PhotosActivity.EXTRA_RULES, rules),
        )
    }

    // =================================================================== Trash

    private fun buildTrash(): View {
        val body = page()
        trashTitle = h2("Removed in the last 7 days")
        body.addView(trashTitle)
        trashGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(trashGrid, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
        body.addView(button("Restore all") { confirmRestoreAll() })
        body.addView(
            button("Delete all forever") { confirmEmptyTrash() }.apply { setTextColor(Ui.BAD) },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) },
        )
        return body.parent as View
    }

    private var trashItems: List<Engine.TrashItem> = emptyList()

    private fun loadTrash() {
        Thread {
            val items = try { Engine.trashItems() } catch (_: Exception) { emptyList() }
            runOnUiThread { showTrash(items) }
        }.start()
    }

    private fun showTrash(items: List<Engine.TrashItem>) {
        trashItems = items
        trashGrid.removeAllViews()
        val bytes = items.sumOf { it.file.length() }
        trashTitle.text = if (items.isEmpty()) "Removed in the last 7 days" else "Removed in the last 7 days  •  ${Ui.count(items.size, "file")}, ${mb(bytes)}"
        if (items.isEmpty()) {
            trashGrid.addView(text("Nothing here. Photos you remove stay here for 7 days, then are deleted for good.", 13f, Ui.MUTED).apply {
                setPadding(dp(4), dp(4), dp(4), dp(8))
            })
            return
        }
        val shown = items.take(300)
        for (rowItems in shown.chunked(3)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until 3) {
                val lp = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                    if (i > 0) leftMargin = dp(4)
                    if (i < 2) rightMargin = dp(4)
                    bottomMargin = dp(8)
                }
                val t = rowItems.getOrNull(i)
                row.addView(if (t == null) View(this) else tile(t), lp)
            }
            trashGrid.addView(row)
        }
        if (items.size > shown.size) trashGrid.addView(text("…and ${fmt(items.size - shown.size)} more", 12f, Ui.MUTED))
    }

    private fun tile(t: Engine.TrashItem): View {
        val sq = SquareFrame(this).apply {
            background = Ui.shape(this@MainActivity, Ui.THUMB, 12)
            clipToOutline = true
            setOnClickListener { trashItemDialog(t) }
        }
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        sq.addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
        if (Audio.isAudio(t.file)) {
            sq.addView(text("♪", 30f, Ui.MUTED).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(MATCH, MATCH))
        } else if (Docs.isDoc(t.file)) {
            sq.addView(
                text(t.file.extension.uppercase(Locale.ROOT).take(4), 18f, Ui.MUTED, bold = true).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(MATCH, MATCH),
            )
        }
        val label = text(shortKind(t.kind), 11f, Color.parseColor("#334155")).apply {
            background = Ui.shape(this@MainActivity, Color.parseColor("#E6FFFFFF"), 6)
            setPadding(dp(5), dp(1), dp(5), dp(1))
        }
        sq.addView(label, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(6), 0, 0, dp(6)) })
        val key = t.file.path
        val cached = thumbCache.get(key)
        if (cached != null) {
            img.setImageBitmap(cached)
        } else {
            img.tag = key
            thumbPool.execute {
                val b = decodeThumb(t.file) ?: return@execute
                thumbCache.put(key, b)
                runOnUiThread { if (img.tag == key) img.setImageBitmap(b) }
            }
        }
        return sq
    }

    private fun shortKind(kind: String) = when (kind) {
        "" -> "Photo"
        "wishes_greeting" -> "Wishes"
        "god_religious" -> "Religious"
        "festival" -> "Festival"
        "meme_forward" -> "Meme"
        "screenshot" -> "Screenshot"
        "call_recording" -> "Call"
        "voice_recording" -> "Voice"
        "whatsapp_voice", "whatsapp_audio", "whatsapp_image", "whatsapp_video", "whatsapp_document", "whatsapp_sticker" -> "WhatsApp"
        else -> Docs.SHORT[kind] ?: Engine.kindName(kind)
    }

    private fun decodeThumb(f: java.io.File): Bitmap? = try {
        val px = dp(120)
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, b)
        var s = 1
        while (maxOf(b.outWidth, b.outHeight) / (s * 2) >= px) s *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (_: Exception) {
        null
    }

    private fun trashItemDialog(t: Engine.TrashItem) {
        val day = try {
            SimpleDateFormat("d MMM", Locale.US).format(SimpleDateFormat("yyyyMMdd", Locale.US).parse(t.day)!!)
        } catch (_: Exception) {
            t.day
        }
        AlertDialog.Builder(this)
            .setTitle(t.file.name)
            .setMessage("${shortKind(t.kind)}  •  ${mb(t.file.length())}\nRemoved on $day from\n${java.io.File(t.orig).parent}")
            .setPositiveButton("Restore") { _, _ -> trashAction { Engine.restore(this, listOf(t)) } }
            .setNeutralButton("Delete forever") { _, _ -> trashAction { Engine.deleteFromTrash(this, listOf(t)) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRestoreAll() {
        if (trashItems.isEmpty()) { toast("Trash is empty"); return }
        val items = trashItems
        AlertDialog.Builder(this)
            .setTitle("Restore ${Ui.count(items.size, "file")}?")
            .setMessage("They go back to where they were in the gallery and are never removed again by the clean.")
            .setPositiveButton("Restore all") { _, _ -> trashAction { Engine.restore(this, items) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmEmptyTrash() {
        if (trashItems.isEmpty()) { toast("Trash is empty"); return }
        val items = trashItems
        AlertDialog.Builder(this)
            .setTitle("Delete ${Ui.count(items.size, "file")} forever?")
            .setMessage("${mb(items.sumOf { it.file.length() })} will be deleted from the phone. This cannot be undone.")
            .setPositiveButton("Delete forever") { _, _ -> trashAction { Engine.deleteFromTrash(this, items) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun trashAction(work: () -> String) {
        loading.visibility = View.VISIBLE
        Thread {
            val msg = try { work() } catch (e: Exception) { "ERROR ${e.javaClass.simpleName}: ${e.message}" }
            CleanLog.add(msg)
            Thread.sleep(800) // let MediaStore catch up before recounting
            runOnUiThread {
                loading.visibility = View.GONE
                toast(msg.substringBefore(" (").take(120))
                loadTrash()
                loadHome()
            }
        }.start()
    }

    // ================================================================ Settings

    private fun buildSettings(): View {
        val body = page()
        body.addView(h2("Permissions"))
        val list = listCard(body)
        permRow(list, "All files access", { allFiles() }) { requestAllFiles() }
        permRow(list, "Battery unrestricted", { batteryOk() }) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        permRow(list, "Notifications, photos and audio", { notifOk() && galleryOk() && audioOk() }) { requestRuntimePerms() }
        if (WhatsApp.hasReader) permRow(list, "WhatsApp: name new files (Notification access)", { WhatsApp.accessOn(this) }) {
            try { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) { openWhatsApp(0) }
        }
        permRow(list, "Alarms & reminders (exact time)", { Scheduler.canExact(this) }) {
            if (Build.VERSION.SDK_INT >= 31) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        }

        body.addView(h2("Cleaning"))
        val clean = listCard(body)
        confValue = text("", 14f, Ui.ACCENT, bold = true)
        listRow(clean, "Minimum AI confidence", text("Only photos the AI is at least this sure about", 12f, Ui.MUTED), confValue) { pickConfidence() }
        testToggle = Toggle(this).apply {
            contentDescription = "Test mode"
            onChange = { on ->
                Rules.setDryRun(this@MainActivity, on)
                CleanLog.add("test mode ${if (on) "on" else "off"}")
                showCounts()
                ServerSync.pushSettings(this@MainActivity)
            }
        }
        listRow(clean, "Test mode", text("The scheduled clean only logs what it would remove", 12f, Ui.MUTED), testToggle, null)

        body.addView(h2("Privacy"))
        body.addView(button("Privacy policy") {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL))) } catch (_: Exception) { toast(PRIVACY_URL) }
        })
        val deviceId = getSharedPreferences("clean", Context.MODE_PRIVATE).getString("device_id", null)
        body.addView(text(
            "Device ID: ${deviceId ?: "not registered yet"}\nGive this ID when asking for this phone's data to be deleted from the server.",
            12f, Ui.MUTED,
        ).apply { setPadding(dp(4), dp(8), dp(4), 0); setTextIsSelectable(true) })

        body.addView(h2("Advanced"))
        body.addView(button("Developer tools") { show(Tab.DEV) })
        body.addView(
            button("Force stop app") { confirmForceStop() }.apply { setTextColor(Ui.BAD) },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) },
        )
        showRules()
        return body.parent as View
    }

    private fun pickConfidence() {
        val options = intArrayOf(70, 80, 90, 95)
        AlertDialog.Builder(this)
            .setTitle("Minimum AI confidence")
            .setItems(options.map { "$it%" }.toTypedArray()) { _, i ->
                getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putInt("min_conf_pct", options[i]).apply()
                saveRules()
                showRules()
            }
            .show()
    }

    private fun refreshPerms() {
        for (p in perms) {
            val ok = p.ok()
            p.state.visibility = if (ok) View.VISIBLE else View.GONE
            p.btn.visibility = if (ok) View.GONE else View.VISIBLE
        }
    }

    // ===================================================================== Dev

    private fun buildDev(): View {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(16))
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(text("←", 20f, Ui.INK).apply {
            contentDescription = "Back"
            setPadding(dp(4), dp(4), dp(12), dp(4))
            setOnClickListener { show(Tab.SETTINGS) }
        })
        bar.addView(text("Logs", 16f, Ui.INK, bold = true))
        v.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) })

        logView = text("", 11f, Ui.LOG_INK).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.3f)
            setTextIsSelectable(true)
        }
        val logScroll = ScrollView(this).apply {
            background = Ui.shape(this@MainActivity, Ui.LOG_BG, 14)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(logView)
        }
        v.addView(logScroll, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { bottomMargin = dp(10) })

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Refresh") { loadLog() }, weight())
        actions.addView(button("Share") { shareLog() }, weight())
        actions.addView(button("Clear") { CleanLog.clear(); loadLog() }, weight())
        v.addView(actions)
        val more = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        more.addView(button("Run clean now") { runInBackground { Engine.cleanAll(this).also { runOnUiThread { loadLog() } } } }, weight())
        more.addView(button("Gallery info") { runInBackground { Gallery.scanSummary(this).also { runOnUiThread { loadLog() } } } }, weight())
        v.addView(more)
        return v
    }

    private fun loadLog() {
        loading.visibility = View.VISIBLE
        Thread {
            val t = CleanLog.read(20000)
            runOnUiThread {
                logView.text = t.ifBlank { "(empty)" }
                loading.visibility = View.GONE
                (logView.parent as ScrollView).post { (logView.parent as ScrollView).fullScroll(View.FOCUS_DOWN) }
            }
        }.start()
    }

    private fun shareLog() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE}\n${CleanLog.read(15000)}")
        }
        startActivity(Intent.createChooser(send, "Share log"))
    }

    // ============================================================= background

    /** Runs work off the main thread; the result goes to the log and a short toast. */
    private fun runInBackground(work: () -> String) {
        Thread {
            val result = try { work() } catch (e: Exception) { "ERROR ${e.javaClass.simpleName}: ${e.message}" }
            CleanLog.add(result)
            runOnUiThread {
                toast(result.lineSequence().first().take(140))
                showCounts()
            }
        }.start()
    }

    // ============================================================ permissions

    private fun requestAllFiles() {
        if (Build.VERSION.SDK_INT >= 30) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
    }

    private fun requestRuntimePerms() {
        val p = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        requestPermissions(p, 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPerms()
        loadHome()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun allFiles() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)

    private fun batteryOk() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    private fun notifOk() = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
    private fun galleryOk() =
        granted(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)

    // ============================================================= UI helpers

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun fmt(n: Int) = String.format(Locale.US, "%,d", n)
    private fun mb(bytes: Long) = Ui.size(bytes)
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    /** A scrolling tab body; returns the inner column (its parent is the ScrollView). */
    private fun page(): LinearLayout {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(16))
        }
        ScrollView(this).apply { addView(col) }
        return col
    }

    /** Kinds by number of files: most first (default) or least first, per the section's toggle. */
    private fun ordered(keys: Collection<String>, counts: Map<String, Int>, pref: String): List<String> {
        val desc = getSharedPreferences("clean", Context.MODE_PRIVATE).getBoolean(pref, true)
        return if (desc) keys.sortedByDescending { counts[it] ?: 0 } else keys.sortedBy { counts[it] ?: 0 }
    }

    /** A section title with a "Most first ↓ / Least first ↑" toggle on the right. */
    private fun sectionHead(title: String, pref: String, redraw: () -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(h2(title), LinearLayout.LayoutParams(0, WRAP, 1f))
        val p = getSharedPreferences("clean", Context.MODE_PRIVATE)
        fun label() = if (p.getBoolean(pref, true)) "Most first ↓" else "Least first ↑"
        val toggle = text(label(), 12f, Ui.ACCENT, bold = true).apply {
            background = Ui.shape(this@MainActivity, Ui.SOFT, 999)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            contentDescription = "Change order"
        }
        toggle.setOnClickListener {
            p.edit().putBoolean(pref, !p.getBoolean(pref, true)).apply()
            toggle.text = label()
            redraw()
        }
        row.addView(toggle, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
        return row
    }

    private fun h2(t: String) = text(t, 13f, Ui.MUTED).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(4), dp(16), dp(4), dp(8))
    }

    private fun cardParams() = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }

    private fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(this@MainActivity, Ui.CARD, 18, Ui.LINE)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        parent.addView(c, cardParams())
        return c
    }

    private fun listCard(parent: LinearLayout): LinearLayout = card(parent).apply { setPadding(dp(16), dp(4), dp(16), dp(4)) }

    /** A list row: title (15sp) with a small line under it, and a control on the right. */
    private fun listRow(list: LinearLayout, title: String, sub: TextView?, right: View, onClick: (() -> Unit)?) {
        if (list.childCount > 0) list.addView(View(this).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(MATCH, dp(1)))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (onClick != null) setOnClickListener { onClick() }
        }
        texts.addView(text(title, 15f, Ui.INK).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        if (sub != null) texts.addView(sub)
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(12) })
        row.addView(right)
        list.addView(row)
    }

    private fun permRow(list: LinearLayout, title: String, ok: () -> Boolean, action: () -> Unit) {
        val right = FrameLayout(this)
        val state = text("On", 13f, Ui.GOOD)
        val btn = text("Allow", 13f, Ui.ACCENT, bold = true).apply {
            background = Ui.shape(this@MainActivity, Ui.SOFT, 999, Ui.ACCENT)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { action() }
        }
        right.addView(state, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_VERTICAL or Gravity.END))
        right.addView(btn, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_VERTICAL or Gravity.END))
        listRow(list, title, null, right, null)
        perms.add(Perm(state, btn, ok))
    }

    private fun formRow(parent: LinearLayout, label: String, value: View) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        row.addView(text(label, 14f, Ui.INK), LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(value, LinearLayout.LayoutParams(dp(160), WRAP))
        parent.addView(row)
        parent.addView(View(this).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(MATCH, dp(1)))
    }

    private fun valueText() = text("", 14f, Ui.INK).apply {
        gravity = Gravity.CENTER
        background = Ui.shape(this@MainActivity, Color.WHITE, 8, Ui.LINE)
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }

    private fun button(label: String, primary: Boolean = false, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.WHITE else Ui.INK)
        background = if (primary) Ui.shape(this@MainActivity, Ui.ACCENT, 12) else Ui.shape(this@MainActivity, Color.WHITE, 12, Ui.LINE)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    private fun weight() = LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(4), 0, dp(4), 0) }
}
