package com.sift.clean

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * The app screen, built to the design in sift-clean/design/swift-3.6.html: a header, one page at a
 * time (see [Page]), one big button above the bottom bar, and the panels that slide up.
 * This class holds what the pages share: the numbers ([snap], [plan]), moving to the trash with
 * Undo, permissions and going from page to page.
 */
class MainActivity : Activity() {

    enum class Page { HOME, TRASH, SETTINGS, FILES, GROUPS, APPS, CALLS, ACTIVITY, LOGS, AUDIO_KINDS, DOC_KINDS, AUTO, GOOGLE, TWINS, CLOUD }

    /** What fills the phone; null until the first reading is done. */
    var snap: Stock.Snapshot? = null
        private set
    /** What the next scheduled clean would move; null until it is known. */
    var plan: List<Stock.Planned>? = null
        private set
    var page = Page.HOME
        private set

    lateinit var root: FrameLayout
        private set
    lateinit var home: HomeTab
        private set
    lateinit var sheets: Sheets
        private set
    private lateinit var kit: Kit
    private lateinit var files: FilesTab
    private lateinit var groups: GroupsTab
    private lateinit var apps: AppsTab
    private lateinit var calls: CallsTab
    private lateinit var trash: TrashTab
    private lateinit var activity: ActivityTab
    lateinit var auto: AutoTab
        private set
    private lateinit var google: GoogleTab
    private lateinit var twins: TwinsTab
    private lateinit var cloud: CloudTab
    private var tabs: Map<Page, Tab> = emptyMap()
    /** Pages to go back to, the last one on top. */
    private val trail = ArrayDeque<Page>()
    private var fileKey = Stock.PHOTOS
    private var fileGroup: String? = null

    private lateinit var title: TextView
    private lateinit var back: View
    private lateinit var badge: TextView
    private lateinit var header: View
    private lateinit var metaBox: View
    private lateinit var metaSize: TextView
    private lateinit var metaCount: TextView
    /** The way to the page of what has happened; it stands at the top of Home. */
    lateinit var bell: View
        private set
    private lateinit var pills: PillBar
    private lateinit var panel: CloudPanel
    /** The page that has last come on screen, to let only a new one rise in. */
    private var seen: Page? = null
    private lateinit var loading: View
    private lateinit var toastBox: LinearLayout
    private lateinit var toastText: TextView
    private lateinit var toastLink: TextView
    private val nav = LinkedHashMap<Page, Triple<FrameLayout, ImageView, TextView>>()
    private val main = Handler(Looper.getMainLooper())
    private val hideToast = Runnable { toastGone() }
    private var working = 0

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(v: Int) = Ui.dp(this, v)
    private fun prefs() = getSharedPreferences("clean", Context.MODE_PRIVATE)

    // ================================================================ screen

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        // Opened from the installer first and from its icon later, Android puts a second main screen on top of the first.
        val other = open?.get()
        if (savedInstanceState == null && !isTaskRoot && other != null && other !== this && !other.isFinishing && !other.isDestroyed) return finish()
        open = java.lang.ref.WeakReference(this)
        CleanLog.init(this)
        val autoNow = Rules.setUpAuto(this)
        snap = lastSnap
        plan = lastPlan

