package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * WhatsApp files by chat: one row per person or group (most files on top), and inside each the
 * files with who sent them ("Sent by Rahul in Family"). Names come from WhatsApp notifications
 * (see WhatsApp.kt), so only files received after Notification access was turned on have one.
 */
class WhatsAppActivity : Activity() {

    companion object {
        const val EXTRA_CHAT = "chat"
        const val SENT = "\u0000sent"
        const val UNKNOWN = "\u0000unknown"
        /** Files with no known sender are grouped by kind: KIND + "image" and so on. */
        const val KIND = "\u0000kind:"
    }

    class Chat(val key: String, val files: List<WhatsApp.WaFile>) {
        val isGroup: Boolean = files.any { it.isGroup }
        val name: String = when {
            key == SENT -> "Sent by you"
            key == UNKNOWN -> "Sender not known"
            key.startsWith(KIND) -> WhatsApp.KINDS[key.removePrefix(KIND)] ?: "Other"
            else -> key
        }
        val special: Boolean get() = key.startsWith("\u0000")
        val byKind: Boolean get() = key.startsWith(KIND)
        val bytes: Long = files.sumOf { it.size }
        val last: Long = files.maxOfOrNull { it.modified } ?: 0L
    }

    private var all: List<WhatsApp.WaFile> = emptyList()
    private var chats: List<Chat> = emptyList()
    private var shownChats: List<Chat> = emptyList()
    private var shown: List<WhatsApp.WaFile> = emptyList()
    private var chat: String? = null
    private val selected = HashSet<String>()
    private var chatSort = 0
    private var fileSort = 0
    private val chatSorts = listOf("Most files first", "Fewest files first", "Latest file first", "Name A to Z")
    private val fileSorts = listOf("Newest first", "Oldest first", "Biggest first", "Smallest first")

    private lateinit var status: TextView
    private lateinit var accessBox: LinearLayout
    private lateinit var accessText: TextView
    private lateinit var search: EditText
    private lateinit var sortSpinner: Spinner
    private lateinit var chatBar: LinearLayout
    private lateinit var chatInfo: TextView
    private lateinit var list: ListView
    private lateinit var emptyText: TextView
    private lateinit var bottom: LinearLayout
    private lateinit var trashBtn: Button
    private lateinit var foreverBtn: Button
    private val chatAdapter = ChatAdapter()
    private val fileAdapter = FileAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chat = intent.getStringExtra(EXTRA_CHAT)
        val prefs = getSharedPreferences("clean", Context.MODE_PRIVATE)
        chatSort = prefs.getInt("wa_chat_sort", 0).coerceIn(0, chatSorts.size - 1)
        fileSort = prefs.getInt("wa_file_sort", 0).coerceIn(0, fileSorts.size - 1)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        head.addView(text("WhatsApp", 22f, Ui.INK, bold = true))
        status = text("Reading WhatsApp folders…", 13f, Ui.MUTED).also { head.addView(it) }

