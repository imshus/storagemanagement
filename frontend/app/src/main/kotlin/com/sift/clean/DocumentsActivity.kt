package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Documents on the phone, sorted by the AI from the words inside them: bank, bills, IDs, tax,
 * medical, study, forwards... Search title, summary or file name; open, see what the AI says,
 * tick and remove. "Sort with AI" reads the files not sorted yet. Documents that are only in the
 * cloud are listed too, with a green cloud.
 */
class DocumentsActivity : Activity(), PickBar.Page {

    companion object {
        const val EXTRA_KIND = "kind"
        const val EXTRA_SORT = "sort"
    }

    private var all: List<Docs.Item> = emptyList()
    private var shown: List<Docs.Item> = emptyList()
    /** The paths in [shown] that are only in the cloud. [all] never has them, so nothing here can delete them. */
    private var far: Set<String> = emptySet()
    private fun here() = shown.filter { it.doc.path !in far }
    private val selected = HashSet<String>()
    private var kinds: List<String?> = listOf(null)
    private var wantKind: String? = null
    private var progress: String? = null

    private lateinit var kit: Kit
    private lateinit var meta: Kit.Meta
    /** What the AI is doing, with the button to start or stop it. */
    private lateinit var sortRow: View
    private lateinit var status: TextView
    private lateinit var sortBtn: TextView
    private lateinit var find: SearchBox
    private lateinit var kindOf: Kit.Drop
    private lateinit var allCheck: CheckDot
    private lateinit var allRow: View
    private var sortMode = 0
    private val sorts = listOf("Newest first", "Oldest first", "Largest first", "Smallest first", "Name A to Z", "Name Z to A", "Safe to delete first")
    private lateinit var list: CardList<Docs.Item, FileRow>
    private val grid by lazy {
        PhotoGrid(this, object : PhotoGrid.Page {
            private fun of(f: Stock.Item) = shown.firstOrNull { it.doc.path == f.path }
            override fun open(f: Stock.Item) { of(f)?.let { view(it) } }
            override fun ticked(f: Stock.Item) = f.path in selected
            override fun tick(l: List<Stock.Item>, on: Boolean) { for (f in l) if (on) selected.add(f.path) else selected.remove(f.path); selectionChanged() }
            override fun delete(f: Stock.Item) { of(f)?.let { remove(it) } }
            override fun note(f: Stock.Item) = Ui.size(f.size)
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        wantKind = intent.getStringExtra(EXTRA_KIND)
        kit = Kit(this)
        val root = kit.column()
        val head = kit.column().apply { setPadding(kit.dp(16), kit.dp(14), kit.dp(16), kit.dp(4)) }
        meta = Kit.Meta(kit)
        head.addView(Ui.header(this, kit.text("Documents", 18f, weight = 700), meta.view))
        find = SearchBox(kit, "Search title, summary or file name") { applyFilter() }
        head.addView(find.view, kit.lp(kit.MATCH, kit.dp(46), t = 12))
        kindOf = kit.drop("Kind", listOf("All documents"), 0) { i -> wantKind = kinds[i]; applyFilter(); list.view.setSelection(0) }
        sortMode = kit.prefs().getInt("doc_order", 2).coerceIn(0, sorts.size - 1)
        val order = kit.drop("Order", sorts, sortMode) { i ->
            sortMode = i
            kit.prefs().edit().putInt("doc_order", i).apply()
            applyFilter()
            list.view.setSelection(0)
        }
        head.addView(kit.two(kindOf.view, order.view), kit.lp(t = 8))
        root.addView(head)

        val top = kit.column()
        status = kit.text("Looking for documents…", 12f, Ui.MUTED)
        sortBtn = kit.pill("Sort with AI") { sortNow() }
        sortRow = kit.across().apply { addView(status, kit.lp(0, kit.WRAP, 1f, r = 8)); addView(sortBtn) }
        top.addView(sortRow, kit.lp(l = 4, b = 4))
        allCheck = CheckDot(this)
        allRow = kit.selectAll(allCheck) {
            val l = here().map { it.doc.path }
            if (selected.containsAll(l)) selected.removeAll(l.toSet()) else selected.addAll(l)
            selectionChanged()
        }
        top.addView(allRow)
        DocView.switch(kit, allRow) { list.view.adapter = if (DocView.grid(this)) grid else list; applyFilter(); list.view.setSelection(0) }
        list = CardList(kit, { FileRow(kit, it) }, ::bind)
        list.header(top)
        list.start()
        if (DocView.grid(this)) list.view.adapter = grid
        list.show(emptyList(), "Looking for documents…")
        root.addView(list.view, LinearLayout.LayoutParams(kit.MATCH, 0, 1f))
        setContentView(bar.over(root))
        bin.tip()
        load()
        if (intent.getBooleanExtra(EXTRA_SORT, false) && !Docs.isRunning()) sortNow()
    }

    override fun onResume() {
        super.onResume()
        val left = ViewerActivity.takeGone().keys
        if (left.isEmpty()) return
        show(all.filter { it.doc.path !in left || it.doc.file.isFile }) // back from the cloud
        list.view.postDelayed({ if (!isDestroyed) load() }, 1500)
    }

    private val bin by lazy { Bin.on(this) }

    /** Swiped away: to the trash, with Undo. */
    private fun remove(d: Docs.Item) {
        wait()?.let { list.notifyDataSetChanged(); return toast(it) }
        bin.delete(listOf(Stock.ofDoc(d)), "Documents", { gone(it.paths) }, ::back)
    }

    /** The document on the whole screen; swipe goes through the documents shown here. */
    private fun view(it: Docs.Item) = ViewerActivity.open(this, shown.map(::item), shown.indexOf(it), "Documents")

    private fun item(d: Docs.Item) = Stock.ofDoc(d, cloud = Cloud.far(d.doc.path))

    // ------------------------------------------------------------- data

    private fun load() {
        Thread {
            val items = try { Docs.items(this, Docs.scan(this)).filter { it.doc.file.isFile } } catch (e: Exception) { CleanLog.add("DOCS: ${e.javaClass.simpleName}: ${e.message}"); all }
            runOnUiThread { if (!isDestroyed) show(items) }
        }.start()
    }

    private fun show(items: List<Docs.Item>) {
        all = items
        selected.retainAll((all + Cloud.away.docs).mapTo(HashSet()) { it.doc.path })
        val sizes = all.groupBy { it.kind }.mapValues { (_, l) -> l.sumOf { it.doc.size } }
        // Only kinds with files, the most storage first; the one that was opened stays even when it is empty now.
        val away = Cloud.away.docs.mapTo(HashSet()) { it.kind }
        val ordered = (Docs.KINDS.keys + Docs.UNSORTED).filter { it in sizes || it in away || it == wantKind }.sortedByDescending { if (it == Docs.UNSORTED) -1L else sizes[it] ?: 0L }
        kinds = listOf<String?>(null) + ordered
        kindOf.set(listOf("All documents") + ordered.map { "${if (it == Docs.UNSORTED) "Not sorted yet" else Docs.KINDS[it]} · ${Ui.size(sizes[it] ?: 0L)}" }, kinds.indexOf(wantKind).coerceAtLeast(0))
        applyFilter()
    }

    private fun applyFilter() {
        val q = find.text.trim().lowercase(Locale.ROOT)
        val away = Cloud.away.docs
        far = away.mapTo(HashSet()) { it.doc.path }
        all = all.filter { it.doc.path !in far }
        shown = sorted(Cloud.with(all, away) { it.doc.path }).filter { it ->
            (wantKind == null || it.kind == wantKind) &&
                (q.isEmpty() || it.doc.name.lowercase(Locale.ROOT).contains(q) ||
                    it.title.lowercase(Locale.ROOT).contains(q) ||
                    (it.label?.summary?.lowercase(Locale.ROOT)?.contains(q) ?: false))
        }
        val unsorted = all.count { it.label == null }
        val none = when {
            q.isNotEmpty() -> "Nothing matches \"$q\"."
            all.isEmpty() -> "No documents found. Allow 'All files access' in Settings."
            wantKind == Docs.UNSORTED -> "Every document is sorted."
            wantKind != null && unsorted > 0 -> "None yet. $unsorted documents are not sorted: tap Sort with AI."
            wantKind != null -> "No ${Docs.KINDS[wantKind]?.lowercase(Locale.ROOT)} on this phone."
            else -> "No documents."
        }
        list.show(shown, none)
        if (DocView.grid(this)) grid.show(shown.map(::item), sortMode == 0, none)
        selectionChanged()
    }

    private fun sorted(l: List<Docs.Item>): List<Docs.Item> = when (sortMode) {
        1 -> l.sortedBy { it.doc.modified }
        2 -> l.sortedByDescending { it.doc.size }
        3 -> l.sortedBy { it.doc.size }
        4 -> l.sortedBy { it.title.lowercase(Locale.ROOT) }
        5 -> l.sortedByDescending { it.title.lowercase(Locale.ROOT) }
        6 -> l.sortedByDescending { it.label?.junk ?: -1.0 }
        else -> l.sortedByDescending { it.doc.modified }
    }

    /** Also those in the cloud: they can be moved back. */
    private fun selectedItems() = Cloud.with(all, Cloud.away.docs) { it.doc.path }.filter { it.doc.path in selected }

    private fun toggle(it: Docs.Item) {
        if (!selected.remove(it.doc.path)) selected.add(it.doc.path)
        selectionChanged()
    }

    private val bar by lazy { PickBar(this, { bin }, { "Documents" }, { selectedItems().map(::item) }, this) }
    /** [all] before the last delete, for Undo. */
    private var before: List<Docs.Item> = emptyList()

    override fun gone(paths: Set<String>) {
        before = all
        selected.removeAll(paths)
        show(all.filter { it.doc.path !in paths })
    }

    override fun back(paths: Set<String>) = show(Bin.with(all, before, paths) { it.doc.path })
    override fun paint(back: CloudAway) { all = Cloud.plus(all, back.docs) { it.doc.path }; applyFilter() }
    override fun reload() = load()
    override fun wait() = if (Docs.isRunning()) "Wait until sorting is done, or tap Stop" else null

    private fun selectionChanged() {
        val unsorted = all.count { it.label == null }
        val here = here()
        meta.show(Ui.size(here.sumOf { it.doc.size }) to kit.filesText(here.size, shown.size - here.size))
        status.text = progress ?: "${Ui.count(unsorted, "document")} not sorted by the AI yet"
        sortRow.visibility = if (progress != null || unsorted > 0 || Docs.isRunning()) View.VISIBLE else View.GONE
        sortBtn.text = if (Docs.isRunning()) "Stop" else "Sort with AI"
        allRow.visibility = if (here.size > 1) View.VISIBLE else View.GONE
        allCheck.checked = here.isNotEmpty() && here.all { it.doc.path in selected }
        bar.update()
        if (DocView.grid(this)) grid.notifyDataSetChanged() else list.notifyDataSetChanged()
    }

    // ------------------------------------------------------------- sort

    private fun sortNow() {
        if (Docs.isRunning()) {
            Docs.cancel()
            progress = "Stopping after the upload in progress…"
            selectionChanged()
            return
        }
        progress = "Starting…"
        Thread {
            val r = try {
                Docs.sortAll(this) { msg -> runOnUiThread { progress = msg; selectionChanged() } }
            } catch (e: Exception) {
                Docs.SortResult(0, 0, 0, 0, false, "${e.javaClass.simpleName}: ${e.message}")
            }
            val items = try { Docs.items(this, Docs.scan(this)) } catch (_: Exception) { all }
            runOnUiThread {
                progress = null
                show(items)
                toast(
                    when {
                        r.error != null -> "Could not sort: ${r.error}"
                        r.stopped -> "Stopped. ${r.sorted} sorted this time."
                        else -> "Done: ${r.sorted} sorted now, ${r.fromCache} already known" + if (r.failed > 0) ", ${r.failed} failed" else ""
                    },
                )
            }
        }.start()
        selectionChanged()
    }

    // ------------------------------------------------------------ details

    private fun details(it: Docs.Item) {
        val d = it.doc
        val l = it.label
        val sb = StringBuilder()
        if (l != null) {
            sb.append("Kind: ").append(Docs.KINDS[l.kind]).append(" (${(l.confidence * 100).toInt()}% sure)\n")
            if (l.summary.isNotBlank()) sb.append('\n').append(l.summary).append("\n\n")
            if (l.language.isNotBlank()) sb.append("Language: ").append(l.language).append('\n')
            sb.append("Important record: ").append(if (l.important) "yes" else "no").append('\n')
            sb.append("Private details inside: ").append(if (l.sensitive) "yes" else "no").append('\n')
            sb.append("Safe to delete: ").append("${(l.junk * 100).toInt()}%").append('\n')
            sb.append("AI read: ").append(
                when (l.source) {
                    "text" -> "the words in the file"
                    "image" -> "a picture of page 1 (scanned)"
                    "name" -> "only the file name"
                    else -> l.source
                },
            ).append('\n')
        } else {
            sb.append("Not sorted by the AI yet. Tap Sort with AI.\n")
        }
        sb.append("\nFile: ").append(d.name).append('\n')
        sb.append("Size: ").append(Ui.size(d.size)).append("  •  ").append(d.ext.uppercase(Locale.ROOT)).append('\n')
        sb.append("Date: ").append(whenText(d.modified)).append('\n')
        sb.append("\n").append(d.path)
        AlertDialog.Builder(this)
            .setTitle(it.title)
            .setMessage(sb.toString())
            .setPositiveButton("Open") { _, _ -> view(it) }
            .setNegativeButton("Close", null)
            .show()
    }

    // ------------------------------------------------------------- list

    private fun bind(h: FileRow, item: Docs.Item) {
        val d = item.doc
        val s = Cloud.far(d.path)
        h.swipe.bind(d.path, d.name, Cloud.button(this, item(item)), if (s != null || FileGroups.onCard(d.path)) null else ({ remove(item) }))
        h.root.setOnClickListener { view(item) }
        h.root.setOnLongClickListener { details(item); true }
        h.check.checked = d.path in selected
        h.tick.contentDescription = "Select ${d.name}"
        h.tick.setOnClickListener { h.check.pop = true; toggle(item) }
        h.sign.show(item(item)) { list.notifyDataSetChanged() }
        h.name.text = item.title
        val l = item.label
        h.sub.text = kit.lead(Ui.size(d.size), whenText(d.modified), if (s != null) "in the cloud" else null, if (l == null) "not sorted yet" else Docs.KINDS[l.kind])
        h.more(if (l == null) "" else listOfNotNull("Important".takeIf { l.important }, "Private".takeIf { l.sensitive }, "Can delete".takeIf { l.junk >= 0.7 }).joinToString(" · "), if (l != null && l.junk >= 0.7) Ui.BAD else Ui.GOLD)
    }

    // -------------------------------------------------------------- UI bits

    private fun whenText(ms: Long) = SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(ms))
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
