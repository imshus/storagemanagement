package com.sift.clean

import android.app.Activity
import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * WhatsApp files by chat: one row per person or group (the most storage on top). Inside each the files are
 * in categories (file type, then what the AI says; a group also by sender), and each file shows who
 * sent it ("Sent by Rahul in Family"). Names come from WhatsApp notifications
 * (see WhatsApp.kt), so only files received after Notification access was turned on have one.
 */
class WhatsAppActivity : Activity() {

    companion object {
        private const val CONTACTS = 9
        const val EXTRA_CHAT = "chat"
        /** Opens one folder: GROUPS or PEOPLE. */
        const val EXTRA_SHOW = "show"
        const val GROUPS = 1
        const val PEOPLE = 2
        /** Kept while the app runs, so a chat opened again shows its kinds at once. */
        private var lastTags: Map<String, String>? = null
    }

    class Chat(val key: String, val files: List<WhatsApp.WaFile>) {
        val isGroup: Boolean = files.any { it.isGroup }
        val name: String get() = key
        val auto: String get() = WaAuto.key(key, isGroup)
        val bytes: Long = files.sumOf { it.size }
        val last: Long = files.maxOfOrNull { it.modified } ?: 0L
    }

    private var all: List<WhatsApp.WaFile> = emptyList()
    private var chats: List<Chat> = emptyList()
    private var shownChats: List<Chat> = emptyList()
    private var shown: List<WhatsApp.WaFile> = emptyList()
    private var chat: String? = null
    /** The categories open inside the chat, e.g. "t:image", "k:food" (see FileGroups.chatSplit). */
    private val path = ArrayList<String>()
    private var bySender = false
    /** What the AI says each photo and document is, by path; null until it has been read. */
    private var tags: Map<String, String>? = lastTags
    private val selected = HashSet<String>()
    private var chatSort = 0
    private var fileSort = 0
    private val chatSorts = listOf("Largest first", "Smallest first", "Latest file first", "Name A to Z")
    private val fileSorts = listOf("Largest first", "Smallest first", "Newest first", "Oldest first")

    private lateinit var status: TextView
    private lateinit var accessBox: LinearLayout
    private lateinit var addNames: List<View>
    private lateinit var allBtn: Button
    private lateinit var kit: Kit
    private lateinit var cats: CardList<Cat, GroupRow>
    private lateinit var catTotal: Kit.Total
    private lateinit var catBar: SplitBar
    private lateinit var catSeg: Seg
    private var catMax = 1L
    /** Files of the open chat are listed, not its categories. */
    private var listing = false

    /** One category of the open chat. */
    private class Cat(val id: String, val name: String, val icon: Int, val color: Int, val files: List<WhatsApp.WaFile>) { val bytes = files.sumOf { it.size } }
    private lateinit var contactsBox: TextView
    /** Chats with auto delete on. */
    private var autoOn: Set<String> = emptySet()
    private lateinit var chatAuto: LinearLayout
    private lateinit var chatToggle: Toggle
    private lateinit var accessText: TextView
    private lateinit var search: EditText
    private lateinit var sortSpinner: Spinner
    private lateinit var chatBar: LinearLayout
    private lateinit var showBar: LinearLayout
    /** 0 = the two folders, else the open folder (GROUPS or PEOPLE). */
    private var show = 0
    private lateinit var heading: TextView
    /** The two folders are on screen (searching lists matching groups and people instead). */
    private val atFolders: Boolean get() = chat == null && show == 0 && search.text.isBlank()
    private lateinit var chatInfo: TextView
    private lateinit var list: ListView
    private lateinit var emptyText: TextView
    private lateinit var bottom: LinearLayout
    private lateinit var trashBtn: Button
    private lateinit var foreverBtn: Button
    private val chatAdapter = ChatAdapter()
    private val fileAdapter = FileAdapter()
    private val folderAdapter = FolderAdapter()

    private val pool = Executors.newFixedThreadPool(3)
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        chat = intent.getStringExtra(EXTRA_CHAT)
        show = intent.getIntExtra(EXTRA_SHOW, 0)
        val prefs = getSharedPreferences("clean", Context.MODE_PRIVATE)
        chatSort = prefs.getInt("wa_chat_order", 0).coerceIn(0, chatSorts.size - 1)
        fileSort = prefs.getInt("wa_file_order", 0).coerceIn(0, fileSorts.size - 1)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        heading = text("WhatsApp", 24f, Ui.INK, bold = true).also { head.addView(Ui.header(this, it)) }
        status = text("Reading WhatsApp folders…", 13f, Ui.MUTED).also { head.addView(it) }

