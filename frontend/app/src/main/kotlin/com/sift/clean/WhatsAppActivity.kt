package com.sift.clean

import android.app.Activity
import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * WhatsApp files by chat: one row per group or person (the most storage on top). Inside a chat all its
 * files are a grid, to be narrowed to one type of file and, in a group, to one sender. Names come from
 * WhatsApp notifications (see WhatsApp.kt), so only files received after Notification access was turned
 * on have one.
 */
class WhatsAppActivity : Activity(), PhotoGrid.Page, PickBar.Page {

    companion object {
        private const val CONTACTS = 9
        const val EXTRA_CHAT = "chat"
        /** Which part stands on top: GROUPS or PEOPLE. */
        const val EXTRA_SHOW = "show"
        const val GROUPS = 1
        const val PEOPLE = 2
        /** "By you" in the list of senders. */
        private const val ME = "\u0000me"
        private const val FIND_CHAT = "Search a chat"
        private val SHORT = mapOf("image" to "Photos", "video" to "Videos", "voice" to "Voice", "audio" to "Audio", "document" to "Docs", "sticker" to "Stickers")
    }

    class Chat(val key: String, val files: List<WhatsApp.WaFile>) {
        val isGroup: Boolean = files.any { it.isGroup }
        val name: String get() = key
        val auto: String get() = WaAuto.key(key, isGroup)
        val bytes: Long = files.sumOf { it.size }
        val last: Long = files.maxOfOrNull { it.modified } ?: 0L
    }

    /** The files on the phone. */
    private var all: List<WhatsApp.WaFile> = emptyList()
    /** [all] before the last delete, for Undo. */
    private var before: List<WhatsApp.WaFile> = emptyList()
    private var chats: List<Chat> = emptyList()
    private var shownChats: List<Chat> = emptyList()
    /** The files of the open chat that are on screen, in their order. */
    private var shown: List<Stock.Item> = emptyList()
    /** What each of them is, by path. */
    private var shownWa: Map<String, WhatsApp.WaFile> = emptyMap()
    private var chat: String? = null
    /** Only one type of file ("image"), or one sender; null = all. */
    private var type: String? = null
    private var from: String? = null
    /** What the AI knows about photos and documents, by path; the question before "Delete forever" says so. */
    private var known: Map<String, WaAuto.Read> = emptyMap()
    private var newest = true
    private val selected = HashSet<String>()
    private var chatSort = 0
    private val chatSorts = listOf("Largest", "Smallest", "Latest", "Name")

    private lateinit var kit: Kit
    private lateinit var heading: TextView
    private lateinit var meta: Kit.Meta
    private lateinit var find: SearchBox
    /** The order of the chats, or in a group who sent the files. */
    private lateinit var order: Kit.Drop
    private lateinit var sender: Kit.Drop
    private var senders: List<String> = emptyList()

    /** The page with all chats. */
    private lateinit var list: CardList<Chat, ChatRow>
    private lateinit var accessBox: View
    private lateinit var contactsBox: TextView
    private lateinit var unnamed: TextView
    /** GROUPS or PEOPLE: which of the two stands on top. */
    private var show = GROUPS

    /** The page of one chat. */
    private lateinit var files: ListView
    private lateinit var grid: PhotoGrid
    private lateinit var typeBox: FrameLayout
    private lateinit var allRow: View
    private lateinit var docLook: View
    private lateinit var allCheck: CheckDot
    private lateinit var autoCard: View
    private lateinit var autoRow: Kit.Row
    private lateinit var autoBadge: FrameLayout
    private lateinit var chatToggle: Toggle
    /** Chats with auto delete on. */
    private var autoOn: Set<String> = emptySet()
    private val bar by lazy { PickBar(this, { bin }, { "WhatsApp files" }, ::ticked, this) }

