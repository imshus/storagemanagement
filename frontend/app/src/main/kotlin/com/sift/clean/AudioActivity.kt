package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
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
 * person's recordings with their details, and can be saved as a CSV file. Files that are only in the
 * cloud are listed too, with a green cloud.
 */
class AudioActivity : Activity(), PickBar.Page {

    companion object {
        const val EXTRA_KIND = "kind"
    }

    private var all: List<Audio.Clip> = emptyList()
    private var shown: List<Audio.Clip> = emptyList()
    /** The paths in [shown] that are only in the cloud. [all] never has them, so nothing here can delete them. */
    private var far: Set<String> = emptySet()
    private fun here() = shown.filter { it.path !in far }
    private val selected = HashSet<String>()
    private var kinds: List<String?> = listOf(null)
    private var wantKind: String? = null
    /** The call-recording folder open now (contact name or number), or null for the folder list. */
    private var folder: String? = null
    private var folders: List<Folder> = emptyList()
    private var shownFolders: List<Folder> = emptyList()
    private var sortMode = 0
    private var folderSort = 0

    private lateinit var kit: Kit
    private lateinit var heading: TextView
    private lateinit var meta: Kit.Meta
    private lateinit var find: SearchBox
    private lateinit var kindOf: Kit.Drop
    private lateinit var order: Kit.Drop
    /** "Scanning audio…", while it lasts. */
    private lateinit var status: TextView
    private lateinit var folderBar: LinearLayout
    private lateinit var callBar: LinearLayout
    private lateinit var callInfo: TextView
    private lateinit var folderInfo: TextView
    /** The files, and the people with call recordings; one of the two is on screen. */
    private lateinit var list: CardList<Audio.Clip, FileRow>
    private lateinit var people: CardList<Folder, Person>
    private lateinit var allClips: CheckDot
    private lateinit var allPeople: CheckDot
    private lateinit var allClipsRow: View
    private lateinit var allPeopleRow: View
    private lateinit var playerBar: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var playerTime: TextView

    private class Person(val row: Kit.Row, val letter: TextView, val size: TextView, val check: CheckDot, val tick: View)

    /** All call recordings of one contact (or one number when the name is not known). */
    class Folder(val key: String, val clips: List<Audio.Clip>, val far: List<Audio.Clip>) {
        private val both = clips + far
        val name: String = both.firstNotNullOfOrNull { it.contact } ?: both.firstNotNullOfOrNull { it.number } ?: key
        val numbers: List<String> = both.mapNotNull { it.number }.distinct()
        val totalMs: Long = clips.sumOf { it.durationMs }
        val bytes: Long = clips.sumOf { it.size }
        /** With the cloud: a folder keeps its place when its files go there. */
        val all: Long = both.sumOf { it.size }
        val last: Long = both.maxOf { it.at }
        val first: Long = both.minOf { it.at }
        val incoming: Int = both.count { it.direction == "Incoming" }
        val outgoing: Int = both.count { it.direction == "Outgoing" }
    }

