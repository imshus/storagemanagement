package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.content.Context
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Audio files found by the audio scan (no AI): call recordings with number, name, call time
 * and length, voice notes, music and the rest. Play them here, see details, tick and remove.
 * Call recordings open as one folder per contact (most recordings on top); a folder shows that
 * person's recordings with their details, and can be saved as a CSV file.
 */
class AudioActivity : Activity() {

    companion object {
        const val EXTRA_KIND = "kind"
    }

    private var all: List<Audio.Clip> = emptyList()
    private var shown: List<Audio.Clip> = emptyList()
    private val selected = HashSet<String>()
    private var kinds: List<String?> = listOf(null)
    private var wantKind: String? = null
    /** The call-recording folder open now (contact name or number), or null for the folder list. */
    private var folder: String? = null
    private var folders: List<Folder> = emptyList()
    private var shownFolders: List<Folder> = emptyList()
    private var sortMode = 0
    private var folderSort = 0

    private lateinit var status: TextView
    private lateinit var search: EditText
    private lateinit var kindSpinner: Spinner
    private lateinit var sortSpinner: Spinner
    private lateinit var folderBar: LinearLayout
    private lateinit var callBar: LinearLayout
    private lateinit var callInfo: TextView
    private lateinit var folderInfo: TextView
    private lateinit var list: ListView
    private lateinit var emptyText: TextView
    private lateinit var trashBtn: Button
    private lateinit var foreverBtn: Button
    private lateinit var playerBar: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var playerTime: TextView
    private val adapter = ClipAdapter()
    private val folderAdapter = FolderAdapter()

    /** All call recordings of one contact (or one number when the name is not known). */
    class Folder(val key: String, val clips: List<Audio.Clip>) {
        val name: String = clips.firstNotNullOfOrNull { it.contact } ?: clips.firstNotNullOfOrNull { it.number } ?: key
        val numbers: List<String> = clips.mapNotNull { it.number }.distinct()
        val totalMs: Long = clips.sumOf { it.durationMs }
        val bytes: Long = clips.sumOf { it.size }
        val last: Long = clips.maxOf { it.at }
        val first: Long = clips.minOf { it.at }
        val incoming: Int = clips.count { it.direction == "Incoming" }
        val outgoing: Int = clips.count { it.direction == "Outgoing" }
    }

    private val clipSorts = listOf(
        "Newest first", "Oldest first", "Biggest first", "Smallest first", "Longest first", "Shortest first", "Name A to Z", "Name Z to A",
    )
    private val folderSorts = listOf("Largest first", "Smallest first", "Longest total first", "Latest call first", "Name A to Z")
    private val inFolderList: Boolean get() = wantKind == "call_recording" && folder == null