    private class ChatRow(val row: Kit.Row, val badge: FrameLayout, val letter: TextView, val size: TextView, val toggle: Toggle)

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        chat = intent.getStringExtra(EXTRA_CHAT)
        show = intent.getIntExtra(EXTRA_SHOW, GROUPS).coerceIn(GROUPS, PEOPLE)
        kit = Kit(this)
        val prefs = kit.prefs()
        chatSort = prefs.getInt("wa_chat_order", 0).coerceIn(0, chatSorts.size - 1)
        newest = prefs.getString("grid_order", "new") == "new"

        val root = kit.column()
        val head = kit.column().apply { setPadding(dp(16), dp(14), dp(16), dp(4)) }
        heading = kit.text("WhatsApp", 18f, weight = 700)
        meta = Kit.Meta(kit)
        head.addView(Ui.header(this, heading, meta.view))
        find = SearchBox(kit, FIND_CHAT) { applyFilter() }
        order = kit.drop("Order", chatSorts, chatSort) { i ->
            chatSort = i
            prefs.edit().putInt("wa_chat_order", i).apply()
            applyFilter()
            list.view.setSelection(0)
        }
        sender = kit.drop("Sent by", listOf("Everyone"), 0) { i -> from = senders.getOrNull(i - 1); applyFilter() }
        head.addView(kit.tools(find, FrameLayout(this).apply {
            addView(order.view, FrameLayout.LayoutParams(kit.MATCH, kit.MATCH))
            addView(sender.view, FrameLayout.LayoutParams(kit.MATCH, kit.MATCH))
        }), kit.lp(t = 12))
        root.addView(head)