    private val clipSorts = listOf(
        "Newest first", "Oldest first", "Largest first", "Smallest first", "Longest first", "Shortest first", "Name A to Z", "Name Z to A",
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

        kit = Kit(this)
        val prefs = kit.prefs()
        sortMode = prefs.getInt("audio_order", 2).coerceIn(0, clipSorts.size - 1)
        folderSort = prefs.getInt("call_folder_order", 0).coerceIn(0, folderSorts.size - 1)
        val root = kit.column()
        val head = kit.column().apply { setPadding(kit.dp(16), kit.dp(14), kit.dp(16), kit.dp(4)) }
        heading = kit.text("Audio", 18f, weight = 700)
        meta = Kit.Meta(kit)
        head.addView(Ui.header(this, heading, meta.view))
        find = SearchBox(kit, "Search name, number or file") { applyFilter() }
        head.addView(find.view, kit.lp(kit.MATCH, kit.dp(46), t = 12))
        kindOf = kit.drop("Kind", listOf("All audio"), 0) { i -> wantKind = kinds[i]; folder = null; applyFilter(); top() }
        order = kit.drop("Order", clipSorts, sortMode) { i ->
            if (inFolderList) { folderSort = i; prefs.edit().putInt("call_folder_order", i).apply() } else { sortMode = i; prefs.edit().putInt("audio_order", i).apply() }
            applyFilter()
            top()
        }
        head.addView(kit.two(kindOf.view, order.view), kit.lp(t = 8))
        // What plays stays on screen while the list below it is scrolled.
        playerBar = kit.across().apply {
            background = Ui.shape(context, Ui.SOFT, 14)
            setPadding(kit.dp(14), kit.dp(6), kit.dp(6), kit.dp(6))
            visibility = View.GONE
        }
        val names = kit.column()
        playerTitle = with(kit) { text("", 12.5f, weight = 600).oneLine() }
        playerTime = kit.text("", 12f, Ui.ACCENT)
        names.addView(playerTitle)
        names.addView(playerTime)
        playerBar.addView(names, kit.lp(0, kit.WRAP, 1f))
        playerBar.addView(kit.pill("Stop") { stop() })
        head.addView(playerBar, kit.lp(t = 8))
        root.addView(head)

        // The files.
        val clipsTop = kit.column()
        status = kit.text("Scanning audio…", 12f, Ui.MUTED).also { clipsTop.addView(it, kit.lp(l = 4, t = 4, r = 4, b = 4)) }
        folderBar = kit.card(clipsTop).apply { visibility = View.GONE }
        folderInfo = kit.text("", 12.5f).also { folderBar.addView(it) }
        folderBar.addView(kit.link("Save details (CSV)") { saveCsv() })
        allClips = CheckDot(this)
        allClipsRow = kit.selectAll(allClips) { tickAll(here().map { it.path }) }
        clipsTop.addView(allClipsRow)
        list = CardList(kit, { FileRow(kit, it) }, ::bind)
        list.header(clipsTop)
        list.start()
        list.show(emptyList(), "Scanning audio…")

        // The people with call recordings; each one's recordings can go into a real folder with their name.
        val peopleTop = kit.column()
        callBar = kit.card(peopleTop).apply { visibility = View.GONE }
        callInfo = kit.text("", 12.5f).also { callBar.addView(it) }
        val b = LinearLayout(this)
        b.addView(kit.link("Move into name folders") { confirmNameFolders() }, kit.lp(kit.WRAP, kit.WRAP, r = 16))
        b.addView(kit.link("Put back") { confirmPutBack() }, kit.lp(kit.WRAP, kit.WRAP))
        callBar.addView(b)
        allPeople = CheckDot(this)
        allPeopleRow = kit.selectAll(allPeople) { tickAll(shownFolders.flatMap { it.clips }.map { it.path }) }
        peopleTop.addView(allPeopleRow)
        people = CardList(kit, ::makePerson, ::bindPerson)
        people.header(peopleTop)
        people.start()
        people.view.visibility = View.GONE

        val lists = FrameLayout(this)
        lists.addView(list.view, FrameLayout.LayoutParams(kit.MATCH, kit.MATCH))
        lists.addView(people.view, FrameLayout.LayoutParams(kit.MATCH, kit.MATCH))
        root.addView(lists, LinearLayout.LayoutParams(kit.MATCH, 0, 1f))
        setContentView(bar.over(root))
        bin.tip()
        load()
    }

    private fun top() { list.view.setSelection(0); people.view.setSelection(0) }

    /** Ticks all of them, or none when they are ticked already. */
    private fun tickAll(paths: List<String>) {
        if (selected.containsAll(paths)) selected.removeAll(paths.toSet()) else selected.addAll(paths)
        selectionChanged()
    }

    override fun onResume() {
        super.onResume()
        if (ViewerActivity.takeGone().isNotEmpty()) load()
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
        find.empty()
        applyFilter()
        list.view.setSelection(0)
    }

    private fun closeFolder() {
        folder = null
        applyFilter()
    }