        val fromBackup = button("Names from WhatsApp backup", true) { startActivity(Intent(this, WaBackupActivity::class.java)) }
        val fromChat = button("Add names from a chat", false) { startActivity(Intent(this, ChatImportActivity::class.java)) }
        addNames = listOf(fromBackup, fromChat)
        head.addView(fromBackup, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        head.addView(fromChat, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        // Names new files by itself once Notification access is on.
        accessBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(this@WhatsAppActivity, Ui.SOFT, 16)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { askAccess() }
        }
        accessText = text("", 12f, Ui.INK).also { accessBox.addView(it) }
        head.addView(accessBox, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        // Numbers become the names saved in the phone's contacts.
        contactsBox = text("", 13f, Ui.ACCENT, bold = true).apply {
            background = Ui.shape(this@WhatsAppActivity, Ui.SOFT, 16, Ui.ACCENT)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            setOnClickListener { askContacts() }
        }
        head.addView(contactsBox, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        search = EditText(this).apply {
            hint = "Search person, group or file name"
            textSize = 14f
            setSingleLine(true)
            background = Ui.shape(this@WhatsAppActivity, Ui.CARD, 14, Ui.LINE)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = applyFilter()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        head.addView(search, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        showBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        showBar.addView(button("‹ Groups and People", false) { openFolder(0) }, weight())
        head.addView(showBar, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        sortSpinner = Spinner(this)
        head.addView(sortSpinner, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        chatBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(this@WhatsAppActivity, Ui.SOFT, 16)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        chatInfo = text("", 13f, Ui.INK).also { chatBar.addView(it) }
        chatAuto = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(4)) }
        chatAuto.addView(text("Auto delete this chat", 14f, Ui.INK, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
        chatToggle = Toggle(this).also { chatAuto.addView(it) }
        chatBar.addView(chatAuto)
        allBtn = button("Select all", false) { shown.forEach { selected.add(it.path) }; selectionChanged() }
        chatBar.addView(allBtn, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        head.addView(chatBar, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        root.addView(head)

        emptyText = text("", 14f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        root.addView(emptyText, LinearLayout.LayoutParams(MATCH, WRAP))
        list = ListView(this).apply {
            divider = null
            setOnItemClickListener { _, _, pos, _ ->
                if (atFolders) openFolder(pos + 1) else if (chat == null) openChat(shownChats[pos]) else toggle(shown[pos])
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                if (atFolders) openFolder(pos + 1) else if (chat == null) openChat(shownChats[pos]) else details(shown[pos])
                true
            }
        }
        root.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(buildCategories(), LinearLayout.LayoutParams(MATCH, 0, 1f))

        bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
            setBackgroundColor(Ui.CARD)
        }
        trashBtn = button("Move to trash", true) { confirmRemove(forever = false) }.also { bottom.addView(it, weight()) }
        foreverBtn = button("Delete forever", true) { confirmRemove(forever = true) }.apply {
            background = Ui.shape(this@WhatsAppActivity, Ui.BAD_FILL, 16)
        }.also { bottom.addView(it, weight()) }
        root.addView(bottom)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        accessBox.visibility = if (WhatsApp.hasReader && chat == null) View.VISIBLE else View.GONE
        val on = WhatsApp.accessOn(this)
        accessText.text = if (on) "✓ New files get their sender automatically (Notification access is on)."
        else "Name new files automatically: turn on Notification access for Swift (tap here)."
        accessText.setTextColor(if (on) Ui.GOOD else Ui.ACCENT)
        accessBox.isClickable = !on
        load()
    }

    private fun askContacts() {
        val p = getSharedPreferences("clean", Context.MODE_PRIVATE)
        // After "Don't allow" twice Android shows no question any more: open App info instead.
        if (p.getBoolean("contacts_asked", false) && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)) {
            toast("Open Permissions › Contacts › Allow")
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Show names instead of numbers")
            .setMessage(
                "WhatsApp's backup has phone numbers, not the names you saved. With Contacts allowed, Swift shows the saved name.\n\n" +
                    "Contacts are only read on this phone. They are not saved by Swift and never uploaded.",
            )
            .setPositiveButton("Continue") { _, _ ->
                requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), CONTACTS)
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != CONTACTS || grantResults.isEmpty()) return
        getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putBoolean("contacts_asked", true).apply()
        load()
    }

    private fun askAccess() {
        AlertDialog.Builder(this)
            .setTitle("Name new files automatically")
            .setMessage(
                "Swift reads WhatsApp notifications (\"Rahul: 📷 Photo\") to note which person or group sent each new file. " +
                    "Message text is never saved and nothing is uploaded. Files that arrive after you turn it on get a name; " +
                    "chats that are open or muted show no notification.\n\n" +
                    "Settings opens: tap Swift, switch it on, Allow.\n\n" +
                    "If Android says \"Restricted setting\": tap App info here, ⋮ (top right), Allow restricted settings, then try again.",
            )
            .setPositiveButton("Turn on") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) { toast("Open Settings › Notification access") }
            }
            .setNeutralButton("App info") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    @Deprecated("Back closes an open chat first")
    override fun onBackPressed() {
        when {
            chat != null && path.isNotEmpty() -> closeCategory()
            chat != null && !intent.hasExtra(EXTRA_CHAT) -> closeChat()
            chat == null && show != 0 && !intent.hasExtra(EXTRA_SHOW) -> openFolder(0)
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    // ----------------------------------------------------------- pictures

    private fun hasPicture(w: WhatsApp.WaFile) = w.kind == "image" || w.kind == "video" || w.kind == "sticker"

    /**
     * A small picture of the file, at most [px] on its long side. Read from the file itself, so it
     * also works for WhatsApp folders that are hidden from the gallery.
     */
    private fun picture(w: WhatsApp.WaFile, px: Int): Bitmap? = try {
        if (w.kind == "video") {
            if (Build.VERSION.SDK_INT >= 29) ThumbnailUtils.createVideoThumbnail(w.file, Size(px, px), null)
            else @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(w.path, MediaStore.Video.Thumbnails.MINI_KIND)
        } else if (Build.VERSION.SDK_INT >= 29 && w.kind == "image") {
            ThumbnailUtils.createImageThumbnail(w.file, Size(px, px), null)
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(w.path, o)
            var s = 1
            while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= px) s *= 2
            BitmapFactory.decodeFile(w.path, BitmapFactory.Options().apply { inSampleSize = s })
        }
    } catch (_: Exception) {
        null
    }

    /** The photo on the whole screen; tap to close. Other files open in their own app. */
    private fun view(w: WhatsApp.WaFile) {
        if (w.kind != "image" && w.kind != "sticker") { open(w); return }
        val img = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = fromText(w)
        }
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        img.setOnClickListener { dialog.dismiss() }
        dialog.setContentView(img)
        dialog.show()
        val px = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        pool.execute {
            val b = picture(w, px)
            runOnUiThread {
                if (b != null) img.setImageBitmap(b)
                else if (dialog.isShowing) { dialog.dismiss(); toast("This photo could not be read") }
            }
        }
    }

    // --------------------------------------------------------------- data

    private fun load() {
        Thread {
            val files = try { WhatsApp.files(this) } catch (e: Exception) { CleanLog.add("WHATSAPP: ${e.message}"); emptyList() }
            val on = WhatsApp.autoOn(this)
            runOnUiThread { autoOn = on; show(files) }
            // What the AI says about photos and documents takes longer to read, so it follows.
            val t = HashMap<String, String>()
            try {
                Engine.catalog(this).second.forEach { t[it.path] = it.group }
                Docs.items(this, Docs.scan(this)).forEach { d -> d.label?.let { t[d.doc.path] = it.kind } }
            } catch (e: Exception) { CleanLog.add("WHATSAPP: kinds: ${e.javaClass.simpleName}") }
            for (w in files) if (w.path !in t) FileGroups.untagged(w.kind, w.path, Docs.isDoc(w.file)).let { if (it.isNotEmpty()) t[w.path] = it }
            runOnUiThread { lastTags = t; if (!isDestroyed) { tags = t; if (chat != null) applyFilter() } }
        }.start()
    }

    private fun show(files: List<WhatsApp.WaFile>) {
        all = files
        selected.retainAll(all.map { it.path }.toSet())
        // Only people and groups are listed; files with no name yet are just counted.
        val numbers = all.filter { it.known }.flatMap { listOfNotNull(if (it.isGroup) null else it.chat, it.sender) }.filter { WaNames.isNumber(it) }.toSet().size
        contactsBox.visibility = if (numbers > 0 && !WaContacts.allowed(this)) View.VISIBLE else View.GONE
        contactsBox.text = "${Ui.count(numbers, "person", "people")} shown as a number. Tap to show the names from your contacts"
        chats = all.filter { it.known }.groupBy { it.chat!! }.map { (k, v) -> Chat(k, v) }
        if (chat != null && chats.none { it.key == chat }) chat = if (intent.hasExtra(EXTRA_CHAT)) chat else null
        applyFilter()
    }

    // -------------------------------------------------------- auto delete

    /** Shows the switch of one chat as it is now and listens to it. */
    private fun bindAuto(t: Toggle, c: Chat) {
        t.onChange = null
        t.checked = c.auto in autoOn
        t.onChange = { on -> if (on) askAuto(t, c) else setAuto(c, false) }
    }

    private fun setAuto(c: Chat, on: Boolean) {
        autoOn = if (on) autoOn + c.auto else autoOn - c.auto
        selectionChanged()
        chats.firstOrNull { it.key == chat }?.let { bindAuto(chatToggle, it) }
        Thread { WhatsApp.setAuto(applicationContext, c.auto, on) }.start()
        CleanLog.add("auto delete ${if (on) "on" else "off"}: one WhatsApp ${if (c.isGroup) "group" else "person"}")
    }

    /** Switching on asks first, with what would go now and what stays. */
    private fun askAuto(t: Toggle, c: Chat) {
        t.isEnabled = false
        Thread {
            val plan = try { WhatsApp.autoPlan(this, c.files, setOf(c.auto)) } catch (e: Exception) { CleanLog.add("WHATSAPP: ${e.javaClass.simpleName}"); null }
            val off = Scheduler.freq(this) == Scheduler.Freq.OFF
            val test = Rules.dryRun(this)
            runOnUiThread {
                t.isEnabled = true
                if (isFinishing || isDestroyed) return@runOnUiThread
                val back = { bindAuto(t, c); selectionChanged() }
                if (plan == null) { toast("Could not check this chat. Try again"); back(); return@runOnUiThread }
                val n = plan.counts
                val unread = n[WaAuto.Verdict.NOT_READ] ?: 0
                AlertDialog.Builder(this)
                    .setTitle("Auto delete: ${c.name}?")
                    .setMessage(
                        "Every automatic clean moves the files you received in this ${if (c.isGroup) "group" else "chat"} to the trash once they are more than 1 day old: " +
                            "photos of people too, videos, voice notes, audio, documents and stickers. You can restore them for 7 days; then they are deleted for good.\n\n" +
                            "Ready to go now: ${Ui.count(plan.go.size, "file")} (${Ui.size(plan.go.sumOf { it.size })})" +
                            (if (unread > 0) "\nWaiting until the AI has read them: $unread" else "") +
                            "\n\nAlways stay: files you sent, ID cards and photos of documents, documents marked Important, and files you restored. " +
                            "Your WhatsApp messages are not touched." +
                            (if (off) "\n\nThe automatic clean is off now: choose a time on Home, under How often." else "") +
                            (if (test) "\n\nTest mode is on (Settings), so nothing is moved until you switch it off." else ""),
                    )
                    .setPositiveButton("Turn on") { _, _ -> setAuto(c, true) }
                    .setNegativeButton("Cancel") { _, _ -> back() }
                    .setOnCancelListener { back() }
                    .show()
            }
        }.start()
    }

    private fun openFolder(which: Int) {
        show = which
        search.setText("")
        applyFilter()
        list.setSelection(0)
    }

    private fun openChat(c: Chat) {
        chat = c.key
        path.clear()
        search.setText("")
        applyFilter()
    }

    private fun closeChat() {
        chat = null
        path.clear()
        selected.clear()
        applyFilter()
    }

    // ------------------------------------------- categories inside a chat

    private fun mine(w: WhatsApp.WaFile) = w.sent || w.sender == "You"

    private fun buildCategories(): View {
        kit = Kit(this)
        val top = kit.column()
        catTotal = kit.total()
        catTotal.small.setTextColor(Ui.ACCENT)
        catTotal.small.typeface = Ui.semi()
        catTotal.small.setPadding(dp(12), dp(10), 0, dp(5))
        catTotal.small.setOnClickListener { openCategory(FileGroups.ALL) }
        top.addView(catTotal.root)
        catBar = SplitBar(this)
        top.addView(catBar, kit.lp(MATCH, dp(12), l = 4, r = 4, b = 14))
        catSeg = Seg(this, listOf("File type", "Sent by")) { i -> bySender = i == 1; applyFilter() }
        top.addView(catSeg, kit.lp(b = 12))
        cats = CardList(kit, { GroupRow(kit, it) }) { h, c ->
            h.show(c.icon, c.color, c.name, Ui.count(c.files.size, "file"), c.bytes, c.bytes.toDouble() / catMax) { openCategory(c.id) }
        }
        cats.header(top)
        cats.start()
        return cats.view
    }

    /** Files ticked in one category are not carried into the next: what the buttons act on is always on screen. */
    private fun openCategory(id: String) {
        selected.clear()
        path.add(id)
        applyFilter()
        list.setSelection(0)
        cats.view.setSelection(0)
    }

    private fun closeCategory() {
        selected.clear()
        path.removeAt(path.size - 1)
        search.setText("")
        applyFilter()
    }

    private fun categories(files: List<WhatsApp.WaFile>, split: String): List<Cat> {
        val doc = path.lastOrNull() == "${FileGroups.BY_TYPE}:document"
        var n = 0
        return files.groupBy { FileGroups.chatValue(split, it.kind, tags?.get(it.path), it.sender, mine(it)) }
            .entries.sortedByDescending { (_, l) -> l.sumOf { it.size } }.map { (v, l) ->
                val unknown = v == FileGroups.UNKNOWN
                val name = catName(split, v)
                when {
                    split == FileGroups.BY_TYPE -> Stock.waKey(v).let { Cat("$split:$v", name, Stock.icon(it), Stock.color(it), l) }
                    split == FileGroups.BY_SENDER -> Cat("$split:$v", name, R.drawable.ic_person, if (unknown) Ui.OTHER else Groups.shade(n++), l)
                    doc -> Cat("$split:$v", name, Groups.docIcon(v), if (unknown) Ui.OTHER else if (v in FileGroups.UNTAGGED) Kinds.color(v) else Groups.shade(n++), l)
                    else -> Cat("$split:$v", name, if (unknown) R.drawable.ic_dots else Kinds.icon(v), if (unknown) Ui.OTHER else Kinds.color(v), l)
                }
            }
    }

    private fun catName(split: String, v: String): String = when (split) {
        FileGroups.BY_TYPE -> Stock.NAMES[Stock.waKey(v)] ?: v
        FileGroups.BY_KIND -> if (v == FileGroups.UNKNOWN) "Not read by the AI yet" else Engine.kindName(v)
        else -> when (v) { FileGroups.ME -> "Sent by you"; FileGroups.UNKNOWN -> "No name yet"; else -> v }
    }

    /** "Photos › Food" for the categories that are open. */
    private fun pathText() = path.joinToString(" › ") { if (it == FileGroups.ALL) "All files" else catName(it.substringBefore(':'), it.substringAfter(':')) }

    private fun setupSort() {
        val inChats = chat == null
        sortSpinner.onItemSelectedListener = null
        sortSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, (if (inChats) chatSorts else fileSorts).map { "Sort: $it" })
        sortSpinner.setSelection(if (inChats) chatSort else fileSort, false)
        sortSpinner.tag = inChats
        sortSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val e = getSharedPreferences("clean", Context.MODE_PRIVATE).edit()
                if (chat == null) { chatSort = pos; e.putInt("wa_chat_order", pos) } else { fileSort = pos; e.putInt("wa_file_order", pos) }
                e.apply()
                applyFilter()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    /** By storage, not by number of files: the chat that takes the most space on top. */
    private fun sortChats(l: List<Chat>): List<Chat> {
        return when (chatSort) {
            1 -> l.sortedWith(compareBy<Chat> { it.bytes }.thenBy { it.name.lowercase(Locale.ROOT) })
            2 -> l.sortedByDescending { it.last }
            3 -> l.sortedBy { it.name.lowercase(Locale.ROOT) }
            else -> l.sortedWith(compareByDescending<Chat> { it.bytes }.thenBy { it.name.lowercase(Locale.ROOT) })
        }
    }

    private fun sortFiles(l: List<WhatsApp.WaFile>) = when (fileSort) {
        1 -> l.sortedBy { it.size }
        2 -> l.sortedByDescending { it.modified }
        3 -> l.sortedBy { it.modified }
        else -> l.sortedByDescending { it.size }
    }

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase(Locale.ROOT)
        if (sortSpinner.tag != (chat == null)) setupSort()
        val open = chats.firstOrNull { it.key == chat }
        if (chat == null) {
            shownChats = sortChats(chats.filter { c ->
                show == 0 || c.isGroup == (show == 1)
            }.filter { c ->
                q.isEmpty() || c.name.lowercase(Locale.ROOT).contains(q) || c.files.any { (it.sender ?: "").lowercase(Locale.ROOT).contains(q) }
            })
            shown = emptyList()
            cats.show(emptyList())
        } else {
            val inside = (open?.files ?: emptyList()).filter { FileGroups.inPath(path, it.kind, tags?.get(it.path), it.sender, mine(it)) }
            // Searching looks through all files of the open category at once.
            val split = if (q.isNotEmpty()) null else FileGroups.chatSplit(path, bySender && open?.isGroup == true)
            val reading = split == FileGroups.BY_KIND && tags == null
            val l = if (split == null || reading) emptyList() else categories(inside, split)
            listing = !reading && (split == null || split == FileGroups.BY_KIND && l.size < 2)
            if (!listing) {
                catMax = maxOf(1L, l.maxOfOrNull { it.bytes } ?: 1L)
                catTotal.big.text = Ui.size(inside.sumOf { it.size })
                catTotal.small.text = if (inside.isEmpty()) "" else "See all ${Ui.count(inside.size, "file")} ›"
                catBar.set(l.map { it.color to it.bytes })
                catBar.visibility = if (l.isEmpty()) View.GONE else View.VISIBLE
                catSeg.visibility = if (open?.isGroup == true && path.isEmpty()) View.VISIBLE else View.GONE
                catSeg.choose(if (bySender) 1 else 0)
                cats.show(l, if (reading) "Reading what the AI found…" else "No files here")
            }
            shown = if (!listing) emptyList() else sortFiles(inside.filter { w ->
                q.isEmpty() || w.name.lowercase(Locale.ROOT).contains(q) || (w.sender ?: "").lowercase(Locale.ROOT).contains(q)
            })
        }
        val atCats = chat != null && !listing
        list.visibility = if (atCats) View.GONE else View.VISIBLE
        cats.view.visibility = if (atCats) View.VISIBLE else View.GONE
        for (v in addNames) v.visibility = if (chat == null) View.VISIBLE else View.GONE
        accessBox.visibility = if (WhatsApp.hasReader && chat == null) View.VISIBLE else View.GONE
        allBtn.visibility = if (atCats) View.GONE else View.VISIBLE
        search.hint = if (chat != null) "Search sender or file name" else "Search person, group or file name"
        heading.text = if (open != null) open.name else when (show) { GROUPS -> "WhatsApp groups"; PEOPLE -> "WhatsApp people"; else -> "WhatsApp" }
        showBar.visibility = if (chat == null && show != 0) View.VISIBLE else View.GONE
        sortSpinner.visibility = if (atFolders || atCats) View.GONE else View.VISIBLE
        chatBar.visibility = if (chat != null) View.VISIBLE else View.GONE
        bottom.visibility = if (chat != null && listing) View.VISIBLE else View.GONE
        if (open != null) {
            chatInfo.text = if (path.isEmpty()) chatText(open) else pathText()
            chatAuto.visibility = if (path.isEmpty() && WaAuto.canSwitch(open.name)) View.VISIBLE else View.GONE
            bindAuto(chatToggle, open)
        }
        val want = if (atFolders) folderAdapter else if (chat == null) chatAdapter else fileAdapter
        if (list.adapter !== want) list.adapter = want
        val empty = if (atFolders || atCats) false else if (chat == null) shownChats.isEmpty() else shown.isEmpty()
        emptyText.visibility = if (empty) View.VISIBLE else View.GONE
        emptyText.text = when {
            q.isNotEmpty() -> "Nothing matches \"$q\"."
            all.isEmpty() -> "No WhatsApp files found. Allow 'All files access' in Settings."
            chat == null && show == 1 -> "No groups yet. New group files get a name from notifications; for older ones tap Add names from a chat."
            chat == null && show == 2 -> "No people yet. New files get a name from notifications; for older ones tap Add names from a chat."
            chat == null -> "No names yet. New files get a name from notifications; for older ones tap Add names from a chat."
            else -> "No files here."
        }
        selectionChanged()
    }

    private fun chatText(c: Chat): String {
        val sb = StringBuilder(if (c.isGroup) "Group" else "Person")
        if (c.last > 0) sb.append("  •  last file ").append(whenText(c.last))
        if (c.isGroup) {
            val senders = c.files.filter { !it.sender.isNullOrBlank() }.groupBy { it.sender }.mapValues { (_, l) -> l.sumOf { it.size } }.entries.sortedByDescending { it.value }
            if (senders.isNotEmpty()) sb.append("\nSent by: ").append(senders.take(6).joinToString(", ") { "${it.key} (${Ui.size(it.value)})" })
        }
        return sb.toString()
    }

    private fun toggle(w: WhatsApp.WaFile) {
        if (!selected.remove(w.path)) selected.add(w.path)
        selectionChanged()
    }

    private fun selectionChanged() {
        val sel = all.filter { it.path in selected }
        val known = all.count { it.known }
        status.text = if (chat == null)
            "${Ui.count(chats.count { it.isGroup }, "group")}  •  ${chats.count { !it.isGroup }} people  •  ${Ui.count(known, "file")}" + (if (all.size > known) "  •  ${all.size - known} more have no name yet" else "")
        else if (!listing) chats.firstOrNull { it.key == chat }.let { "${Ui.count(it?.files?.size ?: 0, "file")}  •  ${Ui.size(it?.bytes ?: 0L)}" }
        else "${Ui.count(shown.size, "file")}  •  ${Ui.size(shown.sumOf { it.size })}  •  selected ${sel.size} (${Ui.size(sel.sumOf { it.size })})"
        trashBtn.text = "Move to trash (${sel.size})"
        foreverBtn.text = "Delete forever (${sel.size})"
        val on = sel.isNotEmpty()
        trashBtn.isEnabled = on
        foreverBtn.isEnabled = on
        trashBtn.alpha = if (on) 1f else 0.5f
        foreverBtn.alpha = if (on) 1f else 0.5f
        folderAdapter.notifyDataSetChanged()
        chatAdapter.notifyDataSetChanged()
        fileAdapter.notifyDataSetChanged()
    }

    private fun fromText(w: WhatsApp.WaFile) = when {
        w.sent && w.chat != null -> if (w.isGroup) "Sent by you in ${w.chat}" else "Sent by you to ${w.chat}"
        w.sent || w.sender == "You" -> "Sent by you"
        !w.known -> "Received"
        w.isGroup && !w.sender.isNullOrBlank() -> "Sent by ${w.sender} in ${w.chat}"
        w.isGroup -> "In group ${w.chat}"
        else -> "From ${w.chat}"
    }

    // ------------------------------------------------------------ details

    private fun details(w: WhatsApp.WaFile) {
        val msg = "${fromText(w)}\n\nKind: ${WhatsApp.KINDS[w.kind]}\nSize: ${Ui.size(w.size)}\nDate: ${whenText(w.modified)}\n\n${w.path}"
        AlertDialog.Builder(this)
            .setTitle(w.name)
            .setMessage(msg)
            .setPositiveButton("Open") { _, _ -> open(w) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun open(w: WhatsApp.WaFile) {
        val uri = try {
            contentResolver.query(
                MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Files.FileColumns._ID),
                "${MediaStore.Files.FileColumns.DATA} = ?", arrayOf(w.path), null,
            )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), c.getLong(0)) else null }
        } catch (_: Exception) { null }
        if (uri == null) { toast("Not in the phone's file list; open it from WhatsApp or the Files app"); return }
        val ext = w.file.extension.lowercase(Locale.ROOT)
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            toast("No app to open this file")
        }
    }

    // ------------------------------------------------------------- remove

    private fun confirmRemove(forever: Boolean) {
        val sel = all.filter { it.path in selected }
        if (sel.isEmpty()) return
        val size = Ui.size(sel.sumOf { it.size })
        AlertDialog.Builder(this)
            .setTitle(if (forever) "Delete ${Ui.count(sel.size, "file")} forever?" else "Move ${Ui.count(sel.size, "file")} to trash?")
            .setMessage(if (forever) "$size will be deleted from the phone. This cannot be undone." else "$size goes to /SiftTrash. The Trash tab brings it back for 7 days.")
            .setPositiveButton(if (forever) "Delete forever" else "Move to trash") { _, _ ->
                Thread {
                    val msg = try {
                        if (forever) WhatsApp.deleteForever(this, sel) else WhatsApp.moveToTrash(this, sel)
                    } catch (e: Exception) { "ERROR ${e.javaClass.simpleName}: ${e.message}" }
                    CleanLog.add(msg)
                    runOnUiThread {
                        toast(msg)
                        selected.removeAll(sel.map { it.path }.toSet())
                        list.postDelayed({ load() }, 1200)
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --------------------------------------------------------------- rows

    private class Holder(val check: CheckBox, val badge: TextView, val img: ImageView, val title: TextView, val sub: TextView, val third: TextView, val auto: View?, val toggle: Toggle?) {
        /** The file this row shows now: a picture that loads late for another file is dropped. */
        var path = ""
    }

    /** The two folders: Groups, then People. */
    private inner class FolderAdapter : BaseAdapter() {
        override fun getCount() = 2
        override fun getItem(position: Int) = position
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView ?: makeRow(chatRow = true)
            val h = row.tag as Holder
            val groups = position + 1 == GROUPS
            val inside = chats.filter { it.isGroup == groups }
            h.badge.text = sizeBadge(inside.sumOf { it.bytes })
            h.badge.background = Ui.shape(this@WhatsAppActivity, if (groups) Color.parseColor("#16A34A") else Ui.ACCENT, 12)
            h.title.text = if (groups) "Groups" else "People"
            h.sub.text = "${if (groups) Ui.count(inside.size, "group") else Ui.count(inside.size, "person", "people")}  •  ${Ui.count(inside.sumOf { it.files.size }, "file")}"
            val on = inside.count { it.auto in autoOn }
            if (on > 0) h.sub.text = "${h.sub.text}  •  auto delete on for $on"
            h.third.text = if (inside.isEmpty()) "No names yet" else sortChats(inside).take(3).joinToString(", ") { it.name }
            return row
        }
    }

    private inner class ChatAdapter : BaseAdapter() {
        override fun getCount() = shownChats.size
        override fun getItem(position: Int) = shownChats[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView ?: makeRow(chatRow = true, withSwitch = true)
            val h = row.tag as Holder
            val c = shownChats[position]
            h.auto?.visibility = if (WaAuto.canSwitch(c.name)) View.VISIBLE else View.INVISIBLE
            h.toggle?.let { bindAuto(it, c) }
            h.badge.text = sizeBadge(c.bytes)
            h.badge.background = Ui.shape(this@WhatsAppActivity, Color.parseColor("#16A34A"), 12)
            h.title.text = c.name
            h.sub.text = (if (c.isGroup) "Group  •  " else "Person  •  ") +
                Ui.count(c.files.size, "file") +
                (if (c.last > 0) "  •  " + SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(c.last)) else "")
            val kinds = c.files.groupBy { it.kind }.mapValues { (_, l) -> l.sumOf { it.size } }.entries.sortedByDescending { it.value }
            h.third.text = kinds.take(2).joinToString(", ") { "${Stock.NAMES[Stock.waKey(it.key)]} ${Ui.size(it.value)}" }
            return row
        }
    }

    private inner class FileAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView ?: makeRow(chatRow = false)
            val h = row.tag as Holder
            val w = shown[position]
            h.check.isChecked = w.path in selected
            h.badge.text = when (w.kind) { "image" -> "IMG"; "video" -> "VID"; "voice" -> "VOICE"; "audio" -> "AUD"; "document" -> "DOC"; else -> "STK" }
            h.badge.background = Ui.shape(this@WhatsAppActivity, Ui.ACCENT, 10)
            h.badge.setOnClickListener { details(w) }
            h.title.text = fromText(w)
            h.sub.text = "${whenText(w.modified)}  •  ${Ui.size(w.size)}"
            h.third.text = "${WhatsApp.KINDS[w.kind]}  •  ${w.name}"
            h.path = w.path
            showPicture(h, w, cache.get(w.path))
            if (hasPicture(w) && cache.get(w.path) == null) pool.execute {
                val b = picture(w, dp(72)) ?: return@execute
                cache.put(w.path, b)
                runOnUiThread { if (h.path == w.path) showPicture(h, w, b) }
            }
            return row
        }
    }

    /** The picture when there is one; the kind label until it loads, and for files without a picture. */
    private fun showPicture(h: Holder, w: WhatsApp.WaFile, b: Bitmap?) {
        h.img.visibility = if (b != null) View.VISIBLE else View.GONE
        h.badge.visibility = if (b != null) View.GONE else View.VISIBLE
        h.img.setImageBitmap(b)
        h.img.contentDescription = "Open ${WhatsApp.KINDS[w.kind]}"
        h.img.setOnClickListener { view(w) }
    }

    /** "333 MB" on two lines, for the square in front of a chat. */
    private fun sizeBadge(bytes: Long) = Ui.size(bytes).replace(' ', '\n')

    private fun makeRow(chatRow: Boolean, withSwitch: Boolean = false): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
            setBackgroundColor(Ui.CARD)
        }
        val check = CheckBox(this).apply { isClickable = false; isFocusable = false; visibility = if (chatRow) View.GONE else View.VISIBLE }
        r.addView(check)
        val badge = text("", if (chatRow) 12f else 10f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER; isFocusable = false }
        val box = if (chatRow) dp(44) else dp(72)
        r.addView(badge, LinearLayout.LayoutParams(box, box).apply { leftMargin = dp(4); rightMargin = dp(12) })
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Ui.LINE)
            isFocusable = false
            visibility = View.GONE
        }
        r.addView(img, LinearLayout.LayoutParams(box, box).apply { leftMargin = dp(4); rightMargin = dp(12) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = text("", 15f, Ui.INK).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setSingleLine(true) }
        val sub = text("", 12f, Ui.MUTED).apply { setSingleLine(true) }
        val third = text("", 12f, Ui.ACCENT).apply { setSingleLine(true) }
        texts.addView(title)
        texts.addView(sub)
        texts.addView(third)
        r.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        var auto: LinearLayout? = null
        var toggle: Toggle? = null
        if (withSwitch) {
            // Not focusable: a focusable view inside a list row would stop taps on the row.
            toggle = Toggle(this).apply { isFocusable = false }
            auto = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(10), 0, 0, 0) }
            auto.addView(text("Auto delete", 10f, Ui.MUTED).apply { setPadding(0, 0, 0, dp(3)) }, LinearLayout.LayoutParams(WRAP, WRAP))
            auto.addView(toggle, LinearLayout.LayoutParams(WRAP, WRAP))
            r.addView(auto, LinearLayout.LayoutParams(WRAP, WRAP))
        } else if (chatRow) r.addView(text("›", 22f, Ui.MUTED).apply { setPadding(dp(8), 0, dp(4), 0) })
        r.tag = Holder(check, badge, img, title, sub, third, auto, toggle)
        return r
    }

    // -------------------------------------------------------------- UI bits

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun whenText(ms: Long) = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.US).format(Date(ms))
    private fun dp(v: Int) = Ui.dp(this, v)
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    private fun weight() = LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(3), dp(4), dp(3), 0) }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, primary: Boolean, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.WHITE else Ui.INK)
        background = if (primary) Ui.primary(this@WhatsAppActivity) else Ui.shape(this@WhatsAppActivity, Ui.CARD, 16, Ui.LINE)
        stateListAnimator = null
        setOnClickListener { action() }
    }
}