        head.addView(button("Add names from a chat", true) {
            startActivity(Intent(this, ChatImportActivity::class.java))
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        // Names new files by itself once Notification access is on.
        accessBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(this@WhatsAppActivity, Ui.SOFT, 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { askAccess() }
        }
        accessText = text("", 12f, Ui.INK).also { accessBox.addView(it) }
        head.addView(accessBox, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        search = EditText(this).apply {
            hint = "Search person, group or file name"
            textSize = 14f
            setSingleLine(true)
            background = Ui.shape(this@WhatsAppActivity, Color.WHITE, 8, Ui.LINE)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = applyFilter()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        head.addView(search, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        sortSpinner = Spinner(this)
        head.addView(sortSpinner, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        chatBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(this@WhatsAppActivity, Ui.SOFT, 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        chatInfo = text("", 13f, Ui.INK).also { chatBar.addView(it) }
        val chatBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chatBtns.addView(button("‹ All chats", false) { closeChat() }, weight())
        chatBtns.addView(button("Select all", false) { shown.forEach { selected.add(it.path) }; selectionChanged() }, weight())
        chatBar.addView(chatBtns)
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
            setOnItemClickListener { _, _, pos, _ -> if (chat == null) openChat(shownChats[pos]) else toggle(shown[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> if (chat == null) openChat(shownChats[pos]) else details(shown[pos]); true }
        }
        root.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))

        bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        trashBtn = button("Move to trash", true) { confirmRemove(forever = false) }.also { bottom.addView(it, weight()) }
        foreverBtn = button("Delete forever", true) { confirmRemove(forever = true) }.apply {
            background = Ui.shape(this@WhatsAppActivity, Ui.BAD, 12)
        }.also { bottom.addView(it, weight()) }
        root.addView(bottom)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val on = WhatsApp.accessOn(this)
        accessText.text = if (on) "✓ New files get their sender automatically (Notification access is on)."
        else "Name new files automatically: turn on Notification access for Sift (tap here)."
        accessText.setTextColor(if (on) Ui.GOOD else Ui.ACCENT)
        accessBox.isClickable = !on
        load()
    }

    private fun askAccess() {
        AlertDialog.Builder(this)
            .setTitle("Name new files automatically")
            .setMessage(
                "Sift reads WhatsApp notifications (\"Rahul: 📷 Photo\") to note which person or group sent each new file. " +
                    "Message text is never saved and nothing is uploaded. Files that arrive after you turn it on get a name; " +
                    "chats that are open or muted show no notification.\n\n" +
                    "Settings opens: tap Sift Clean, switch it on, Allow.\n\n" +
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

    // --------------------------------------------------------------- data

    private fun load() {
        Thread {
            val files = try { WhatsApp.files(this) } catch (e: Exception) { CleanLog.add("WHATSAPP: ${e.message}"); emptyList() }
            runOnUiThread { show(files) }
        }.start()
    }

    private fun show(files: List<WhatsApp.WaFile>) {
        all = files
        selected.retainAll(all.map { it.path }.toSet())
        chats = all.groupBy { w -> w.chat ?: if (w.sent) SENT else KIND + w.kind }.map { (k, v) -> Chat(k, v) }
        if (chat != null && chats.none { it.key == chat }) chat = if (intent.hasExtra(EXTRA_CHAT)) chat else null
        applyFilter()
    }

    private fun openChat(c: Chat) {
        chat = c.key
        search.setText("")
        applyFilter()
    }

    private fun closeChat() {
        chat = null
        selected.clear()
        applyFilter()
    }

    private fun setupSort() {
        val inChats = chat == null
        sortSpinner.onItemSelectedListener = null
        sortSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, (if (inChats) chatSorts else fileSorts).map { "Sort: $it" })
        sortSpinner.setSelection(if (inChats) chatSort else fileSort, false)
        sortSpinner.tag = inChats
        sortSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val e = getSharedPreferences("clean", Context.MODE_PRIVATE).edit()
                if (chat == null) { chatSort = pos; e.putInt("wa_chat_sort", pos) } else { fileSort = pos; e.putInt("wa_file_sort", pos) }
                e.apply()
                applyFilter()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    /** Big to small by default: the chat with the most files on top; "Sent by you" and "not known" last. */
    private fun sortChats(l: List<Chat>): List<Chat> {
        val (special, real) = l.partition { it.special }
        val sorted = when (chatSort) {
            1 -> real.sortedWith(compareBy<Chat> { it.files.size }.thenBy { it.name.lowercase(Locale.ROOT) })
            2 -> real.sortedByDescending { it.last }
            3 -> real.sortedBy { it.name.lowercase(Locale.ROOT) }
            else -> real.sortedWith(compareByDescending<Chat> { it.files.size }.thenBy { it.name.lowercase(Locale.ROOT) })
        }
        val (kindsOnly, rest) = special.partition { it.byKind }
        return sorted + kindsOnly.sortedByDescending { it.files.size } + rest.sortedBy { it.key }
    }

    private fun sortFiles(l: List<WhatsApp.WaFile>) = when (fileSort) {
        1 -> l.sortedBy { it.modified }
        2 -> l.sortedByDescending { it.size }
        3 -> l.sortedBy { it.size }
        else -> l.sortedByDescending { it.modified }
    }

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase(Locale.ROOT)
        if (sortSpinner.tag != (chat == null)) setupSort()
        val open = chats.firstOrNull { it.key == chat }
        if (chat == null) {
            shownChats = sortChats(chats.filter { c ->
                q.isEmpty() || c.name.lowercase(Locale.ROOT).contains(q) || c.files.any { (it.sender ?: "").lowercase(Locale.ROOT).contains(q) }
            })
            shown = emptyList()
        } else {
            shown = sortFiles((open?.files ?: emptyList()).filter { w ->
                q.isEmpty() || w.name.lowercase(Locale.ROOT).contains(q) || (w.sender ?: "").lowercase(Locale.ROOT).contains(q)
            })
        }
        chatBar.visibility = if (chat != null) View.VISIBLE else View.GONE
        bottom.visibility = if (chat != null) View.VISIBLE else View.GONE
        if (open != null) chatInfo.text = chatText(open)
        val want = if (chat == null) chatAdapter else fileAdapter
        if (list.adapter !== want) list.adapter = want
        val empty = if (chat == null) shownChats.isEmpty() else shown.isEmpty()
        emptyText.visibility = if (empty) View.VISIBLE else View.GONE
        emptyText.text = when {
            q.isNotEmpty() -> "Nothing matches \"$q\"."
            all.isEmpty() -> "No WhatsApp files found. Allow 'All files access' in Settings."
            else -> "No files here."
        }
        selectionChanged()
    }

    private fun chatText(c: Chat): String {
        val sb = StringBuilder(c.name)
        if (!c.special) sb.append(if (c.isGroup) "  (group)" else "  (person)")
        sb.append('\n').append(Ui.count(c.files.size, "file")).append("  •  ").append(Ui.size(c.bytes))
        val kinds = c.files.groupingBy { it.kind }.eachCount().entries.sortedByDescending { it.value }
        sb.append('\n').append(kinds.joinToString(", ") { "${it.value} ${WhatsApp.KINDS[it.key]?.lowercase(Locale.ROOT)}" })
        if (c.isGroup) {
            val senders = c.files.mapNotNull { it.sender?.takeIf { s -> s.isNotBlank() } }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
            if (senders.isNotEmpty()) sb.append("\nSent by: ").append(senders.take(6).joinToString(", ") { "${it.key} (${it.value})" })
        }
        if (c.byKind) sb.append("\nWho sent these is not known yet: export their chat from WhatsApp and share it to Sift (Add names from a chat).")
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
            "${Ui.count(all.size, "file")}  •  ${Ui.size(all.sumOf { it.size })}" + (if (known > 0) "  •  sender known for $known" else "")
        else "${Ui.count(shown.size, "file")}  •  ${Ui.size(shown.sumOf { it.size })}  •  selected ${sel.size} (${Ui.size(sel.sumOf { it.size })})"
        trashBtn.text = "Move to trash (${sel.size})"
        foreverBtn.text = "Delete forever (${sel.size})"
        val on = sel.isNotEmpty()
        trashBtn.isEnabled = on
        foreverBtn.isEnabled = on
        trashBtn.alpha = if (on) 1f else 0.5f
        foreverBtn.alpha = if (on) 1f else 0.5f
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

    private class Holder(val check: CheckBox, val badge: TextView, val title: TextView, val sub: TextView, val third: TextView)

    private inner class ChatAdapter : BaseAdapter() {
        override fun getCount() = shownChats.size
        override fun getItem(position: Int) = shownChats[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView ?: makeRow(chatRow = true)
            val h = row.tag as Holder
            val c = shownChats[position]
            h.badge.text = c.files.size.toString()
            h.badge.background = Ui.shape(this@WhatsAppActivity, if (c.special) Ui.MUTED else Color.parseColor("#16A34A"), 12)
            h.title.text = c.name
            h.sub.text = (if (c.byKind) "Received  •  " else if (c.special) "" else if (c.isGroup) "Group  •  " else "Person  •  ") +
                "${Ui.count(c.files.size, "file")}  •  ${Ui.size(c.bytes)}"
            val kinds = c.files.groupingBy { it.kind }.eachCount().entries.sortedByDescending { it.value }
            h.third.text = (if (c.last > 0) "Last ${whenText(c.last)}  •  " else "") +
                kinds.take(3).joinToString(", ") { "${it.value} ${WhatsApp.KINDS[it.key]?.lowercase(Locale.ROOT)}" }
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
            h.title.text = w.name
            h.sub.text = "${whenText(w.modified)}  •  ${Ui.size(w.size)}  •  ${WhatsApp.KINDS[w.kind]}"
            h.third.text = fromText(w)
            return row
        }
    }

    private fun makeRow(chatRow: Boolean): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.WHITE)
        }
        val check = CheckBox(this).apply { isClickable = false; isFocusable = false; visibility = if (chatRow) View.GONE else View.VISIBLE }
        r.addView(check)
        val badge = text("", if (chatRow) 15f else 10f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER; isFocusable = false }
        r.addView(badge, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4); rightMargin = dp(12) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = text("", 15f, Ui.INK).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setSingleLine(true) }
        val sub = text("", 12f, Ui.MUTED).apply { setSingleLine(true) }
        val third = text("", 12f, Ui.ACCENT).apply { setSingleLine(true) }
        texts.addView(title)
        texts.addView(sub)
        texts.addView(third)
        r.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (chatRow) r.addView(text("›", 22f, Ui.MUTED).apply { setPadding(dp(8), 0, dp(4), 0) })
        r.tag = Holder(check, badge, title, sub, third)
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
        background = if (primary) Ui.shape(this@WhatsAppActivity, Ui.ACCENT, 12) else Ui.shape(this@WhatsAppActivity, Color.WHITE, 12, Ui.LINE)
        stateListAnimator = null
        setOnClickListener { action() }
    }
}
