package com.sift.clean

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val bgColor = Color.parseColor("#F7F7F8")
    private val ink = Color.parseColor("#111827")
    private val muted = Color.parseColor("#6B7280")
    private val line = Color.parseColor("#E5E7EB")
    private val accent = Color.parseColor("#2563EB")
    private val good = Color.parseColor("#16A34A")
    private val bad = Color.parseColor("#DC2626")

    private class Row(val dot: View, val state: TextView, val btn: Button, val ok: () -> Boolean)

    private val rows = ArrayList<Row>()
    private lateinit var root: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var nextRun: TextView
    private lateinit var logView: TextView
    private lateinit var startIn: EditText
    private lateinit var repeatEvery: EditText
    private lateinit var serverUrl: EditText
    private lateinit var aiStatus: TextView
    private lateinit var wifiOnly: CheckBox
    private lateinit var minConf: EditText
    private lateinit var dryRun: CheckBox
    private val ruleChecks = LinkedHashMap<String, CheckBox>()
    private lateinit var reviewBox: LinearLayout
    private lateinit var deleteBtn: Button
    private val reviewChecks = LinkedHashMap<String, CheckBox>()
    private var lastReview: Engine.Review? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CleanLog.init(this)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply { setBackgroundColor(bgColor); addView(root) }

        // Header
        root.addView(label("Sift Clean", 24f, ink, bold = true))
        subtitle = label("", 13f, muted).also { root.addView(it) }
        space(root, 16)

        // Setup
        val setup = card("Setup", "Grant these once. Each turns green when done.")
        setupRow(setup, "All files access", { allFiles() }, "Grant") { requestAllFiles() }
        setupRow(setup, "Battery unrestricted", { batteryOk() }, "Allow") {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        setupRow(setup, "Notifications and gallery", { notifOk() && galleryOk() }, "Allow") { requestRuntimePerms() }
        setupRow(setup, "Exact alarms", { Scheduler.canExact(this) }, "Allow") {
            if (Build.VERSION.SDK_INT >= 31) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        }

        // Gallery
        val gallery = card("Gallery", "Reads every image on the device and measures processing speed.")
        gallery.addView(secondary("Scan gallery") { runInBackground { Gallery.scanSummary(this) } })
        space(gallery, 8)
        gallery.addView(secondary("Run speed test") { runInBackground { Gallery.benchmark(this) } })

        // AI backend
        val ai = card(
            "AI backend",
            "The server asks the AI (LLM) what each photo is. Only 512px thumbnails are sent; the phone does all moving.",
        )
        serverUrl = textField(ai, "Server URL", prefs().getString("server_url", null) ?: Backend.DEFAULT_URL, uri = true)
        aiStatus = label("", 13f, muted).apply { setPadding(0, dp(6), 0, 0) }.also { ai.addView(it) }
        wifiOnly = checkBox(ai, "Upload thumbnails on Wi-Fi only", prefs().getBoolean("wifi_only", true)) {
            prefs().edit().putBoolean("wifi_only", it).apply()
        }
        space(ai, 8)
        ai.addView(primary("Connect") { connect() })
        space(ai, 8)
        ai.addView(secondary("Sync + classify now") { syncNow() })
        space(ai, 8)
        ai.addView(secondary("AI summary") { runInBackground { Engine.aiSummary(this) } })
        space(ai, 8)
        ai.addView(secondary("AI spend so far") { runInBackground { spendLine() } })

        // Review & delete
        val rv = card(
            "Review & delete",
            "After a scan: see what the AI found and tick what to remove. Photos go to /SiftTrash " +
                "(restorable for 7 days). ID cards, documents and personal photos are never listed.",
        )
        reviewBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        reviewBox.addView(label("Run a sync, then tap 'Show what was found'.", 13f, muted))
        rv.addView(reviewBox)
        space(rv, 8)
        rv.addView(secondary("Show what was found") { loadReview() })
        space(rv, 8)
        deleteBtn = primary("Delete selected") { confirmDelete() }.also { rv.addView(it) }
        space(rv, 8)
        rv.addView(secondary("Empty trash for good") { confirmEmptyTrash() })

        // Clean rules
        val rc = card(
            "Clean rules",
            "Ticked kinds go to /SiftTrash (kept 7 days, can be restored). ID cards, documents and personal photos are never moved.",
        )
        for ((cat, title) in Rules.TRASHABLE) ruleChecks[cat] = checkBox(rc, title, false) {}
        minConf = field(rc, "Min AI confidence (70-100 %)", "90")
        dryRun = checkBox(rc, "Dry run: only log what would move", true) {}
        showRules()
        space(rc, 8)
        rc.addView(primary("Save rules") { saveRules() })
        space(rc, 8)
        rc.addView(secondary("Run clean now") { saveRules(); runInBackground { Engine.cleanByRules(this) } })
        space(rc, 8)
        rc.addView(secondary("Restore last clean") { runInBackground { Engine.restoreLast(this) } })

        // Schedule
        val schedule = card(
            "Schedule",
            "With the AI backend connected: labels new photos, then applies the clean rules. Otherwise moves test files in /SiftTest/in. Works with the screen locked.",
        )
        startIn = field(schedule, "Start in (minutes)", "2")
        repeatEvery = field(schedule, "Repeat every (minutes, 0 = once)", "0")
        nextRun = label("", 13f, muted).also { schedule.addView(it) }
        space(schedule, 10)
        schedule.addView(primary("Start schedule") { startSchedule() })
        space(schedule, 8)
        schedule.addView(secondary("Stop schedule") { stopSchedule() })

        // Test files
        val files = card("Test files", "Creates 20 dummy files in /SiftTest/in for the schedule to move.")
        files.addView(secondary("Create test files") { runInBackground { Engine.makeTestFiles() } })

        // Log
        val log = card("Log", null)
        logView = label("", 11f, ink).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            background = shape(Color.parseColor("#F3F4F6"), 8, null)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        log.addView(logView)
        space(log, 10)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(secondary("Refresh") { refresh() }, weight())
        bar.addView(secondary("Share") { shareLog() }, weight())
        bar.addView(secondary("Clear") { CleanLog.clear(); refresh() }, weight())
        log.addView(bar)

        setContentView(scroll, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        updateDeleteButton()
        if (LabelStore.get(this).labelCount() > 0 && galleryOk()) loadReview()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ------------------------------------------------------------ actions

    private fun startSchedule() {
        val m = startIn.text.toString().toIntOrNull() ?: 2
        val r = repeatEvery.text.toString().toIntOrNull() ?: 0
        prefs().edit().putInt("repeat_min", r).apply()
        if (!Scheduler.canExact(this)) {
            toast("Allow exact alarms first (Setup)")
            return
        }
        Scheduler.arm(this, m * 60_000L)
        CleanLog.add("scheduled in $m min, repeat=$r min")
        refresh()
    }

    private fun stopSchedule() {
        Scheduler.cancel(this)
        prefs().edit().putInt("repeat_min", 0).apply()
        CleanLog.add("schedule cancelled")
        refresh()
    }

    private fun connect() {
        val url = serverUrl.text.toString().trim()
        if (url.isEmpty()) {
            toast("Enter the server URL")
            return
        }
        runInBackground {
            val id = Backend.register(this, url)
            val h = Backend.health(this)
            val serverRules = Rules.fromJson(Backend.getRules(this))
            if (serverRules.isNotEmpty()) {
                Rules.save(this, serverRules)
            } else {
                Backend.putRules(this, Rules.toJson(Rules.load(this)))
            }
            runOnUiThread { showRules() }
            "CONNECTED device=${id.take(8)} server=$url provider=${h.optString("provider")} model=${h.optString("model")}"
        }
    }

    private fun syncNow() {
        if (!Backend.isConnected(this)) {
            toast("Connect to the AI backend first")
            return
        }
        toast("Sync started; progress shows in the Log")
        val wifi = wifiOnly.isChecked
        runInBackground {
            val result = Sync.run(this, wifiOnly = wifi) { msg ->
                CleanLog.add(msg)
                runOnUiThread { refresh() }
            }
            runOnUiThread { loadReview() }
            result
        }
    }

    // ------------------------------------------------------- review & delete

    private fun reviewPct() = (minConf.text.toString().toIntOrNull() ?: 90).coerceIn(70, 100)

    private fun loadReview() {
        val pct = reviewPct()
        Thread {
            val r = try {
                Engine.review(this, pct / 100.0)
            } catch (e: Exception) {
                CleanLog.add("REVIEW failed: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
            runOnUiThread {
                if (r != null) showReview(r, pct)
                refresh()
            }
        }.start()
    }

    private fun showReview(r: Engine.Review, pct: Int) {
        lastReview = r
        reviewBox.removeAllViews()
        reviewChecks.clear()
        reviewBox.addView(
            label("${r.labeled} of ${r.total} photos scanned by the AI. Listing photos it is at least $pct% sure about.", 13f, muted),
        )
        if (r.byCategory.isEmpty()) {
            reviewBox.addView(label("Nothing to remove at this confidence.", 14f, ink).apply { setPadding(0, dp(6), 0, 0) })
        }
        for ((cat, picks) in r.byCategory) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val cb = CheckBox(this).apply {
                text = "${Rules.TRASHABLE[cat] ?: cat}: ${picks.size} (${mb(picks.sumOf { it.size })})"
                textSize = 14f
                setTextColor(ink)
                setOnCheckedChangeListener { _, _ -> updateDeleteButton() }
            }
            row.addView(cb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val list = secondary("List") { showList(cat, picks) }.apply { minHeight = 0; minimumHeight = 0 }
            row.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
            reviewBox.addView(row)
            reviewChecks[cat] = cb
        }
        if (r.protectedCounts.isNotEmpty()) {
            val kept = r.protectedCounts.entries.joinToString { "${Rules.PROTECTED_NAMES[it.key] ?: it.key} ${it.value}" }
            reviewBox.addView(label("Kept safe, never listed: $kept", 12f, good).apply { setPadding(0, dp(6), 0, 0) })
        }
        updateDeleteButton()
    }

    private fun selectedPicks(): List<Engine.Pick> {
        val r = lastReview ?: return emptyList()
        return reviewChecks.filter { it.value.isChecked }.flatMap { r.byCategory[it.key] ?: emptyList() }
    }

    private fun updateDeleteButton() {
        val sel = selectedPicks()
        deleteBtn.text = if (sel.isEmpty()) "Delete selected" else "Delete selected (${sel.size} photos, ${mb(sel.sumOf { it.size })})"
        deleteBtn.isEnabled = sel.isNotEmpty()
        deleteBtn.alpha = if (sel.isEmpty()) 0.5f else 1f
    }

    private fun showList(cat: String, picks: List<Engine.Pick>) {
        val shown = picks.take(300)
        val sb = StringBuilder()
        for (p in shown) {
            sb.append(String.format(Locale.US, "%.0f%%  %s\n", p.conf * 100, File(p.path).name))
            if (p.caption.isNotBlank()) sb.append("      ").append(p.caption).append('\n')
        }
        if (picks.size > shown.size) sb.append("\n…and ${picks.size - shown.size} more")
        AlertDialog.Builder(this)
            .setTitle("${Rules.TRASHABLE[cat] ?: cat}: ${picks.size} photos")
            .setMessage(sb.toString())
            .setPositiveButton("Close", null)
            .show()
    }

    private fun confirmDelete() {
        val sel = selectedPicks()
        if (sel.isEmpty()) {
            toast("Tick at least one kind of photo")
            return
        }
        if (!allFiles()) {
            toast("Grant All files access first (Setup)")
            return
        }
        val perCat = reviewChecks.filter { it.value.isChecked }.keys
            .joinToString("\n") { "• ${Rules.TRASHABLE[it] ?: it}: ${lastReview?.byCategory?.get(it)?.size ?: 0}" }
        AlertDialog.Builder(this)
            .setTitle("Delete ${sel.size} photos?")
            .setMessage(
                "$perCat\n\n${sel.size} photos (${mb(sel.sumOf { it.size })}) will leave the gallery and go to /SiftTrash. " +
                    "'Restore last clean' brings them back for 7 days; after that they are deleted for good.",
            )
            .setPositiveButton("Delete") { _, _ ->
                runInBackground {
                    val res = Engine.moveToTrash(this, sel)
                    runOnUiThread { loadReview() }
                    res
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmEmptyTrash() {
        Thread {
            val (n, bytes) = Engine.trashSize()
            runOnUiThread {
                if (n == 0) {
                    toast("Trash is empty")
                    return@runOnUiThread
                }
                AlertDialog.Builder(this)
                    .setTitle("Empty trash for good?")
                    .setMessage("$n photos (${mb(bytes)}) in /SiftTrash will be deleted permanently. This cannot be undone.")
                    .setPositiveButton("Delete for good") { _, _ -> runInBackground { Engine.emptyTrash(this) } }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }.start()
    }

    private fun mb(bytes: Long) = String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)

    private fun spendLine(): String {
        val s = Backend.stats(this)
        return "AI SPEND: \$${s.optDouble("total_cost_usd", 0.0)} total, ${s.optInt("labels_stored")} labels on the server\n" +
            "  ${s.optJSONArray("by_model")?.toString() ?: "[]"}"
    }

    /** Puts the saved rules into the checkboxes. */
    private fun showRules() {
        val rules = Rules.load(this)
        val current = rules.associateBy { it.category }
        for ((cat, cb) in ruleChecks) cb.isChecked = cat in current
        val pct = Math.round((rules.firstOrNull()?.minConf ?: 0.9) * 100).toInt()
        minConf.setText(pct.toString())
        dryRun.isChecked = Rules.dryRun(this)
    }

    private fun saveRules() {
        val pct = (minConf.text.toString().toIntOrNull() ?: 90).coerceIn(70, 100)
        minConf.setText(pct.toString())
        val rules = ruleChecks.filter { it.value.isChecked }.map { Rules.Rule(it.key, pct / 100.0) }
        Rules.save(this, rules)
        Rules.setDryRun(this, dryRun.isChecked)
        val names = rules.joinToString { it.category }.ifEmpty { "(none)" }
        CleanLog.add("rules saved: $names min=$pct% dryRun=${dryRun.isChecked}")
        if (Backend.isConnected(this)) {
            runInBackground {
                Backend.putRules(this, Rules.toJson(rules))
                "rules synced to server"
            }
        }
        refresh()
    }

    private fun shareLog() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "${deviceLine()}\n${CleanLog.read(15000)}")
        }
        startActivity(Intent.createChooser(send, "Share log"))
    }

    private fun runInBackground(work: () -> String) {
        Thread {
            val result = try { work() } catch (e: Exception) { "ERROR ${e.javaClass.simpleName}: ${e.message}" }
            CleanLog.add(result)
            runOnUiThread { refresh() }
        }.start()
    }

    // --------------------------------------------------------- permissions

    private fun requestAllFiles() {
        if (Build.VERSION.SDK_INT >= 30) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
    }

    private fun requestRuntimePerms() {
        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        requestPermissions(perms, 1)
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun allFiles() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)

    private fun batteryOk() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    private fun notifOk() = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
    private fun galleryOk() =
        granted(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)

    // ------------------------------------------------------------- refresh

    private fun refresh() {
        subtitle.text = deviceLine()
        for (r in rows) {
            val ok = r.ok()
            (r.dot.background as GradientDrawable).setColor(if (ok) good else bad)
            r.state.text = if (ok) "Granted" else "Required"
            r.btn.visibility = if (ok) View.GONE else View.VISIBLE
        }
        val at = prefs().getLong("next_at", 0L)
        nextRun.text = if (at > System.currentTimeMillis()) {
            "Next run: " + SimpleDateFormat("MMM d, HH:mm:ss", Locale.US).format(Date(at))
        } else {
            "No run scheduled"
        }
        aiStatus.text = if (Backend.isConnected(this)) {
            "Connected: ${Backend.serverUrl(this)}  |  ${LabelStore.get(this).labelCount()} images labeled on this phone"
        } else {
            "Not connected"
        }
        logView.text = CleanLog.read(6000).ifBlank { "(empty)" }
    }

    private fun deviceLine() =
        "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}  |  Android ${Build.VERSION.RELEASE}"

    private fun prefs() = getSharedPreferences("clean", Context.MODE_PRIVATE)
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ------------------------------------------------------------ UI helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(fill: Int, radiusDp: Int, stroke: Int?): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun space(parent: LinearLayout, h: Int) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(h)))
    }

    private fun weight() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        setMargins(dp(3), 0, dp(3), 0)
    }

    private fun card(title: String, sub: String?): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(Color.WHITE, 14, line)
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }
        c.addView(label(title, 16f, ink, bold = true))
        if (sub != null) {
            c.addView(label(sub, 13f, muted).apply { setPadding(0, dp(2), 0, dp(10)) })
        } else {
            space(c, 8)
        }
        root.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(12) })
        return c
    }

    private fun primary(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = shape(accent, 10, null)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    private fun secondary(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextColor(ink)
        background = shape(Color.WHITE, 10, line)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    private fun field(parent: LinearLayout, name: String, initial: String): EditText {
        val rowLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        rowLayout.addView(label(name, 14f, ink), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(initial)
            gravity = Gravity.CENTER
            textSize = 14f
            background = shape(Color.WHITE, 8, line)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        rowLayout.addView(input, LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT))
        parent.addView(rowLayout)
        return input
    }

    /** Full-width text input with its label above it. */
    private fun textField(parent: LinearLayout, name: String, initial: String, uri: Boolean): EditText {
        parent.addView(label(name, 13f, muted).apply { setPadding(0, dp(6), 0, dp(2)) })
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or
                (if (uri) InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
            setSingleLine(true)
            setText(initial)
            textSize = 14f
            background = shape(Color.WHITE, 8, line)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        parent.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return input
    }

    private fun checkBox(parent: LinearLayout, text: String, checked: Boolean, onChange: (Boolean) -> Unit): CheckBox {
        val cb = CheckBox(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(ink)
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        parent.addView(cb)
        return cb
    }

    private fun setupRow(parent: LinearLayout, name: String, ok: () -> Boolean, actionText: String, action: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bad) } }
        r.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(name, 14f, ink))
        val state = label("", 12f, muted)
        texts.addView(state)
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val btn = secondary(actionText, action).apply { minHeight = 0; minimumHeight = 0 }
        r.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
        parent.addView(r)
        rows.add(Row(dot, state, btn, ok))
    }
}