        kit = Kit(this)
        root = FrameLayout(this).apply { setBackgroundColor(Ui.BG); fitsSystemWindows = true }
        val column = kit.column()
        root.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))
        header = buildHeader()
        bell = buildBell()
        column.addView(header)

        sheets = Sheets(this)
        home = HomeTab(this)
        files = FilesTab(this)
        groups = GroupsTab(this)
        apps = AppsTab(this)
        calls = CallsTab(this)
        trash = TrashTab(this)
        activity = ActivityTab(this)
        auto = AutoTab(this)
        google = GoogleTab(this)
        twins = TwinsTab(this)
        cloud = CloudTab(this)
        val content = FrameLayout(this)
        column.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        val all = linkedMapOf(
            Page.HOME to home, Page.TRASH to trash, Page.SETTINGS to SettingsTab(this), Page.FILES to files, Page.GROUPS to groups, Page.APPS to apps, Page.CALLS to calls,
            Page.ACTIVITY to activity, Page.LOGS to LogsTab(this), Page.AUDIO_KINDS to KindsTab(this, docs = false), Page.DOC_KINDS to KindsTab(this, docs = true), Page.AUTO to auto, Page.GOOGLE to google, Page.TWINS to twins, Page.CLOUD to cloud,
        )
        for (t in all.values) { t.view.visibility = View.GONE; content.addView(t.view, FrameLayout.LayoutParams(MATCH, MATCH)) }

        pills = PillBar(kit)
        panel = CloudPanel(this) { dockChanged() }
        content.addView(kit.column().apply { clipChildren = false; addView(pills.view); addView(panel.view) }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        column.addView(buildNav())

        buildToast()
        root.addView(sheets.view, FrameLayout.LayoutParams(MATCH, MATCH))
        loading = FrameLayout(this).apply {
            setBackgroundColor(Ui.VEIL)
            isClickable = true
            visibility = View.GONE
            contentDescription = "Loading"
            addView(ProgressBar(this@MainActivity).apply { indeterminateTintList = ColorStateList.valueOf(Ui.ACCENT) }, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        }
        root.addView(loading, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(root)

        tabs = all
        if (savedInstanceState == null) wanted(intent)?.let { page = it }
        savedInstanceState?.let { s ->
            fileKey = s.getString("key") ?: fileKey
            home.openPage(s.getInt("home"), smooth = false)
            google.open(Google.Part.valueOf(s.getString("google") ?: Google.Part.FILES.name))
            s.getStringArrayList("trail")?.forEach { trail.add(Page.valueOf(it)) }
            page = Page.valueOf(s.getString("page") ?: "HOME")
            fileGroup = s.getString("group")
            if (page == Page.FILES) files.open(fileKey, fileGroup)
            if (page == Page.GROUPS || Page.GROUPS in trail) groups.open(fileKey)
        }
        if (snap != null) { for (t in tabs.values) t.update(); auto.read() }
        show()
        connect(autoNow)
    }

    /** The page another screen or a notification wants to see. */
    private fun wanted(i: Intent?): Page? = i?.getStringExtra(EXTRA_PAGE)?.let { name -> Page.entries.firstOrNull { it.name == name } }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        wanted(intent)?.let { sheets.close(); go(it) }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("page", page.name)
        out.putString("key", fileKey)
        out.putString("group", fileGroup)
        out.putInt("home", home.page)
        out.putString("google", google.part.name)
        out.putStringArrayList("trail", ArrayList(trail.map { it.name }))
    }

    private fun buildHeader(): View {
        val row = kit.across().apply { setPadding(dp(20), dp(14), dp(20), dp(6)); minimumHeight = dp(58) }
        back = Ui.iconButton(this, R.drawable.ic_back, "Back") { goBack() }
        row.addView(back, LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(10) })
        title = kit.text("", 18f, weight = 700).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END }
        row.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
        metaSize = kit.text("", 14f, weight = 700).apply { gravity = Gravity.END; fontFeatureSettings = "tnum" }
        metaCount = kit.text("", 11f, Ui.MUTED).apply { gravity = Gravity.END }
        metaBox = kit.column().apply { addView(metaSize, LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END }); addView(metaCount, LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END }) }
        row.addView(metaBox, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(10) })
        return row
    }

    private fun buildBell(): View {
        // The number sits a little outside the button, so both are in a larger frame.
        val bell = FrameLayout(this).apply {
            contentDescription = "Activity"
            setOnClickListener { go(Page.ACTIVITY) }
        }
        val box = FrameLayout(this).apply {
            background = Ui.shape(this@MainActivity, Ui.CARD, 14, Ui.LINE)
            addView(kit.icon(R.drawable.ic_bell, Ui.INK))
        }
        bell.addView(box, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.START))
        badge = kit.text("", 10f, Color.WHITE, 600).apply {
            gravity = Gravity.CENTER
            minWidth = dp(18)
            setPadding(dp(4), 0, dp(4), 0)
            includeFontPadding = false
            background = GradientDrawable().apply { setColor(Ui.BAD_FILL); cornerRadius = dp(9).toFloat(); setStroke(dp(2), Ui.BG) }
        }
        bell.addView(badge, FrameLayout.LayoutParams(WRAP, dp(18), Gravity.TOP or Gravity.END))
        bell.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        return bell
    }

    private fun buildNav(): View {
        val box = kit.column().apply { setBackgroundColor(Ui.CARD) }
        box.addView(kit.line(), LinearLayout.LayoutParams(MATCH, maxOf(1, dp(1))))
        val row = LinearLayout(this).apply { setPadding(dp(8), dp(6), dp(8), dp(10)) }
        for ((p, name, icon) in listOf(Triple(Page.HOME, "Home", R.drawable.ic_home), Triple(Page.TRASH, "Trash", R.drawable.ic_trash), Triple(Page.CLOUD, "Cloud", R.drawable.ic_cloud_done), Triple(Page.SETTINGS, "Settings", R.drawable.ic_gear))) {
            val pic = kit.icon(icon, Ui.MUTED)
            val pill = FrameLayout(this).apply { addView(pic) }
            val label = kit.text(name, 11f, Ui.MUTED, 600)
            val b = kit.column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                contentDescription = name
                addView(pill, LinearLayout.LayoutParams(dp(52), dp(30)))
                addView(label, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(3) })
                setOnClickListener { root(p) }
            }
            row.addView(b, LinearLayout.LayoutParams(0, WRAP, 1f))
            nav[p] = Triple(pill, pic, label)
        }
        box.addView(row)
        return box
    }

    private fun buildToast() {
        toastBox = kit.across().apply {
            background = Ui.shape(this@MainActivity, Ui.TOAST, 16)
            setPadding(dp(16), dp(4), dp(8), dp(4))
            minimumHeight = dp(46)
            visibility = View.GONE
            elevation = dp(6).toFloat()
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        toastText = kit.text("", 12.5f, Ui.TOAST_INK).apply { setPadding(0, dp(8), dp(8), dp(8)) }
        toastLink = kit.text("Undo", 12.5f, Ui.TOAST_LINK, 700).apply { setPadding(dp(8), dp(10), dp(8), dp(10)) }
        toastBox.addView(toastText, LinearLayout.LayoutParams(0, WRAP, 1f))
        toastBox.addView(toastLink)
        root.addView(toastBox, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(88)) })
    }

    // ============================================================ navigation

    private fun rootOf(p: Page): Page = when (p) {
        Page.TRASH, Page.CLOUD, Page.SETTINGS, Page.HOME -> p
        Page.LOGS -> Page.SETTINGS
        else -> Page.HOME
    }

    /** One of the buttons of the bottom bar. */
    private fun root(p: Page) {
        trail.clear()
        open(p)
    }

    /** Opens a page on top of the one on screen. */
    fun go(p: Page) {
        if (p == rootOf(p)) return root(p)
        if (p == page) return
        trail.remove(p)
        trail.add(page)
        open(p)
    }

    private fun open(p: Page) {
        if (p == Page.TRASH) trash.reset()
        if (p == Page.CALLS) calls.reset()
        if (p == Page.APPS) apps.reset()
        page = p
        toastGone()
        hideKeyboard()
        show()
        (tabs[p]?.view as? ScrollView)?.scrollTo(0, 0)
    }

    private fun goBack() {
        if (tabs[page]?.back() == true) return
        page = trail.removeLastOrNull() ?: Page.HOME
        hideKeyboard()
        show()
    }

    @Deprecated("The app has its own Back order: panel, page, app")
    override fun onBackPressed() {
        when {
            sheets.close() -> {}
            tabs[page]?.back() == true -> {}
            page != Page.HOME -> goBack()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun show() {
        for ((p, t) in tabs) t.view.visibility = if (p == page) View.VISIBLE else View.GONE
        Feed.open = page == Page.ACTIVITY
        if (page != Page.CLOUD) Cloud.takeLater() // files chosen before signing in are sent only when that is done at once
        for ((p, v) in nav) {
            val on = p == rootOf(page)
            v.first.background = if (on) Ui.shape(this, Ui.SOFT, 15) else null
            v.second.setColorFilter(if (on) Ui.GOLD else Ui.MUTED)
            v.third.setTextColor(if (on) Ui.GOLD else Ui.MUTED)
            (v.first.parent as View).isSelected = on
        }
        tabs[page]?.shown()
        titleChanged()
        showBell()
        if (seen != page) { seen = page; tabs[page]?.view?.let(kit::enter) }
    }

    /** A page changed its name or its inside (a person, a trash folder). */
    fun titleChanged() {
        val t = tabs[page] ?: return
        header.visibility = if (page == Page.HOME) View.GONE else View.VISIBLE
        title.text = t.title
        val inside = page != rootOf(page) || page == Page.TRASH && t.title != "Trash"
        back.visibility = if (inside) View.VISIBLE else View.GONE
        title.textSize = if (inside) 18f else 22f
        title.typeface = if (inside) Typeface.DEFAULT_BOLD else Ui.serif()
        metaChanged()
        dockChanged()
    }

    /** The size and the number of files of the page on screen. */
    fun metaChanged() {
        val m = tabs[page]?.meta()
        metaBox.visibility = if (m == null) View.GONE else View.VISIBLE
        if (m != null) { metaSize.text = m.first; metaCount.text = m.second }
    }

    /** The switches of auto delete, for Home and for their own page: worked out again after a change. */
    fun readAuto() { if (::auto.isInitialized) auto.read() }
    /** What auto delete can be switched on for on the Phone page (0) or the WhatsApp page (1); null while it is not known yet. */
    fun autoList(page: Int): List<AutoTab.Entry>? = if (::auto.isInitialized) auto.of(page) else null

    fun dockChanged() {
        val t = tabs[page] ?: return // still building
        val l = t.dock()
        pills.show(l)
        kit.room(t.view, l.isNotEmpty(), panel.up)
    }

    private fun showBell() {
        val n = Feed.unread(this)
        badge.text = if (n > 99) "99+" else n.toString()
        badge.visibility = if (n > 0) View.VISIBLE else View.GONE
        (badge.parent as View).contentDescription = if (n > 0) "Activity, $n new" else "Activity"
    }

    /** One part of the storage or one rule: its categories, or the calls, apps or trash page. */
    fun openKind(key: String) {
        when (key) {
            Stock.CALLS -> go(Page.CALLS)
            Stock.TRASH -> root(Page.TRASH)
            Stock.OTHER -> go(Page.APPS)
            else -> if (Groups.mode(this, key).let { it == null || it == Groups.ALL }) openGroup(key, null) else { fileKey = key; groups.open(key); go(Page.GROUPS) }
        }
    }

    /** Another way to look at the same part ("All", "Folder"): takes the place of the page on screen, so Back leaves both. */
    fun openMode(key: String, mode: String) {
        Groups.setMode(this, key, mode)
        fileKey = key
        fileGroup = null
        val p = if (mode == Groups.ALL) Page.FILES else Page.GROUPS
        if (p == Page.FILES) files.open(key, null) else groups.open(key)
        trail.remove(p)
        trail.remove(page)
        open(p)
    }

    /** The files of one category; [group] null = all of them. */
    fun openGroup(key: String, group: String?) {
        fileKey = key
        fileGroup = group
        files.open(key, group)
        go(Page.FILES)
    }

    // ================================================================= start

    /** Connects to the backend from frontend/.env on its own; there is no setup screen. */
    private fun connect(autoNow: Boolean) {
        val app = applicationContext
        Thread {
            try {
                Backend.ensureConnected(app)
                val p = prefs()
                // Phones registered before settings sync existed send theirs once.
                var restored = false
                if (!p.getBoolean("settings_synced", false)) {
                    restored = ServerSync.pullOrPushSettings(app)
                    p.edit().putBoolean("settings_synced", true).apply()
                }
                // Settings that came back from the server are the user's own: a kind switched off stays off.
                if (autoNow && !restored) ServerSync.pushSettings(app)
                ServerSync.flush(app)
                try { Cloud.check(app) } catch (e: Exception) { CleanLog.add("CLOUD: not asked (${e.javaClass.simpleName}: ${e.message})") }
                runOnUiThread { if (!isDestroyed) { home.showSchedule(); home.showCats(); tabs[Page.SETTINGS]?.update(); replan() } }
            } catch (e: Exception) {
                CleanLog.add("server not reachable yet (${e.javaClass.simpleName}: ${e.message}); will retry on scan")
            }
            runOnUiThread { settled = true; autoNotice() }
        }.start()
    }

    /** The server has answered (or cannot be reached): the settings on this phone are final. */
    private var settled = false
    private var notice: AlertDialog? = null

    /**
     * Shown once, when the automatic clean is on: what it does, with a way out. Not before access is
     * given: it would cover the Allow button on Home.
     */
    private fun autoNotice() {
        if (!settled || notice != null || isFinishing || isDestroyed || !allFiles() || !galleryOk()) return
        val on = Rules.load(this).map { it.category }
        if (on.isEmpty() || Scheduler.freq(this) == Scheduler.Freq.OFF || Rules.dryRun(this) || prefs().getBoolean("auto_seen", false)) return
        notice = AlertDialog.Builder(this)
            .setTitle("Automatic clean is on")
            .setMessage(
                "Swift moves these photos to the trash by itself:\n\n" +
                    on.joinToString("\n") { "•  ${Rules.TRASHABLE[it]}" } +
                    "\n\nThey stay in the trash for 7 days, where you can restore them, and are then deleted for good. " +
                    "Camera photos, ID cards, documents and personal photos are never moved.",
            )
            .setPositiveButton("OK", null)
            .setNegativeButton("Turn off") { _, _ ->
                Scheduler.plan(this, Scheduler.Freq.OFF)
                CleanLog.add("automatic clean turned off")
                home.showSchedule()
                ServerSync.pushSettings(this)
            }
            .setOnDismissListener { prefs().edit().putBoolean("auto_seen", true).apply() }
            .show()
    }

    /** Files left for the cloud or came back from it, or the account changed. */
    private val cloudTold = { changed: Set<String> ->
        if (!Cloud.running) Cloud.news(panel = true)?.let { toast(it) }
        val gone = changed.filterTo(HashSet()) { Cloud.far(it) != null }
        val s = snap
        // What went to the cloud leaves the lists at once, what came back is in them; the phone's files are read again when all is done.
        if (changed.isNotEmpty() && s != null) numbers(s.without(gone, 0).with(Cloud.returned), plan?.filter { it.item.path !in gone })
        else if (page in setOf(Page.FILES, Page.CALLS, Page.GROUPS, Page.AUDIO_KINDS, Page.DOC_KINDS, Page.CLOUD)) tabs[page]?.update()
        dockChanged()
        if (changed.isNotEmpty() && !Cloud.running) refresh()
    }

    private val googleTold: () -> Unit = {
        home.googleChanged()
        if (page == Page.GOOGLE) { google.update(); titleChanged() }
    }

    /** The phone's files change while the app is open: the lists and the numbers follow by themselves. */
    private val live by lazy { Live(this, space = { home.freeChanged(it) }, busy = { reading || Cloud.running || leaving.isNotEmpty() }, fresh = true) { refresh() } }
    /** An app was installed, updated or removed. */
    private val appsChanged = object : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { apps.changed(); refresh() } }

    override fun onStart() {
        super.onStart()
        live.start()
        val of = android.content.IntentFilter().apply { addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED); addDataScheme("package") }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(appsChanged, of, RECEIVER_NOT_EXPORTED) else registerReceiver(appsChanged, of)
        Feed.onChange = { showBell(); if (page == Page.ACTIVITY) activity.show() }
        Scans.onChange = { ended -> home.showScans(); if (ended) refresh() else dockChanged() }
        Cleaner.onDone = { home.showSchedule(); refresh() }
        Cloud.listeners.add(cloudTold)
        Google.listeners.add(googleTold)
        googleTold()
        TwinScan.onChange = { home.showTwins(); if (page == Page.TWINS) twins.update() }
        // Puts the alarm back if the phone dropped it. A run that was missed or cut off is made up for now.
        if (allFiles()) {
            if (Scheduler.ensure(this) && !Cleaner.running) {
                prefs().edit().putBoolean("phone_stops", true).putBoolean("strong_alarm", true).apply() // Home says what to switch on in the phone's settings
                Cleaner.start(this, late = true)
            }
            CleanJob.tidy(this)
            val app = applicationContext
            Thread { Engine.purge(app) }.start()
        }
    }

    override fun onStop() {
        live.stop()
        unregisterReceiver(appsChanged)
        Feed.onChange = null
        Scans.onChange = null
        Cleaner.onDone = null
        TwinScan.onChange = null
        Cloud.listeners.remove(cloudTold)
        Google.listeners.remove(googleTold)
        Feed.open = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        Feed.open = page == Page.ACTIVITY
        val gone = ViewerActivity.takeGone()
        if (gone.isNotEmpty()) { // files deleted in the viewer leave the lists at once
            sheets.close()
            if (reading) readAgain = true
            // Some of them went to the cloud and back in there.
            val here = gone.keys.filterTo(HashSet()) { java.io.File(it).isFile }
            snap?.let { numbers(it.without(gone.keys - here, gone.values.sum()).with(Cloud.returned.only(here)), plan?.filter { p -> p.item.path !in gone }) }
        }
        tabs[page]?.shown()
        apps.resumed()
        Cloud.wake(this)
        showBell()
        refresh()
        // Back from the All files access page: ask once for what is left (notifications).
        if (prefs().getBoolean("ask_more", false)) {
            prefs().edit().remove("ask_more").apply()
            if (allFiles() && !notifOk() && !prefs().getBoolean("runtime_asked", false)) return requestRuntimePerms()
        }
        autoNotice()
    }

    // =============================================================== numbers

    private var reading = false
    private var readAgain = false

    /** Reads the phone's files again in the background, then updates every page. */
    fun refresh() {
        if (reading) { readAgain = true; return }
        reading = true
        val before = planNo
        val app = applicationContext
        Thread {
            val s = try { Stock.load(app) } catch (e: Exception) { CleanLog.add("STORAGE: ${e.javaClass.simpleName}: ${e.message}"); null }
            val p = s?.let { try { Stock.plan(app, it) } catch (e: Exception) { CleanLog.add("PLAN: ${e.javaClass.simpleName}: ${e.message}"); null } }
            runOnUiThread {
                reading = false
                if (isDestroyed) return@runOnUiThread
                if (readAgain) { readAgain = false; refresh(); return@runOnUiThread } // files changed meanwhile
                if (s != null) numbers(if (leaving.isEmpty()) s else s.without(leaving, 0), p?.filter { it.item.path !in leaving })
                if (planNo != before) replan() // a switch changed while reading
            }
            readBackup(app)
        }.start()
    }

    /** A backup WhatsApp saved since the last time: read it, then show the new names. */
    private fun readBackup(app: Context) {
        if (!allFiles() || !WaBackup.hasKey(app)) return
        WaBackup.schedule(app)
        val r = try { WaBackup.runIfNew(app) } catch (e: Exception) { CleanLog.add("WHATSAPP BACKUP: ${e.javaClass.simpleName}"); null }
        if (r != null && r.named > 0) runOnUiThread { if (!isDestroyed) refresh() }
    }

    private fun numbers(s: Stock.Snapshot, p: List<Stock.Planned>?) {
        snap = s
        plan = p
        lastSnap = s
        lastPlan = p
        for (t in tabs.values) t.update()
        auto.read()
        titleChanged()
        readNew(s)
        // Duplicates: new files are compared by themselves once the page was opened.
        if (TwinScan.on(this) && leaving.isEmpty()) TwinScan.look(this, s)
    }

    /**
     * New photos are read by the AI when the app opens, so the categories are complete without a tap
     * on Scan. Only after a first scan by hand (small copies go to the server), and only a few: a big
     * number means that the user stopped a scan.
     */
    private fun readNew(s: Stock.Snapshot) {
        val now = System.currentTimeMillis()
        if (s.labeled == 0 || s.unread.size !in 1..NEW_PHOTOS || Scans.photosRunning || now - lastRead < 30 * 60_000L) return
        lastRead = now
        Scans.photos(this)
    }

    private var planNo = 0

    /** After a switch changed: works out again what the next clean would move. */
    fun replan() {
        val no = ++planNo
        val s = snap ?: return
        val app = applicationContext
        Thread {
            val p = try { Stock.plan(app, s) } catch (_: Exception) { null }
            runOnUiThread {
                if (isDestroyed || no != planNo) return@runOnUiThread
                if (snap !== s) return@runOnUiThread replan() // the files changed meanwhile
                plan = p
                lastPlan = p
                dockChanged()
            }
        }.start()
    }

    /** Switches one kind of photo on or off for the automatic clean. */
    fun setKind(kind: String, on: Boolean) {
        val left = Rules.load(this).filter { it.category != kind }
        val rules = if (on) left + Rules.Rule(kind, ServerSync.minConfPct(this) / 100.0) else left
        Rules.save(this, rules)
        CleanLog.add("rules saved: ${rules.joinToString { it.category }.ifEmpty { "(none)" }}")
        ServerSync.pushSettings(this)
        replan()
    }

    /**
     * Deletes files with one tap: to the Trash, with Undo and without a question. With [all] files of a
     * part or category, camera files stay, those that look important are kept too (unless it has no others),
     * and the message says so. Only without the Trash there is a question. [done] runs once they are on their way.
     * [what] is the part for the history, which also goes to the server; [name] is only shown (it can be
     * the name of a chat).
     */
    fun askMove(files: List<Stock.Item>, what: String, all: Boolean, name: String? = null, /** For good, whatever Settings say. */ forever: Boolean = false, done: () -> Unit = {}) {
        val can = files.filter { !it.stays && !(all && it.camera) }
        if (can.isEmpty()) return toast(if (files.isEmpty()) "Nothing to delete" else if (files.any { it.camera }) "Tick camera files to delete them" else "Files on the SD card cannot go to the Trash")
        val normal = can.filter { it.read != WaAuto.Read.IMPORTANT }
        val risky = can.size - normal.size
        fun trash() {
            val go = if (all && normal.isNotEmpty()) normal else can
            val camera = if (go.size > 1) go.count { it.camera } else 0
            move(go, what, note = if (go.size < can.size) ". ${Ui.count(can.size - go.size, "important file")} kept" else if (camera > 0) ", with ${Ui.count(camera, "camera file")}" else "")
            done()
        }
        if (!forever && !Engine.direct(this)) return trash()
        val msg = StringBuilder("${Ui.size(can.sumOf { it.size })} will be deleted from the phone for good. This cannot be undone.")
        if (risky > 0) msg.append("\n\n${Ui.count(risky, "file")} of these look like ID cards, important papers or photos of people.")
        val unread = can.count { it.read == WaAuto.Read.NOT_YET }
        if (unread > 0) msg.append("\n\nThe AI has not read ${Ui.count(unread, "file")} yet, so Swift cannot tell if they are important.")
        val camera = files.count { it.camera && !it.stays }
        if (camera > 0) msg.append("\n\n${Ui.count(camera, "camera file")} ${if (all) "will stay" else if (camera == 1) "is among them" else "are among them"}.")
        AlertDialog.Builder(this)
            .setTitle((if (name != null) "$name: delete" else "Delete") + " ${if (all && can.size > 1) "all " else ""}${Ui.count(can.size, "file")} forever?")
            .setMessage(msg.toString())
            .setPositiveButton("Delete forever") { _, _ -> move(can, what, forever = true); done() }
            .setNeutralButton("Move to Trash") { _, _ -> trash() }
            .setNegativeButton("Cancel", null).show()
    }

    /** What the "To cloud" button of a page does; null when none of its files can go there. */
    fun toCloud(files: List<Stock.Item>, done: () -> Unit = {}): (() -> Unit)? =
        if (Cloud.offers(this, files)) ({ Cloud.send(this, files, { toast(it) }, done) }) else null

    /**
     * The buttons for ticked files: always the cloud next to delete, for those that may go (a long press deletes for good, after a question).
     * [sent]: they are on their way.
     */
    fun tickedDock(ticked: List<Stock.Item>, what: String, sent: () -> Unit): List<Pill> {
        val del = ticked.filter { !it.stays }
        val up = toCloud(ticked, sent)
        val out = ArrayList<Pill>()
        if (up != null) out.add(Pill(Cloud.label(ticked), R.drawable.ic_cloud, tap = up))
        if (del.isNotEmpty()) out.add(Pill("Delete · ${kit.fmt(del.size)}", R.drawable.ic_trash, red = true, hold = { askMove(del, what, all = false, forever = true, done = sent) }) { askMove(del, what, all = false, done = sent) })
        return out
    }

    /** Files on their way out: they are gone from every list at once, also from one that is being read meanwhile. */
    private val leaving = HashSet<String>()

    /**
     * Moves files to the trash and offers Undo, or deletes them for good ([forever]). The lists and the numbers change
     * at once; the files follow in the background. [note] is added to the message. [keep]: files the automatic clean
     * must leave alone from now on.
     */
    fun move(items: List<Stock.Item>, what: String, keep: List<Stock.Item> = emptyList(), forever: Boolean = false, note: String = "") {
        val old = snap
        val oldPlan = plan
        val app = applicationContext
        val paths = items.mapTo(HashSet()) { it.path }
        val kept = keep.mapTo(HashSet()) { it.path }
        leaving.addAll(paths)
        if (reading) readAgain = true // that reading still has the moved files
        if (old != null) numbers(old.without(paths, if (forever) 0 else items.sumOf { it.size }), oldPlan?.filter { it.item.path !in paths && it.item.path !in kept })
        val after = snap
        val batch = java.util.concurrent.atomic.AtomicReference<Engine.Batch?>()
        if (items.isEmpty()) toast("${Ui.count(kept.size, "file")} kept")
        else if (!forever) toast("${Ui.count(items.size, "file")} moved to Trash$note", "Undo") {
            // Back in the lists at once, too.
            if (old != null && snap === after) numbers(old, oldPlan)
            behind({ batch.get()?.let { Engine.restoreItems(app, it.items, keep = false) } ?: (0 to 0) }) { (n, failed) ->
                CleanLog.add("UNDO: $n files back, failed=$failed")
                if (reading) readAgain = true
                toast("${Ui.count(n, "item")} restored" + if (failed > 0) ", $failed could not be" else "")
                if (failed > 0 || snap !== old) refresh()
                // The phone's file list needs a moment to see them again.
                main.postDelayed({ if (!isDestroyed) refresh() }, 2500)
            }
        }
        behind({
            Engine.keep(app, keep)
            if (items.isNotEmpty()) batch.set(items.map { it.file to it.kind }.let { if (forever) Engine.deleteChosen(app, it, what) else Engine.moveChosen(app, it, what) })
        }, { leaving.removeAll(paths); if (reading) readAgain = true }) {
            val b = batch.get()
            if (b == null) return@behind refresh()
            if (forever) toast("${Ui.count(b.moved, "item")} deleted, ${Ui.size(b.bytes)} freed" + if (b.failed > 0) ". ${b.failed} could not be deleted" else "")
            else if (b.failed > 0) toast("${Ui.count(b.moved, "file")} moved to Trash, ${b.failed} could not be")
            if (b.failed > 0) refresh() // those are back in the lists
            if (page == Page.TRASH) tabs[Page.TRASH]?.update()
        }
    }

    // ================================================================= tools

    /**
     * Runs [job] off the main thread while the screen already shows how it will be: no loading circle. One after the
     * other, in the order they were asked for. [always] runs before [done], and also when it went wrong.
     */
    fun <T> behind(job: () -> T, always: () -> Unit = {}, done: (T) -> Unit) = Bin.queue.execute {
        val r = try { Result.success(job()) } catch (e: Exception) { Result.failure(e) }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            always()
            r.onSuccess(done).onFailure {
                CleanLog.add("ERROR ${it.javaClass.simpleName}: ${it.message}")
                toast("That did not work: ${it.message ?: it.javaClass.simpleName}")
                refresh()
            }
        }
    }

    /** Runs [job] off the main thread behind the loading circle, then [done] with its result. */
    fun <T> work(job: () -> T, /** Says itself what went wrong. */ failed: ((Throwable) -> Unit)? = null, done: (T) -> Unit) {
        working++
        loading.visibility = View.VISIBLE
        Thread {
            val r = try { Result.success(job()) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (--working == 0) loading.visibility = View.GONE
                r.onSuccess(done).onFailure {
                    CleanLog.add("ERROR ${it.javaClass.simpleName}: ${it.message}")
                    if (failed != null) failed(it) else toast("That did not work: ${it.message ?: it.javaClass.simpleName}")
                }
            }
        }.start()
    }

    /** Like [work], for requests to Google; what goes wrong is said in plain words. [quiet]: without the loading circle. */
    fun <T> google(job: () -> T, quiet: Boolean = false, always: () -> Unit = {}, done: (T) -> Unit) {
        if (!quiet) { working++; loading.visibility = View.VISIBLE }
        Thread {
            val r = try { Result.success(job()) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (!quiet && --working == 0) loading.visibility = View.GONE
                r.onSuccess(done).onFailure {
                    CleanLog.add("GOOGLE: ${it.javaClass.simpleName} ${(it as? GoogleApi.Problem)?.message.orEmpty()}")
                    toast(Google.plain(it))
                }
                always()
            }
        }.start()
    }

    /** The dark strip above the bottom bar, for 4 seconds; longer with something to tap or much to read. */
    fun toast(msg: String, link: String? = null, onLink: () -> Unit = {}) {
        toastText.text = msg
        toastLink.visibility = if (link == null) View.GONE else View.VISIBLE
        toastLink.text = link
        toastLink.setOnClickListener { toastGone(); onLink() }
        (toastBox.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp((if (pills.view.visibility == View.VISIBLE) 148 else 88) + if (panel.up) CloudPanel.HIGH else 0)
        main.removeCallbacks(hideToast)
        toastBox.visibility = View.VISIBLE
        toastBox.alpha = 0f
        toastBox.translationY = dp(10).toFloat()
        toastBox.animate().alpha(1f).translationY(0f).setDuration(250).withEndAction(null).start()
        main.postDelayed(hideToast, if (link != null) 8000 else if (msg.length > 60) 6000 else 4000)
    }

    private fun toastGone() {
        main.removeCallbacks(hideToast)
        if (toastBox.visibility != View.VISIBLE) return
        toastBox.animate().alpha(0f).setDuration(200).withEndAction { toastBox.visibility = View.GONE }.start()
    }

    fun hideKeyboard() {
        val v = currentFocus ?: return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    fun openPhotos(group: String?) {
        if (!galleryOk()) return needs("photos")
        startActivity(Intent(this, PhotosActivity::class.java).putExtra(PhotosActivity.EXTRA_GROUP, group))
    }

    fun openWhatsApp(folder: Int) {
        if (!allFiles()) return needs("All files access")
        startActivity(Intent(this, WhatsAppActivity::class.java).putExtra(WhatsAppActivity.EXTRA_SHOW, folder))
    }

    /** The files of one WhatsApp chat. */
    fun openChat(name: String) = startActivity(Intent(this, WhatsAppActivity::class.java).putExtra(WhatsAppActivity.EXTRA_CHAT, name))

    /** The files or mails of one part of the Google account. */
    fun openGoogle(p: Google.Part) { google.open(p); go(Page.GOOGLE) }

    /** The list of everything auto delete can do, with its search. */
    fun searchAuto() { go(Page.AUTO); auto.search() }

    /** Shows [f] on the whole screen; swiping goes through [list]. */
    fun view(list: List<Stock.Item>, f: Stock.Item, what: String) = ViewerActivity.open(this, list, list.indexOf(f), what)

    /** Auto delete does nothing without the schedule: offers to switch it on. */
    fun needSchedule(done: () -> Unit = {}) {
        if (Scheduler.freq(this) != Scheduler.Freq.OFF) return
        AlertDialog.Builder(this)
            .setTitle("Switch on the schedule?")
            .setMessage("Auto delete runs with the schedule, and that is off. Swift can clean every day at ${kit.clock(Scheduler.minute(this))}.")
            .setPositiveButton("Switch on") { _, _ -> home.schedule(Scheduler.Freq.DAILY); done() }
            .setNegativeButton("Not now", null).show()
    }

    /**
     * Auto delete of documents needs the AI to read the new ones each night, or it could not tell the
     * important ones. That sends their words to the server, so it is said once before the first switch.
     */
    fun docsAtNight(types: Collection<String>, go: () -> Unit, no: () -> Unit = {}) {
        if (types.none { it == Stock.DOCS || it == AutoRules.WA_DOCS } || Rules.docsAtNight(this)) return go()
        AlertDialog.Builder(this)
            .setTitle("New documents are read by the AI")
            .setMessage(DOCS_AT_NIGHT + "\n\nImportant papers and ID cards always stay.")
            .setPositiveButton("OK, turn on") { _, _ -> Rules.setDocsAtNight(this); go() }
            .setNegativeButton("Cancel") { _, _ -> no() }
            .setOnCancelListener { no() }.show()
    }

    fun scanPhotos() {
        if (!galleryOk()) return needs("photos")
        Scans.photos(this)
    }

    fun scanDocs() {
        if (!allFiles()) return needs("All files access")
        Scans.docs(this)
    }

    private fun needs(what: String) {
        root(Page.SETTINGS)
        toast("Allow $what here first")
    }

    // =========================================================== permissions

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun allFiles() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)

    fun batteryOk() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    fun notifOk() = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
    /** Android 11+: All files access covers photos and audio as well (MediaProvider.checkCallingPermissionGlobal). */
    private fun filesCoverMedia() = Build.VERSION.SDK_INT >= 30 && allFiles()
    fun galleryOk() = filesCoverMedia() || granted(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
    fun audioOk() = filesCoverMedia() || granted(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE)

    fun requestAllFiles() {
        if (Build.VERSION.SDK_INT >= 30) {
            prefs().edit().putBoolean("ask_more", true).apply()
            // Some tablets have no page for one app, only the list of all apps.
            for (i in listOf(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")), Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))) {
                try { return startActivity(i) } catch (_: Exception) {}
            }
            toast("Open Settings, Special app access, All files access, Swift")
        } else {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
    }

    /** Opens a page of the phone's Settings. */
    private fun settings(action: String) {
        try { startActivity(Intent(action, Uri.parse("package:$packageName"))) } catch (_: Exception) { toast("Open this in your phone's Settings, Apps, Swift") }
    }

    @android.annotation.SuppressLint("BatteryLife")
    fun requestBattery() = settings(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
    /** The phone's own page about Swift: battery and auto launch are set there, and differently on every make. */
    fun appInfo() = settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    fun requestExact() { if (Build.VERSION.SDK_INT >= 31) settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }

    /** Contacts, only to show saved names in the WhatsApp lists. */
    fun requestContacts() {
        // After "Don't allow" twice Android shows no question any more: open App info instead.
        if (prefs().getBoolean("contacts_asked", false) && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)) {
            android.widget.Toast.makeText(this, "Open Permissions › Contacts › Allow", android.widget.Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), CONTACTS)
    }

    /** Asks for what is still missing, photos first: without them nothing can be sorted. */
    fun requestRuntimePerms() {
        val new = Build.VERSION.SDK_INT >= 33
        val missing = listOfNotNull(
            (if (new) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE).takeIf { !galleryOk() },
            Manifest.permission.READ_MEDIA_AUDIO.takeIf { new && !audioOk() },
            Manifest.permission.POST_NOTIFICATIONS.takeIf { new && !notifOk() },
        )
        if (missing.isEmpty()) return
        // After "Don't allow" twice Android shows no question any more, and the button would do nothing: open App info.
        if (prefs().getBoolean("runtime_asked", false) && !shouldShowRequestPermissionRationale(missing.first())) {
            android.widget.Toast.makeText(this, if (galleryOk()) "Turn on Notifications for Swift here" else "Open Permissions and allow photos, music and notifications", android.widget.Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        requestPermissions(missing.toTypedArray(), RUNTIME)
    }

    @Deprecated("The newer way needs a library")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            UNINSTALL -> apps.uninstalled()
            CLEAR_CACHE -> apps.cacheAnswered(resultCode == RESULT_OK)
            GOOGLE -> Google.answered(this, data) { home.googleSays(it) }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CONTACTS && grantResults.isNotEmpty()) prefs().edit().putBoolean("contacts_asked", true).apply()
        if (requestCode == RUNTIME && grantResults.isNotEmpty()) prefs().edit().putBoolean("runtime_asked", true).apply()
        tabs[page]?.shown()
        refresh()
    }

    companion object {
        private const val RUNTIME = 1
        private const val CONTACTS = 9
        const val UNINSTALL = 11
        const val CLEAR_CACHE = 12
        const val GOOGLE = 13
        private const val EXTRA_PAGE = "page"

        /** The main screen with [p] open, from anywhere. */
        fun at(ctx: Context, p: Page): Intent = Intent(ctx, MainActivity::class.java).putExtra(EXTRA_PAGE, p.name).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        /** So many unread photos are taken for new ones and read without asking. */
        private const val NEW_PHOTOS = 300
        private var lastRead = 0L
        const val DOCS_AT_NIGHT = "For this, Swift has new documents read before each cleanup, so it knows which ones are important. " +
            "Their words go to the Swift server and its AI; long numbers such as account or ID numbers are masked on the phone first."
        /** Kept while the app runs, so a rebuilt screen (light to dark) is filled at once. */
        private var lastSnap: Stock.Snapshot? = null
        private var lastPlan: List<Stock.Planned>? = null
        /** The main screen that is open now. */
        private var open: java.lang.ref.WeakReference<MainActivity>? = null
    }
}