    private var player: MediaPlayer? = null
    private var playing: String? = null
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            try {
                playerTime.text = "${Audio.duration(p.currentPosition.toLong())} / ${Audio.duration(p.duration.toLong())}"
            } catch (_: Exception) {}
            ui.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        wantKind = intent.getStringExtra(EXTRA_KIND)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        head.addView(Ui.header(this, text("Audio", 24f, Ui.INK, bold = true)))
        status = text("Scanning audio…", 13f, Ui.MUTED).also { head.addView(it) }
        search = EditText(this).apply {
            hint = "Search name, number or file"
            textSize = 14f
            setSingleLine(true)
            background = Ui.shape(this@AudioActivity, Ui.CARD, 14, Ui.LINE)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = applyFilter()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        head.addView(search, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        kindSpinner = Spinner(this)
        head.addView(kindSpinner, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        val prefs = getSharedPreferences("clean", Context.MODE_PRIVATE)
        sortMode = prefs.getInt("audio_order", 2).coerceIn(0, clipSorts.size - 1)
        folderSort = prefs.getInt("call_folder_order", 0).coerceIn(0, folderSorts.size - 1)
        sortSpinner = Spinner(this)
        head.addView(sortSpinner, LinearLayout.LayoutParams(MATCH, WRAP))
        folderBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(this@AudioActivity, Ui.SOFT, 16)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        folderInfo = text("", 13f, Ui.INK).also { folderBar.addView(it) }
        val folderBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        folderBtns.addView(button("‹ All contacts", false) { closeFolder() }, weight())
        folderBtns.addView(button("Save details (CSV)", false) { saveCsv() }, weight())
        folderBar.addView(folderBtns)
        head.addView(folderBar, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        // Call recordings list: put each person's recordings into a real folder with their name
        callBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(this@AudioActivity, Ui.SOFT, 16)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        callInfo = text("", 13f, Ui.INK).also { callBar.addView(it) }
        val callBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        callBtns.addView(button("Move into name folders", true) { confirmNameFolders() }, weight())
        callBtns.addView(button("Put back", false) { confirmPutBack() }, weight())
        callBar.addView(callBtns)
        head.addView(callBar, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        val selBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        selBar.addView(button("Select all shown", false) {
            if (inFolderList) shownFolders.forEach { f -> f.clips.forEach { selected.add(it.path) } } else shown.forEach { selected.add(it.path) }
            selectionChanged()
        }, weight())
        selBar.addView(button("Clear selection", false) { selected.clear(); selectionChanged() }, weight())
        head.addView(selBar)
        root.addView(head)

        emptyText = text("", 14f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(32), dp(24), dp(32))
            visibility = View.GONE
        }
        root.addView(emptyText, LinearLayout.LayoutParams(MATCH, WRAP))
        list = ListView(this).apply {
            adapter = this@AudioActivity.adapter
            divider = null
            setOnItemClickListener { _, _, pos, _ -> if (inFolderList) openFolder(shownFolders[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> if (inFolderList) openFolder(shownFolders[pos]); true }
        }
        root.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))

        playerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(10), dp(8))
            setBackgroundColor(Ui.SOFT)
            visibility = View.GONE
        }
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        playerTitle = text("", 13f, Ui.INK, bold = true).apply { setSingleLine(true) }
        playerTime = text("", 12f, Ui.ACCENT)
        names.addView(playerTitle)
        names.addView(playerTime)
        playerBar.addView(names, LinearLayout.LayoutParams(0, WRAP, 1f))
        playerBar.addView(button("Stop", false) { stop() })
        root.addView(playerBar)

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
            setBackgroundColor(Ui.CARD)
        }
        trashBtn = button("Move to trash", true) { confirmTrash() }.also { bottom.addView(it, weight()) }
        foreverBtn = button("Delete forever", true) { confirmForever() }.apply {
            background = Ui.shape(this@AudioActivity, Ui.BAD_FILL, 16)
        }.also { bottom.addView(it, weight()) }
        root.addView(cloudBtn)
        root.addView(bottom)

        setContentView(root)
        bin.tip()
        load()
    }

    override fun onPause() {
        super.onPause()
        stop()
    }

    @Deprecated("Back closes an open call-recording folder first")
    override fun onBackPressed() {
        if (folder != null) closeFolder() else super.onBackPressed()
    }

    private fun openFolder(f: Folder) {
        folder = f.key
        search.setText("")
        applyFilter()
    }

    private fun closeFolder() {
        folder = null
        applyFilter()
    }

    /** One folder per contact; a number seen with a name anywhere goes into that name's folder. */
    private fun buildFolders() {
        val calls = all.filter { it.kind == "call_recording" }
        val nameOf = HashMap<String, String>()
        for (c in calls) if (c.number != null && c.contact != null) nameOf.putIfAbsent(c.number, c.contact)
        folders = calls.groupBy { c -> c.contact ?: c.number?.let { nameOf[it] ?: it } ?: "Unknown caller" }
            .map { (k, v) -> Folder(k, v.sortedByDescending { it.at }) }
    }