    /** One folder per contact; a number seen with a name anywhere goes into that name's folder. */
    private fun buildFolders() {
        val calls = Cloud.with(all, Cloud.away.clips) { it.path }.filter { it.kind == "call_recording" }
        val nameOf = HashMap<String, String>()
        for (c in calls) if (c.number != null && c.contact != null) nameOf.putIfAbsent(c.number, c.contact)
        folders = calls.groupBy { c -> c.contact ?: c.number?.let { nameOf[it] ?: it } ?: "Unknown caller" }
            .map { (k, v) -> v.sortedByDescending { it.at }.partition { it.path !in far }.let { (here, away) -> Folder(k, here, away) } }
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
        1 -> l.sortedWith(compareBy<Folder> { it.all }.thenBy { it.name.lowercase(Locale.ROOT) })
        2 -> l.sortedByDescending { it.totalMs }
        3 -> l.sortedByDescending { it.last }
        4 -> l.sortedBy { it.name.lowercase(Locale.ROOT) }
        else -> l.sortedWith(compareByDescending<Folder> { it.all }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    private fun folderText(f: Folder): String {
        val sb = StringBuilder()
        if (f.numbers.isNotEmpty() && f.numbers != listOf(f.name)) sb.append("Number: ").append(f.numbers.joinToString(", ")).append('\n')
        sb.append(Cloud.count(f.clips.size, f.far.size, "recording"))
        if (f.clips.isNotEmpty()) sb.append("  •  ").append(Audio.duration(f.totalMs)).append(" total  •  ").append(mb(f.bytes))
        sb.append('\n')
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
        say("Scanning audio…")
        Thread {
            val r = try { Audio.scan(this) } catch (e: Exception) { Audio.Result(emptyList()) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                say(null)
                all = r.clips
                selected.retainAll((all + Cloud.away.clips).mapTo(HashSet()) { it.path })
                val away = Cloud.away.clips.mapTo(HashSet()) { it.kind }
                // Only kinds with files, the most storage first; the one that was opened stays even when it is empty now.
                val ordered = Audio.KINDS.keys.filter { !r.byKind[it].isNullOrEmpty() || it in away || it == wantKind }.sortedByDescending { k -> r.byKind[k]?.sumOf { it.size } ?: 0L }
                kinds = listOf<String?>(null) + ordered
                kindOf.set(listOf("All audio") + ordered.map { k -> "${Audio.KINDS[k]} · ${Ui.size(r.byKind[k]?.sumOf { it.size } ?: 0L)}" }, kinds.indexOf(wantKind).coerceAtLeast(0))
                applyFilter()
            }
        }.start()
    }

    private fun say(t: String?) {
        status.text = t ?: ""
        status.visibility = if (t == null) View.GONE else View.VISIBLE
    }

    private fun applyFilter() {
        val q = find.text.trim().lowercase(Locale.ROOT)
        val away = Cloud.away.clips
        far = away.mapTo(HashSet()) { it.path }
        all = all.filter { it.path !in far }
        buildFolders()
        if (folders.none { it.key == folder }) folder = null
        if (inFolderList) order.set(folderSorts, folderSort) else order.set(clipSorts, sortMode)
        val open = folders.firstOrNull { it.key == folder }
        shownFolders = if (inFolderList) sortFolders(folders.filter { f ->
            q.isEmpty() || f.name.lowercase(Locale.ROOT).contains(q) || f.numbers.any { it.contains(q) }
        }) else emptyList()
        shown = sortClips(Cloud.with(all, away) { it.path }.filter { c ->
            (wantKind == null || c.kind == wantKind) &&
                (open == null || c in open.clips || c in open.far) &&
                (q.isEmpty() || c.name.lowercase(Locale.ROOT).contains(q) ||
                    (c.contact?.lowercase(Locale.ROOT)?.contains(q) ?: false) || (c.number?.contains(q) ?: false))
        })
        folderBar.visibility = if (open != null) View.VISIBLE else View.GONE
        val named = folders.filter { it.key != "Unknown caller" && it.clips.isNotEmpty() }
        val inNameFolders = named.sumOf { f -> f.clips.count { inNameFolder(it, f) } }
        callBar.visibility = if (inFolderList && q.isEmpty() && named.isNotEmpty()) View.VISIBLE else View.GONE
        callInfo.text = "On the phone: ${Ui.count(inNameFolders, "recording")} of ${named.sumOf { it.clips.size }} " +
            "are in a folder with the person's name (Call Recordings/<Name>/)."
        if (open != null) folderInfo.text = folderText(open)
        heading.text = open?.name ?: "Audio"
        people.view.visibility = if (inFolderList) View.VISIBLE else View.GONE
        list.view.visibility = if (inFolderList) View.GONE else View.VISIBLE
        val none = when {
            q.isNotEmpty() -> "Nothing matches \"$q\"."
            wantKind == "call_recording" ->
                "No call recordings on this phone.\n\nTurn on call recording in the Phone app; recordings saved in " +
                    "Music/Recordings/Call Recordings (or the phone's own call recording folder) show up here."
            wantKind != null -> "No ${Audio.KINDS[wantKind]?.lowercase(Locale.ROOT)} on this phone."
            else -> "No audio found. Allow audio access in Settings."
        }
        list.show(shown, none)
        people.show(shownFolders, none)
        selectionChanged()
    }

    /** Also those in the cloud: they can be moved back. */
    private fun selectedClips() = Cloud.with(all, Cloud.away.clips) { it.path }.filter { it.path in selected }

    private fun inNameFolder(c: Audio.Clip, f: Folder) = java.io.File(c.path).parentFile?.name == Audio.folderName(f.key)

    private fun confirmNameFolders() {
        val named = folders.filter { it.key != "Unknown caller" && it.clips.isNotEmpty() }
        val todo = named.sumOf { f -> f.clips.count { !inNameFolder(it, f) } }
        if (todo == 0) { toast("Every named recording is already in its person's folder"); return }
        val unknown = folders.firstOrNull { it.key == "Unknown caller" }?.clips?.size ?: 0
        AlertDialog.Builder(this)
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
        val named = folders.filter { it.key != "Unknown caller" && it.clips.isNotEmpty() }
        val clips = named.flatMap { f -> f.clips.filter { inNameFolder(it, f) } }
        if (clips.isEmpty()) { toast("No recordings are in name folders"); return }
        AlertDialog.Builder(this)
            .setTitle("Put ${Ui.count(clips.size, "recording")} back?")
            .setMessage("They move out of the name folders, back into the call recording folder, and the empty name folders are removed.")
            .setPositiveButton("Put back") { _, _ -> runMove { Audio.putBack(this, clips) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runMove(work: () -> String) {
        toast("Moving recordings…")
        Thread {
            val msg = try { work() } catch (e: Exception) { "ERROR ${e.javaClass.simpleName}: ${e.message}" }
            CleanLog.add(msg)
            runOnUiThread {
                toast(msg.substringAfter(": "))
                selected.clear()
                list.view.postDelayed({ if (!isDestroyed) load() }, 800)
            }
        }.start()
    }

    private val bin by lazy { Bin.on(this) }

    /** Swiped away: to the trash, with Undo. */
    private fun remove(c: Audio.Clip) {
        if (!bin.busy) bin.delete(listOf(Stock.ofClip(c)), Audio.KINDS[c.kind] ?: "Audio", { gone(it.paths) }, ::back)
    }

    private fun item(c: Audio.Clip) = Stock.ofClip(c, cloud = Cloud.far(c.path))

    /** Plays a file from the cloud on the whole screen. */
    private fun view(c: Audio.Clip) = ViewerActivity.open(this, listOf(item(c)), 0, Audio.KINDS[c.kind] ?: "Audio", listen = true)

    private fun toggle(c: Audio.Clip) {
        if (!selected.remove(c.path)) selected.add(c.path)
        selectionChanged()
    }

    private val bar by lazy { PickBar(this, { bin }, { selectedClips().map { it.kind }.toSet().singleOrNull()?.let { Audio.KINDS[it] } ?: "Audio" }, { selectedClips().map(::item) }, this) }
    /** [all] before the last delete, for Undo. */
    private var before: List<Audio.Clip> = emptyList()

    override fun gone(paths: Set<String>) {
        if (playing in paths) stop()
        before = all
        selected.removeAll(paths)
        all = all.filter { it.path !in paths }
        applyFilter()
    }

    override fun back(paths: Set<String>) { all = Bin.with(all, before, paths) { it.path }; applyFilter() }
    override fun paint(back: CloudAway) { all = Cloud.plus(all, back.clips) { it.path }; applyFilter() }
    override fun reload() = load()
    override fun whole() = folder == null && find.text.isBlank() && here().all { it.path in selected }

    private fun selectionChanged() {
        val here = here()
        meta.show(Ui.size(here.sumOf { it.size }) to kit.filesText(here.size, shown.size - here.size))
        allClips.checked = here.isNotEmpty() && here.all { it.path in selected }
        allClipsRow.visibility = if (here.size > 1) View.VISIBLE else View.GONE
        val calls = shownFolders.flatMap { it.clips }
        allPeople.checked = calls.isNotEmpty() && calls.all { it.path in selected }
        allPeopleRow.visibility = if (calls.size > 1) View.VISIBLE else View.GONE
        bar.update()
        list.notifyDataSetChanged()
        people.notifyDataSetChanged()
    }

    // ------------------------------------------------------------ playback

    private fun play(c: Audio.Clip) {
        if (c.path in far) return view(c)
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
        list.notifyDataSetChanged()
    }

    private fun stop() {
        ui.removeCallbacks(tick)
        try { player?.stop() } catch (_: Exception) {}
        player?.release()
        player = null
        playing = null
        playerBar.visibility = View.GONE
        list.notifyDataSetChanged()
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
        if (c.path in far) sb.append("In the cloud\n") else sb.append("Length: ").append(Audio.duration(c.durationMs)).append('\n')
        sb.append("Size: ").append(mb(c.size)).append('\n')
        sb.append("Format: ").append(c.ext.uppercase(Locale.ROOT)).append(if (c.mime.isNotBlank()) " (${c.mime})" else "").append('\n')
        sb.append("Kind: ").append(Audio.KINDS[c.kind]).append('\n')
        sb.append("File date: ").append(whenText(c.modified)).append('\n')
        sb.append("\n").append(c.path)
        AlertDialog.Builder(this)
            .setTitle(c.title)
            .setMessage(sb.toString())
            .setPositiveButton(if (playing == c.path) "Stop" else "Play") { _, _ -> play(c) }
            .setNegativeButton("Close", null)
            .apply { if (c.path !in far) setNeutralButton("Open in player") { _, _ -> openExternal(c) } }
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

    // ------------------------------------------------------------- list

    private fun bind(h: FileRow, c: Audio.Clip) {
        val away = c.path in far
        h.swipe.bind(c.path, c.title, Cloud.button(this, item(c)), if (away || FileGroups.onCard(c.path)) null else ({ remove(c) }))
        h.root.setOnClickListener { play(c) }
        h.root.setOnLongClickListener { details(c); true }
        h.check.checked = c.path in selected
        h.tick.contentDescription = "Select ${c.title}"
        h.tick.setOnClickListener { h.check.pop = true; toggle(c) }
        val on = playing == c.path
        h.icon(if (on) R.drawable.ic_audio else R.drawable.ic_play, if (on) Ui.ON_ACCENT else Ui.AUDIO, if (on) Ui.ACCENT else Ui.tint(Ui.AUDIO))
        h.lead.contentDescription = if (on) "Stop" else "Play"
        h.name.text = c.title
        h.sub.text = kit.lead(mb(c.size), if (away) "in the cloud" else Audio.duration(c.durationMs), whenText(c.at), c.ext.uppercase(Locale.ROOT))
        h.more(
            if (c.kind == "call_recording") listOfNotNull(c.direction, c.number?.takeIf { c.contact != null }).joinToString(" · ")
            else "${Audio.KINDS[c.kind]} · ${File(c.path).parentFile?.name ?: ""}",
            Ui.MUTED,
        )
    }

    /** One person: how many recordings, how long, the last call. */
    private fun makePerson(card: LinearLayout): Person {
        val letter = kit.text("", 13f, Ui.AUDIO, 700).apply { gravity = Gravity.CENTER; background = Ui.shape(context, Ui.tint(Ui.AUDIO), 10) }
        val size = kit.text("", 11.5f, weight = 700).apply { fontFeatureSettings = "tnum" }
        val r = kit.rowView(letter, "", "", listOf(size, kit.arrow()))
        with(kit) { r.sub.oneLine() }
        val check = CheckDot(this)
        val tick = kit.hit(check)
        r.root.addView(tick, 0)
        kit.ripple(r.root)
        card.addView(r.root)
        return Person(r, letter, size, check, tick)
    }

    private fun bindPerson(h: Person, f: Folder) {
        h.letter.text = f.name.firstOrNull { it.isLetter() }?.uppercase() ?: "#"
        h.row.title.text = f.name
        h.row.sub.text = listOfNotNull(Cloud.count(f.clips.size, f.far.size, "recording"), if (f.clips.isEmpty()) null else Audio.duration(f.totalMs), "last ${kit.day(f.last)}").joinToString(" · ")
        h.size.text = mb(f.bytes)
        h.check.checked = f.clips.isNotEmpty() && f.clips.all { it.path in selected }
        h.tick.visibility = if (f.clips.isEmpty()) View.INVISIBLE else View.VISIBLE
        h.tick.contentDescription = "Select ${f.name}"
        h.tick.setOnClickListener { h.check.pop = true; tickAll(f.clips.map { it.path }) }
        h.row.root.setOnClickListener { openFolder(f) }
    }

    // -------------------------------------------------------------- UI bits

    private fun whenText(ms: Long) = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.US).format(Date(ms))
    private fun mb(bytes: Long) = Ui.size(bytes)
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