        val pages = FrameLayout(this)
        pages.addView(buildChats(), FrameLayout.LayoutParams(kit.MATCH, kit.MATCH))
        pages.addView(buildFiles(), FrameLayout.LayoutParams(kit.MATCH, kit.MATCH))
        root.addView(pages, LinearLayout.LayoutParams(kit.MATCH, 0, 1f))
        setContentView(bar.over(root))
    }

    private fun buildChats(): View {
        val top = kit.column()
        fun notice(t: String, tap: () -> Unit) = kit.text(t, 12.5f, Ui.ACCENT, 600).apply {
            background = Ui.shape(context, Ui.SOFT, 14)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            isFocusable = true
            visibility = View.GONE
            setOnClickListener { tap() }
            top.addView(this, kit.lp(b = 12))
        }
        // Names new files by itself once Notification access is on.
        accessBox = notice("Name new files by themselves: turn on Notification access for Swift", ::askAccess)
        // Numbers become the names saved in the phone's contacts.
        contactsBox = notice("", ::askContacts)
        list = CardList(kit, ::makeChat, ::bindChat)
        list.section = { c -> if (c.isGroup) "Groups · ${kit.fmt(shownChats.count { it.isGroup })}" else "People · ${kit.fmt(shownChats.count { !it.isGroup })}" }
        list.folds = "whatsapp"
        list.header(top)
        val more = kit.column()
        unnamed = kit.text("", 12f, Ui.MUTED).also { more.addView(it, kit.lp(l = 4, r = 4, b = 10)) }
        val names = kit.list(more)
        kit.row(names, kit.badge(R.drawable.ic_key, Ui.VIOLET), "Names from WhatsApp backup", "Old files too, in every chat", listOf(kit.arrow())) { startActivity(Intent(this, WaBackupActivity::class.java)) }
        kit.row(names, kit.badge(R.drawable.ic_chat, Ui.DOCS), "Add names from a chat", "From a chat exported in WhatsApp", listOf(kit.arrow())) { startActivity(Intent(this, ChatImportActivity::class.java)) }
        list.footer(more)
        list.start()
        list.show(emptyList(), "Reading WhatsApp folders…")
        return list.view
    }

    override fun onResume() {
        super.onResume()
        accessBox.visibility = if (WhatsApp.hasReader && !WhatsApp.accessOn(this)) View.VISIBLE else View.GONE
        val left = ViewerActivity.takeGone().keys
        if (left.isEmpty()) return load()
        // Files deleted in the viewer leave the list at once; the phone's own list needs a moment.
        show(all.filter { it.path !in left || it.file.isFile }) // back from the cloud
        list.view.postDelayed({ if (!isDestroyed) load() }, 1200)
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
        if (chat != null && !intent.hasExtra(EXTRA_CHAT)) closeChat() else super.onBackPressed()
    }

    private fun item(w: WhatsApp.WaFile) = Stock.Item(
        w.path, w.size, w.modified, "whatsapp_${w.kind}", who = fromText(w),
        read = if (w.kind == "image" || w.kind == "document") known[w.path] ?: WaAuto.Read.NOT_YET else WaAuto.Read.NOT_NEEDED,
    )

    private val bin by lazy { Bin.on(this) }

    // ------------------------------------------------------------- grid

    /** The file on the whole screen; swipe goes through the files listed here. */
    override fun open(f: Stock.Item) = ViewerActivity.open(this, shown, shown.indexOf(f), "WhatsApp files")
    override fun ticked(f: Stock.Item) = f.path in selected
    override fun tick(l: List<Stock.Item>, on: Boolean) {
        for (f in l) if (on) selected.add(f.path) else selected.remove(f.path)
        selectionChanged()
    }
    override fun delete(f: Stock.Item) { bin.delete(listOf(f), "WhatsApp files", { gone(it.paths) }, ::back) }
    /** How long a video is and, in a group, who sent a picture; how large they are when the largest are first. */
    override fun note(f: Stock.Item): String? {
        if (!newest) return Ui.size(f.size)
        if (Thumbs.isVideo(f.path)) return Stock.length(f)
        val w = shownWa[f.path] ?: return null
        return if (!w.isGroup) (if (Thumbs.isImage(f.path)) null else Ui.size(f.size)) else if (mine(w)) "You" else w.sender?.takeIf(String::isNotBlank)
    }

    /** In a group, who sent it; in a chat with one person only what you sent is worth a word. */
    override fun who(f: Stock.Item): String? = shownWa[f.path]?.let { w -> if (mine(w)) "you" else if (w.isGroup) w.sender?.takeIf(String::isNotBlank) else null }

    private fun ticked() = shown.filter { it.path in selected }
    private fun allTicked() = Cloud.tickAll(this, shown).let { l -> l.isNotEmpty() && l.all { it.path in selected } }

    // ---------------------------------------------------------- buttons

    override fun gone(paths: Set<String>) {
        before = all
        selected.removeAll(paths)
        show(all.filter { it.path !in paths })
    }

    override fun back(paths: Set<String>) = show(Bin.with(all, before, paths) { it.path })
    override fun paint(back: CloudAway) = show(Cloud.plus(all, back.wa) { it.path })
    override fun reload() = load()

    // --------------------------------------------------------------- data

    private var loading = false
    private var again = false

    private fun load() {
        if (loading) { again = true; return } // once more when this reading is through
        loading = true
        Thread {
            val files = try { WhatsApp.files(this) } catch (e: Exception) { CleanLog.add("WHATSAPP: ${e.message}"); emptyList() }
            val on = WhatsApp.autoOn(this)
            runOnUiThread { if (!isDestroyed) { autoOn = on; show(files) } }
            // What the AI says about photos and documents takes longer to read, so it follows.
            val t = HashMap<String, WaAuto.Read>()
            try {
                val mine = files.mapTo(HashSet()) { it.path }
                Engine.catalog(this).second.forEach { if (it.path in mine) t[it.path] = Stock.photoRead(it) }
                Docs.items(this, Docs.scan(this)).forEach { if (it.doc.path in mine) t[it.doc.path] = Stock.docRead(it.label) }
            } catch (e: Exception) { CleanLog.add("WHATSAPP: kinds: ${e.javaClass.simpleName}") }
            runOnUiThread {
                loading = false
                if (isDestroyed) return@runOnUiThread
                if (t != known) { known = t; if (chat != null) applyFilter() }
                if (again) { again = false; load() }
            }
        }.start()
    }

    private fun show(files: List<WhatsApp.WaFile>) {
        all = files.filter { Bin.here(it.path) }
        // Only people and groups are listed; files with no name yet are just counted.
        val numbers = all.filter { it.known }.flatMap { listOfNotNull(if (it.isGroup) null else it.chat, it.sender) }.filter { WaNames.isNumber(it) }.toSet().size
        contactsBox.visibility = if (numbers > 0 && !WaContacts.allowed(this)) View.VISIBLE else View.GONE
        contactsBox.text = "${Ui.count(numbers, "person", "people")} shown as a number. Tap to show the names from your contacts"
        chats = all.filter { it.known }.groupBy { it.chat!! }.map { (k, v) -> Chat(k, v) }
        if (chat != null && chats.none { it.key == chat }) chat = if (intent.hasExtra(EXTRA_CHAT)) chat else null
        unnamed.text = all.count { !it.known }.let { n -> if (n == 0) "" else "${Ui.count(n, "more file")} ${if (n == 1) "has" else "have"} no name yet." }
        unnamed.visibility = if (unnamed.text.isEmpty()) View.GONE else View.VISIBLE
        applyFilter()
    }

    // -------------------------------------------------------- auto delete

    /** Shows the switch of one chat as it is now and listens to it. */
    private fun bindAuto(t: Toggle, c: Chat) {
        t.onChange = null
        t.checked = c.auto in autoOn
        t.contentDescription = "Auto delete ${c.name}"
        t.onChange = { on -> if (on) askAuto(t, c) else setAuto(c, false) }
    }

    private fun setAuto(c: Chat, on: Boolean) {
        autoOn = if (on) autoOn + c.auto else autoOn - c.auto
        selectionChanged()
        chats.firstOrNull { it.key == chat }?.let(::showAuto)
        switch.set(c.auto, on)
    }

    private val switch by lazy { ChatAuto(this, kit) }

    /** Switching on asks first, with what would go now and what stays. */
    private fun askAuto(t: Toggle, c: Chat) {
        t.isEnabled = false
        switch.ask(c.name, c.auto, c.files, { problem -> problem?.let(::toast); t.isEnabled = true; bindAuto(t, c); selectionChanged() }) { t.isEnabled = true; setAuto(c, true) }
    }

    private fun openChat(c: Chat) {
        chat = c.key
        type = null
        from = null
        find.empty()
        applyFilter()
        files.setSelection(0)
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(files.windowToken, 0)
    }

    private fun closeChat() {
        chat = null
        find.empty()
        applyFilter()
    }

    // ------------------------------------------------------ inside a chat

    private fun mine(w: WhatsApp.WaFile) = w.sent || w.sender == "You"
    private fun sender(w: WhatsApp.WaFile): String = if (mine(w)) ME else w.sender?.takeIf { it.isNotBlank() } ?: ""

    private fun buildFiles(): View {
        val top = kit.column().apply { setPadding(dp(16), dp(8), dp(16), 0) }
        val card = kit.list(top)
        autoCard = card
        chatToggle = Toggle(this)
        autoBadge = kit.badge(R.drawable.ic_clock, Ui.ACCENT, Ui.SOFT)
        autoRow = kit.row(card, autoBadge, "Auto delete", "", listOf(chatToggle))
        typeBox = FrameLayout(this).also { top.addView(it) }
        allCheck = CheckDot(this)
        allRow = kit.selectAll(allCheck) { tick(Cloud.tickAll(this, shown), !allTicked()) }
        top.addView(allRow)
        docLook = DocView.switch(kit, allRow) { applyFilter() }
        val by = kit.drop("Order", listOf("Newest", "Largest"), if (newest) 0 else 1) { i ->
            newest = i == 0
            kit.prefs().edit().putString("grid_order", if (newest) "new" else "size").apply()
            applyFilter()
            files.setSelection(0)
        }
        (allRow as LinearLayout).addView(by.view, LinearLayout.LayoutParams(kit.WRAP, dp(36)).apply { leftMargin = dp(8) })
        grid = PhotoGrid(this, this)
        files = ListView(this).apply {
            divider = null
            addHeaderView(top, null, false)
            adapter = grid
        }
        return files
    }

    private fun showAuto(c: Chat) {
        val on = c.auto in autoOn
        autoCard.visibility = if (WaAuto.canSwitch(c.name)) View.VISIBLE else View.GONE
        autoRow.sub.text = if (on) "On, older than 1 day" else "Off for this chat"
        autoBadge.background = Ui.shape(this, if (on) Ui.ACCENT else Ui.SOFT, 10)
        (autoBadge.getChildAt(0) as ImageView).setColorFilter(if (on) Ui.ON_ACCENT else Ui.ACCENT)
        bindAuto(chatToggle, c)
    }

    /** What the buttons for types and senders were made for. */
    private var offered: Any? = null

    /** "All | Photos | Videos | …" with the types this chat has, and in a group who sent the files; the most storage first. */
    private fun offer(c: Chat) {
        val every = c.files
        fun <T> large(l: Map<T, List<WhatsApp.WaFile>>) = l.entries.sortedByDescending { (_, x) -> x.sumOf { it.size } }.map { it.key }
        val types = large(every.groupBy { it.kind })
        senders = if (c.isGroup) large(every.groupBy(::sender)) else emptyList()
        if (type !in types) type = null
        if (from !in senders) from = null
        val now = listOf(c.key, types, senders, type, from)
        if (now == offered) return
        offered = now
        typeBox.removeAllViews()
        val gap = FrameLayout.LayoutParams(kit.MATCH, kit.WRAP).apply { bottomMargin = dp(12) }
        if (types.size > 1) typeBox.addView(Seg(this, listOf("All") + types.map { SHORT[it] ?: it }, columns = if (types.size > 4) 4 else types.size + 1) { i -> type = types.getOrNull(i - 1); applyFilter() }.apply { choose(types.indexOf(type) + 1) }, gap)
        val by = every.groupBy(::sender).mapValues { (_, l) -> l.sumOf { it.size } }
        sender.set(listOf("Everyone") + senders.map { (when (it) { ME -> "You"; "" -> "No name yet"; else -> it }) + " · ${Ui.size(by[it] ?: 0L)}" }, senders.indexOf(from) + 1)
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

    private fun applyFilter() {
        val q = find.text.trim().lowercase(Locale.ROOT)
        val open = chats.firstOrNull { it.key == chat }
        if (chat == null) {
            shownChats = sortChats(chats.filter { c -> q.isEmpty() || c.name.lowercase(Locale.ROOT).contains(q) || c.files.any { (it.sender ?: "").lowercase(Locale.ROOT).contains(q) } })
                .partition { it.isGroup == (show == GROUPS) }.let { (first, then) -> first + then }
            list.allOpen = q.isNotEmpty()
            shown = emptyList()
            shownWa = emptyMap()
        } else {
            open?.let(::offer)
            val l = open?.files.orEmpty().filter { w ->
                (type == null || w.kind == type) && (from == null || sender(w) == from) &&
                    (q.isEmpty() || w.name.lowercase(Locale.ROOT).contains(q) || (w.sender ?: "").lowercase(Locale.ROOT).contains(q))
            }
            shownWa = l.associateBy { it.path }
            // Files of the same moment always in the same order.
            shown = l.map(::item).sortedWith(compareByDescending<Stock.Item> { if (newest) it.modified else it.size }.thenByDescending { it.path })
            shown = grid.show(shown, newest, if (q.isNotEmpty()) "Nothing matches \"$q\"." else "No files here")
        }
        // What the buttons act on is always on screen.
        selected.retainAll(shown.mapTo(HashSet()) { it.path })
        list.view.visibility = if (chat != null) View.GONE else View.VISIBLE
        files.visibility = if (chat != null) View.VISIBLE else View.GONE
        find.hint(if (chat != null) "Sender or file name" else FIND_CHAT)
        // Pictures are found by looking; recordings and documents by who sent them and their name.
        find.view.visibility = if (chat == null || q.isNotEmpty() || type == "voice" || type == "audio" || type == "document" || type == null && open?.files.orEmpty().none { it.kind == "image" || it.kind == "video" }) View.VISIBLE else View.GONE
        heading.text = open?.name ?: chat ?: "WhatsApp"
        order.view.visibility = if (chat == null) View.VISIBLE else View.GONE
        sender.view.visibility = if (chat != null && senders.size > 1) View.VISIBLE else View.GONE
        (order.view.parent as View).visibility = if (chat == null || senders.size > 1) View.VISIBLE else View.GONE
        (find.view.parent as View).visibility = if (find.view.visibility == View.VISIBLE || chat == null || senders.size > 1) View.VISIBLE else View.GONE
        autoCard.visibility = View.GONE
        if (open != null) showAuto(open)
        if (chat == null) list.show(shownChats, when {
            q.isNotEmpty() -> "Nothing matches \"$q\"."
            all.isEmpty() && chats.isEmpty() -> "No WhatsApp files found. Allow 'All files access' in Settings."
            else -> "No names yet. New files get a name from notifications; for older ones tap Add names from a chat."
        })
        selectionChanged()
    }

    private fun selectionChanged() {
        if (chat == null) shownChats.let { l -> meta.show(Ui.size(l.sumOf { it.bytes }) to Ui.count(l.sumOf { it.files.size }, "file")) }
        else meta.show(Ui.size(shown.sumOf { it.size }) to Ui.count(shown.size, "file"))
        allRow.visibility = if (shown.size > 1) View.VISIBLE else View.GONE
        allCheck.checked = allTicked()
        docLook.visibility = if (shown.any { it.kind == "whatsapp_document" }) View.VISIBLE else View.GONE
        bar.update()
        list.notifyDataSetChanged()
        grid.notifyDataSetChanged()
    }

    private fun fromText(w: WhatsApp.WaFile) = when {
        w.sent && w.chat != null -> if (w.isGroup) "Sent by you in ${w.chat}" else "Sent by you to ${w.chat}"
        w.sent || w.sender == "You" -> "Sent by you"
        !w.known -> "Received"
        w.isGroup && !w.sender.isNullOrBlank() -> "Sent by ${w.sender} in ${w.chat}"
        w.isGroup -> "In group ${w.chat}"
        else -> "From ${w.chat}"
    }

    // --------------------------------------------------------------- rows

    private fun makeChat(card: LinearLayout): ChatRow {
        val b = kit.badge(R.drawable.ic_people, Ui.SKY)
        val letter = kit.text("", 13f, Ui.PHOTOS, 700).apply { gravity = Gravity.CENTER }
        b.addView(letter, FrameLayout.LayoutParams(kit.MATCH, kit.MATCH))
        val size = kit.text("", 11.5f, weight = 700).apply { fontFeatureSettings = "tnum" }
        val t = Toggle(this)
        val r = kit.rowView(b, "", "", listOf(size, t))
        with(kit) { r.sub.oneLine() }
        kit.ripple(r.root)
        card.addView(r.root)
        return ChatRow(r, b, letter, size, t)
    }

    private fun bindChat(h: ChatRow, c: Chat) {
        val color = if (c.isGroup) Ui.SKY else Ui.PHOTOS
        h.badge.background = Ui.shape(this, Ui.tint(color), 10)
        h.badge.getChildAt(0).visibility = if (c.isGroup) View.VISIBLE else View.INVISIBLE
        h.letter.text = if (c.isGroup) "" else c.name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#"
        h.row.title.text = c.name
        h.row.sub.text = Ui.count(c.files.size, "file") + if (c.auto in autoOn) " · auto delete on" else ""
        h.size.text = Ui.size(c.bytes)
        h.toggle.visibility = if (WaAuto.canSwitch(c.name)) View.VISIBLE else View.INVISIBLE
        bindAuto(h.toggle, c)
        h.row.root.setOnClickListener { openChat(c) }
    }

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