    private fun setupSortSpinner() {
        val folderMode = inFolderList
        val opts = if (folderMode) folderSorts else clipSorts
        sortSpinner.onItemSelectedListener = null
        sortSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opts.map { "Sort: $it" })
        sortSpinner.setSelection(if (folderMode) folderSort else sortMode, false)
        sortSpinner.tag = folderMode
        sortSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val e = getSharedPreferences("clean", Context.MODE_PRIVATE).edit()
                if (inFolderList) { folderSort = pos; e.putInt("call_folder_order", pos) } else { sortMode = pos; e.putInt("audio_order", pos) }
                e.apply()
                applyFilter()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun sortClips(l: List<Audio.Clip>): List<Audio.Clip> = when (sortMode) {
        1 -> l.sortedBy { it.at }
        2 -> l.sortedByDescending { it.size }
        3 -> l.sortedBy { it.size }
        4 -> l.sortedByDescending { it.durationMs }
        5 -> l.sortedBy { it.durationMs }
        6 -> l.sortedBy { it.title.lowercase(Locale.ROOT) }
        7 -> l.sortedByDescending { it.title.lowercase(Locale.ROOT) }
        else -> l.sortedByDescending { it.at }
    }

    /** By storage: the contact whose recordings take the most space on top. */
    private fun sortFolders(l: List<Folder>): List<Folder> = when (folderSort) {
        1 -> l.sortedWith(compareBy<Folder> { it.bytes }.thenBy { it.name.lowercase(Locale.ROOT) })
        2 -> l.sortedByDescending { it.totalMs }
        3 -> l.sortedByDescending { it.last }
        4 -> l.sortedBy { it.name.lowercase(Locale.ROOT) }
        else -> l.sortedWith(compareByDescending<Folder> { it.bytes }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    private fun folderText(f: Folder): String {
        val sb = StringBuilder()
        sb.append(f.name).append('\n')
        if (f.numbers.isNotEmpty() && f.numbers != listOf(f.name)) sb.append("Number: ").append(f.numbers.joinToString(", ")).append('\n')
        sb.append(Ui.count(f.clips.size, "recording")).append("  •  ").append(Audio.duration(f.totalMs)).append(" total  •  ").append(mb(f.bytes)).append('\n')
        if (f.incoming + f.outgoing > 0) sb.append("${f.incoming} incoming, ${f.outgoing} outgoing\n")
        sb.append("First call: ").append(whenText(f.first)).append('\n')
        sb.append("Last call: ").append(whenText(f.last))
        return sb.toString()
    }

    /** Writes the shown call recordings (one folder, or all folders) to Download/SiftClean as CSV. */
    private fun saveCsv() {
        val clips = folders.firstOrNull { it.key == folder }?.clips ?: folders.flatMap { it.clips }
        if (clips.isEmpty()) { toast("No call recordings to save"); return }
        val name = folders.firstOrNull { it.key == folder }?.name ?: "all"
        Thread {
            val msg = try {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SiftClean")
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                val safe = name.replace(Regex("[^A-Za-z0-9\\p{L}_ -]"), "").trim().ifEmpty { "contact" }.take(40)
                val f = if (dir.isDirectory || dir.mkdirs()) File(dir, "call-recordings-$safe-$stamp.csv")
                else File(getExternalFilesDir(null), "call-recordings-$safe-$stamp.csv")
                fun q(v: String) = "\"" + v.replace("\"", "\"\"") + "\""
                f.bufferedWriter(Charsets.UTF_8).use { w ->
                    w.write("\uFEFFcontact,number,call,call_time,length,size_kb,file,folder\n")
                    for (c in clips) {
                        w.write(listOf(
                            q(c.contact ?: ""), q(c.number ?: ""), q(c.direction ?: ""), q(if (c.callAt > 0) whenText(c.callAt) else whenText(c.modified)),
                            q(Audio.duration(c.durationMs)), (c.size / 1024).toString(), q(c.name), q(File(c.path).parent ?: ""),
                        ).joinToString(",") + "\n")
                    }
                }
                "Saved ${Ui.count(clips.size, "recording")} to ${f.absolutePath}"
            } catch (e: Exception) {
                "Could not save: ${e.message}"
            }
            CleanLog.add("AUDIO: $msg")
            runOnUiThread { toast(msg) }
        }.start()
    }

    // ------------------------------------------------------------- data

    private fun load() {
        status.text = "Scanning audio…"
        Thread {
            val r = try { Audio.scan(this) } catch (e: Exception) { Audio.Result(emptyList()) }
            runOnUiThread {
                all = r.clips
                selected.retainAll(all.map { it.path }.toSet())
                buildFolders()
                if (folders.none { it.key == folder }) folder = null
                // Only kinds with files, the most storage first; the one that was opened stays even when it is empty now.
                val ordered = Audio.KINDS.keys.filter { !r.byKind[it].isNullOrEmpty() || it == wantKind }.sortedByDescending { k -> r.byKind[k]?.sumOf { it.size } ?: 0L }
                kinds = listOf<String?>(null) + ordered
                val labels = listOf("All audio (${Ui.size(all.sumOf { it.size })})") + ordered.map { k -> "${Audio.KINDS[k]} (${Ui.size(r.byKind[k]?.sumOf { it.size } ?: 0L)})" }
                kindSpinner.onItemSelectedListener = null
                kindSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
                kindSpinner.setSelection(kinds.indexOf(wantKind).coerceAtLeast(0), false)
                kindSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        wantKind = kinds[pos]
                        folder = null
                        applyFilter()
                    }
                    override fun onNothingSelected(p: AdapterView<*>?) {}
                }
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase(Locale.ROOT)
        if (sortSpinner.tag != inFolderList) setupSortSpinner()
        val open = folders.firstOrNull { it.key == folder }
        shownFolders = if (inFolderList) sortFolders(folders.filter { f ->
            q.isEmpty() || f.name.lowercase(Locale.ROOT).contains(q) || f.numbers.any { it.contains(q) }
        }) else emptyList()
        shown = sortClips(all.filter { c ->
            (wantKind == null || c.kind == wantKind) &&
                (open == null || c in open.clips) &&
                (q.isEmpty() || c.name.lowercase(Locale.ROOT).contains(q) ||
                    (c.contact?.lowercase(Locale.ROOT)?.contains(q) ?: false) || (c.number?.contains(q) ?: false))
        })
        folderBar.visibility = if (open != null) View.VISIBLE else View.GONE
        val named = folders.filter { it.key != "Unknown caller" }
        val inNameFolders = named.sumOf { f -> f.clips.count { inNameFolder(it, f) } }
        callBar.visibility = if (inFolderList && q.isEmpty() && named.isNotEmpty()) View.VISIBLE else View.GONE
        callInfo.text = "On the phone: ${Ui.count(inNameFolders, "recording")} of ${named.sumOf { it.clips.size }} " +
            "are in a folder with the person's name (Call Recordings/<Name>/)."
        if (open != null) folderInfo.text = folderText(open)
        val want = if (inFolderList) folderAdapter else adapter
        if (list.adapter !== want) list.adapter = want
        emptyText.visibility = if ((if (inFolderList) shownFolders.isEmpty() else shown.isEmpty())) View.VISIBLE else View.GONE
        emptyText.text = when {
            q.isNotEmpty() -> "Nothing matches \"$q\"."
            wantKind == "call_recording" ->
                "No call recordings on this phone.\n\nTurn on call recording in the Phone app; recordings saved in " +
                    "Music/Recordings/Call Recordings (or the phone's own call recording folder) show up here after Scan audio."
            wantKind != null -> "No ${Audio.KINDS[wantKind]?.lowercase(Locale.ROOT)} on this phone."
            else -> "No audio found. Allow audio access in Settings, then Scan audio."
        }
        adapter.notifyDataSetChanged()
        selectionChanged()
    }

    private fun selectedClips() = all.filter { it.path in selected }

    private fun inNameFolder(c: Audio.Clip, f: Folder) = java.io.File(c.path).parentFile?.name == Audio.folderName(f.key)

    private fun confirmNameFolders() {
        val named = folders.filter { it.key != "Unknown caller" }
        val todo = named.sumOf { f -> f.clips.count { !inNameFolder(it, f) } }
        if (todo == 0) { toast("Every named recording is already in its person's folder"); return }
        val unknown = folders.firstOrNull { it.key == "Unknown caller" }?.clips?.size ?: 0
        android.app.AlertDialog.Builder(this)
            .setTitle("Move ${Ui.count(todo, "recording")} into name folders?")
            .setMessage(
                "Each person's recordings go into a folder with their name, for example Call Recordings/${named.first().name}/. " +
                    "${Ui.count(named.size, "folder")} in all; nothing is deleted." +
                    (if (unknown > 0) "\n\n${Ui.count(unknown, "recording")} with no name or number stay where they are." else "") +
                    "\n\nThe Phone app's own list of call recordings may stop showing them. Put back undoes this.",
            )
            .setPositiveButton("Move") { _, _ -> runMove { Audio.moveIntoNameFolders(this, named.associate { it.key to it.clips }) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmPutBack() {
        val named = folders.filter { it.key != "Unknown caller" }
        val clips = named.flatMap { f -> f.clips.filter { inNameFolder(it, f) } }
        if (clips.isEmpty()) { toast("No recordings are in name folders"); return }
        android.app.AlertDialog.Builder(this)
            .setTitle("Put ${Ui.count(clips.size, "recording")} back?")
            .setMessage("They move out of the name folders, back into the call recording folder, and the empty name folders are removed.")
            .setPositiveButton("Put back") { _, _ -> runMove { Audio.putBack(this, clips) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runMove(work: () -> String) {
        status.text = "Moving recordings…"
        Thread {
            val msg = try { work() } catch (e: Exception) { "ERROR ${e.javaClass.simpleName}: ${e.message}" }
            CleanLog.add(msg)
            runOnUiThread {
                toast(msg.substringAfter(": "))
                selected.clear()
                list.postDelayed({ load() }, 800)
            }
        }.start()
    }

    private val bin by lazy { Bin.on(this) }

    /** Swiped away: to the trash, with Undo. */
    private fun remove(c: Audio.Clip) {
        if (playing == c.path) stop()
        bin.delete(Stock.ofClip(c), Audio.KINDS[c.kind] ?: "Audio", gone = { selected.remove(c.path); load() }, back = { load() })
    }

    private fun toggle(c: Audio.Clip) {
        if (!selected.remove(c.path)) selected.add(c.path)
        selectionChanged()
    }

    private val cloudBtn by lazy { Cloud.Button(this, { selectedClips().map { Stock.ofClip(it) } }) { load() } }

    private fun selectionChanged() {
        val sel = selectedClips()
        val dur = shown.sumOf { it.durationMs }
        status.text = (if (inFolderList) "${Ui.count(shownFolders.size, "contact")}  •  " else "") +
            "${Ui.count(shown.size, "file")}  •  ${mb(shown.sumOf { it.size })}  •  ${Audio.duration(dur)} total" +
            "  •  selected ${sel.size} (${mb(sel.sumOf { it.size })})"
        val move = forTrash()
        trashBtn.text = if (sel.isEmpty()) "Move all to trash (${move.size})" else "Move to trash (${sel.size})"
        foreverBtn.text = "Delete forever (${sel.size})"
        cloudBtn.update()
        val on = sel.isNotEmpty()
        trashBtn.isEnabled = move.isNotEmpty()
        foreverBtn.isEnabled = on
        trashBtn.alpha = if (move.isNotEmpty()) 1f else 0.5f
        foreverBtn.alpha = if (on) 1f else 0.5f
        adapter.notifyDataSetChanged()
        folderAdapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------ playback

    private fun play(c: Audio.Clip) {
        if (playing == c.path) { stop(); return }
        stop()
        try {
            val p = MediaPlayer()
            p.setDataSource(c.path)
            p.setOnCompletionListener { stop() }
            p.prepare()
            p.start()
            player = p
            playing = c.path
            playerTitle.text = c.title
            playerBar.visibility = View.VISIBLE
            ui.post(tick)
        } catch (e: Exception) {
            toast("Cannot play this file here: ${e.message ?: e.javaClass.simpleName}")
            stop()
        }
        adapter.notifyDataSetChanged()
    }

    private fun stop() {
        ui.removeCallbacks(tick)
        try { player?.stop() } catch (_: Exception) {}
        player?.release()
        player = null
        playing = null
        if (::playerBar.isInitialized) playerBar.visibility = View.GONE
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------ details

    private fun details(c: Audio.Clip) {
        val sb = StringBuilder()
        if (c.kind == "call_recording") {
            sb.append("Contact: ").append(c.contact ?: "(not in the file name)").append('\n')
            sb.append("Number: ").append(c.number ?: "(not in the file name)").append('\n')
            if (c.direction != null) sb.append("Call: ").append(c.direction).append('\n')
            sb.append("Call time: ").append(if (c.callAt > 0) whenText(c.callAt) else "(not in the file name)").append('\n')
        }
        sb.append("Length: ").append(Audio.duration(c.durationMs)).append('\n')
        sb.append("Size: ").append(mb(c.size)).append('\n')
        sb.append("Format: ").append(c.ext.uppercase(Locale.ROOT)).append(if (c.mime.isNotBlank()) " (${c.mime})" else "").append('\n')
        sb.append("Kind: ").append(Audio.KINDS[c.kind]).append('\n')
        sb.append("File date: ").append(whenText(c.modified)).append('\n')
        sb.append("\n").append(c.path)
        AlertDialog.Builder(this)
            .setTitle(c.title)
            .setMessage(sb.toString())
            .setPositiveButton(if (playing == c.path) "Stop" else "Play") { _, _ -> play(c) }
            .setNeutralButton("Open in player") { _, _ -> openExternal(c) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openExternal(c: Audio.Clip) {
        val uri = Audio.uri(c)
        if (uri == null) {
            toast("Not in the phone's media list; play it here instead")
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            toast("No app to open audio")
        }
    }

    // ------------------------------------------------------------- remove

    /** The ticked files, or all that are shown when none is ticked. */
    private fun forTrash() = selectedClips().ifEmpty { shown.filter { !FileGroups.onCard(it.path) } }

    private fun confirmTrash() {
        val sel = forTrash()
        if (sel.isEmpty()) return
        val calls = sel.count { it.kind == "call_recording" }
        AlertDialog.Builder(this)
            .setTitle("Move ${Ui.count(sel.size, "file")} to trash?")
            .setMessage("${mb(sel.sumOf { it.size })} goes to the Trash. You can restore it for 7 days." +
                if (calls > 0) "\n\n$calls of them are call recordings." else "")
            .setPositiveButton("Move to trash") { _, _ -> runRemove(sel, forever = false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmForever() {
        val sel = selectedClips()
        if (sel.isEmpty()) return
        val calls = sel.count { it.kind == "call_recording" }
        AlertDialog.Builder(this)
            .setTitle("Delete ${Ui.count(sel.size, "file")} forever?")
            .setMessage("${mb(sel.sumOf { it.size })} will be deleted from the phone. This cannot be undone." +
                if (calls > 0) "\n\n$calls of them are call recordings." else "")
            .setPositiveButton("Delete forever") { _, _ -> runRemove(sel, forever = true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runRemove(sel: List<Audio.Clip>, forever: Boolean) {
        stop()
        status.text = "Removing ${Ui.count(sel.size, "file")}…"
        trashBtn.isEnabled = false
        foreverBtn.isEnabled = false
        Thread {
            val msg = try {
                if (forever) Audio.deleteForever(this, sel) else Audio.moveToTrash(this, sel)
            } catch (e: Exception) {
                "ERROR ${e.javaClass.simpleName}: ${e.message}"
            }
            CleanLog.add(msg)
            runOnUiThread {
                toast(msg)
                selected.removeAll(sel.map { it.path }.toSet())
                list.postDelayed({ load() }, 1200)
            }
        }.start()
    }

    // ------------------------------------------------------------- list

    private class Holder(val check: CheckBox, val play: TextView, val title: TextView, val sub: TextView, val third: TextView) {
        var path = ""
    }

    private inner class ClipAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? SwipeRow ?: makeRow()
            val h = row.tag as Holder
            val c = shown[position]
            row.bind(c.path, c.title, Cloud.button(this@AudioActivity, Stock.ofClip(c)), if (FileGroups.onCard(c.path)) null else ({ remove(c) }))
            row.front.setOnClickListener { toggle(c) }
            row.front.setOnLongClickListener { details(c); true }
            h.path = c.path
            h.check.isChecked = c.path in selected
            h.title.text = c.title
            h.sub.text = "${whenText(c.at)}  •  ${Audio.duration(c.durationMs)}  •  ${mb(c.size)}  •  ${c.ext.uppercase(Locale.ROOT)}"
            h.third.text = when {
                c.kind == "call_recording" -> listOfNotNull(c.direction, c.number?.takeIf { c.contact != null }, "Call recording").joinToString("  •  ")
                else -> "${Audio.KINDS[c.kind]}  •  ${File(c.path).parentFile?.name ?: ""}"
            }
            val on = playing == c.path
            h.play.text = if (on) "❚❚" else "▶"
            h.play.background = Ui.shape(this@AudioActivity, if (on) Ui.ACCENT else Ui.SOFT, 999)
            h.play.setTextColor(if (on) Color.WHITE else Ui.ACCENT)
            h.play.setOnClickListener { play(c) }
            return row
        }

        private fun makeRow(): SwipeRow {
            val r = LinearLayout(this@AudioActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(12), dp(8))
                setBackgroundColor(Ui.CARD)
            }
            val check = CheckBox(this@AudioActivity).apply { isClickable = false; isFocusable = false }
            r.addView(check)
            val play = text("▶", 16f, Ui.ACCENT, bold = true).apply {
                gravity = Gravity.CENTER
                contentDescription = "Play"
                isFocusable = false
            }
            r.addView(play, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) })
            val texts = LinearLayout(this@AudioActivity).apply { orientation = LinearLayout.VERTICAL }
            val title = text("", 15f, Ui.INK).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setSingleLine(true)
            }
            val sub = text("", 12f, Ui.MUTED).apply { setSingleLine(true) }
            val third = text("", 12f, Ui.ACCENT).apply { setSingleLine(true) }
            texts.addView(title)
            texts.addView(sub)
            texts.addView(third)
            r.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            return SwipeRow(this@AudioActivity, r).apply { tag = Holder(check, play, title, sub, third) }
        }
    }

    /** Folder rows: contact, how many recordings, total length, last call. */
    private inner class FolderAdapter : BaseAdapter() {
        override fun getCount() = shownFolders.size
        override fun getItem(position: Int) = shownFolders[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView ?: makeFolderRow()
            val h = row.tag as Holder
            val f = shownFolders[position]
            val picked = f.clips.count { it.path in selected }
            h.check.isChecked = picked == f.clips.size
            h.play.text = f.clips.size.toString()
            h.title.text = f.name
            h.sub.text = "${Ui.count(f.clips.size, "recording")}  •  ${Audio.duration(f.totalMs)}  •  ${mb(f.bytes)}"
            h.third.text = "Last call ${whenText(f.last)}" + (f.numbers.firstOrNull()?.takeIf { it != f.name }?.let { "  •  $it" } ?: "") +
                (if (picked in 1 until f.clips.size) "  •  $picked selected" else "")
            return row
        }

        private fun makeFolderRow(): View {
            val r = LinearLayout(this@AudioActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(12), dp(8))
                setBackgroundColor(Ui.CARD)
            }
            val check = CheckBox(this@AudioActivity).apply { isClickable = false; isFocusable = false; visibility = View.GONE }
            r.addView(check)
            val count = text("", 15f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.shape(this@AudioActivity, Ui.ACCENT, 12)
            }
            r.addView(count, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4); rightMargin = dp(12) })
            val texts = LinearLayout(this@AudioActivity).apply { orientation = LinearLayout.VERTICAL }
            val title = text("", 15f, Ui.INK).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setSingleLine(true) }
            val sub = text("", 12f, Ui.MUTED).apply { setSingleLine(true) }
            val third = text("", 12f, Ui.ACCENT).apply { setSingleLine(true) }
            texts.addView(title)
            texts.addView(sub)
            texts.addView(third)
            r.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            r.addView(text("›", 22f, Ui.MUTED).apply { setPadding(dp(8), 0, dp(4), 0) })
            r.tag = Holder(check, count, title, sub, third)
            return r
        }
    }

    // -------------------------------------------------------------- UI bits

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun whenText(ms: Long) = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.US).format(Date(ms))
    private fun mb(bytes: Long) = Ui.size(bytes)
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
        background = if (primary) Ui.primary(this@AudioActivity) else Ui.shape(this@AudioActivity, Ui.CARD, 16, Ui.LINE)
        stateListAnimator = null
        setOnClickListener { action() }
    }
}
