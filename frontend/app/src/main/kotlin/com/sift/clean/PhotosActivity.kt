package com.sift.clean

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.util.Locale

/**
 * Every photo on the phone as a grid, like the phone's own gallery. Filter by what the AI says it is, or
 * search its name, its caption and the text in it. Tap a photo to see it large; tick photos, or whole
 * days, to delete them or to move them to the cloud. Photos that are only in the cloud are listed too,
 * with a green cloud.
 */
class PhotosActivity : Activity(), PhotoGrid.Page, PickBar.Page {

    companion object {
        const val EXTRA_GROUP = "group"
    }

    /** The photos on the phone. Those of the cloud are never in here, so nothing on this page can delete them. */
    private var all: List<Engine.Pick> = emptyList()
    /** [all] before the last delete, for Undo. */
    private var before: List<Engine.Pick> = emptyList()
    /** What the grid shows, in its order. */
    private var shown: List<Stock.Item> = emptyList()
    private val selected = HashSet<String>()
    private var groups: List<String?> = listOf(null)
    private var wantGroup: String? = null
    private var newest = true
    private var read = false
    /** Why the photos could not be read; null when they were. */
    private var problem: String? = null

    private lateinit var kit: Kit
    private lateinit var status: TextView
    private lateinit var meta: Kit.Meta
    private lateinit var find: SearchBox
    private lateinit var kindOf: Kit.Drop
    private lateinit var list: ListView
    private lateinit var allCheck: CheckDot
    private lateinit var allRow: View
    private lateinit var grid: PhotoGrid
    private val bin by lazy { Bin.on(this) }
    private val bar by lazy { PickBar(this, { bin }, { "Photos" }, ::ticked, this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        wantGroup = intent.getStringExtra(EXTRA_GROUP)
        kit = Kit(this)

        val root = kit.column()
        val head = kit.column().apply { setPadding(kit.dp(16), kit.dp(14), kit.dp(16), kit.dp(4)) }
        meta = Kit.Meta(kit)
        head.addView(Ui.header(this, kit.text("Photos", 18f, weight = 700), meta.view))
        find = SearchBox(kit, "Name, caption, text") { applyFilter() }
        kindOf = kit.drop("Kind", listOf("All kinds"), 0) { i -> wantGroup = groups[i]; applyFilter(); list.setSelection(0) }
        head.addView(kit.tools(find, kindOf.view), kit.lp(t = 12))
        root.addView(head)

        val prefs = kit.prefs()
        newest = prefs.getString("grid_order", "new") == "new"
        val top = kit.column().apply { setPadding(kit.dp(16), kit.dp(6), kit.dp(16), 0) }
        top.addView(Seg(this, listOf("Newest", "Largest")) { i ->
            newest = i == 0
            prefs.edit().putString("grid_order", if (newest) "new" else "size").apply()
            applyFilter()
        }.apply { choose(if (newest) 0 else 1) }, kit.lp(b = 6))
        status = kit.text("Loading…", 12f, Ui.MUTED).also { top.addView(it, kit.lp(l = 4, t = 2, r = 4)) }
        status.setOnClickListener { if (problem != null) load() }
        allCheck = CheckDot(this)
        allRow = kit.selectAll(allCheck) { tick(Cloud.tickAll(this, shown), !allTicked()) }
        top.addView(allRow)
        grid = PhotoGrid(this, this)
        list = ListView(this).apply {
            divider = null
            addHeaderView(top, null, false)
            adapter = grid
        }
        root.addView(list, kit.lp(kit.MATCH, 0, 1f))
        setContentView(bar.over(root))
        load()
    }

    override fun onResume() {
        super.onResume()
        val left = ViewerActivity.takeGone().keys
        if (left.isEmpty()) return
        all = all.filter { it.path !in left || File(it.path).isFile } // back from the cloud
        applyFilter()
        list.postDelayed({ if (!isDestroyed) load() }, 1500)
    }

    // ------------------------------------------------------------- data

    private fun load() {
        if (!read) status.text = "Loading…"
        Thread {
            var error: String? = null
            val items = try { Engine.catalog(this).second } catch (e: Exception) {
                CleanLog.add("PHOTOS: ${e.javaClass.simpleName}: ${e.message}")
                error = "The photos could not be read (${e.message ?: e.javaClass.simpleName}). Tap here to try again."
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                read = true
                problem = error
                if (error != null && all.isNotEmpty()) return@runOnUiThread selectionChanged() // keep what is on screen
                all = items
                // Only kinds with photos, the most space first; the one that was opened stays even when it is empty now.
                val sizes = HashMap(items.groupBy { it.group }.mapValues { (_, l) -> l.sumOf { it.size } })
                Cloud.away.photos.forEach { sizes.putIfAbsent(it.group, 0L) }
                wantGroup?.let { sizes.putIfAbsent(it, 0L) }
                val kinds = sizes.keys.sortedByDescending { sizes[it] }
                groups = listOf<String?>(null) + kinds
                kindOf.set(listOf("All kinds") + kinds.map { k -> "${Engine.kindName(k)} · ${Ui.size(sizes[k] ?: 0L)}" }, groups.indexOf(wantGroup).coerceAtLeast(0))
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        val q = find.text.trim().lowercase(Locale.ROOT)
        val kind = wantGroup
        all = all.filter { Cloud.far(it.path) == null }
        // Those of the same moment always in the same order: a photo that goes to the cloud stays exactly where it is.
        shown = Cloud.with(all, Cloud.away.photos) { it.path }.filter { p ->
            (kind == null || p.group == kind) &&
                (q.isEmpty() || p.name.lowercase(Locale.ROOT).contains(q) ||
                    p.caption.lowercase(Locale.ROOT).contains(q) || p.ocr.lowercase(Locale.ROOT).contains(q))
        }.map { Stock.ofPhoto(it, Cloud.far(it.path)) }
            .sortedWith(compareByDescending<Stock.Item> { if (newest) it.modified else it.size }.thenByDescending { it.path })
        // What the buttons act on is always on screen.
        selected.retainAll(shown.mapTo(HashSet()) { it.path })
        grid.show(shown, newest, if (!read) "Loading…" else if (q.isNotEmpty()) "Nothing matches \"$q\"." else "No photos here")
        selectionChanged()
    }

    private fun ticked() = shown.filter { it.path in selected }
    private fun allTicked() = Cloud.tickAll(this, shown).let { l -> l.isNotEmpty() && l.all { it.path in selected } }

    private fun selectionChanged() {
        val (here, far) = shown.partition { it.cloud == null }
        meta.show(if (!read) null else Ui.size(here.sumOf { it.size }) to kit.filesText(here.size, far.size, "photo"))
        val seen = all.count { it.labeled }
        status.text = problem ?: if (!read) "Loading…" else if (seen < all.size) "The AI has read ${kit.fmt(seen)} of ${kit.fmt(all.size)}" else ""
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        allRow.visibility = if (shown.size > 1) View.VISIBLE else View.GONE
        allCheck.checked = allTicked()
        bar.update()
        grid.notifyDataSetChanged()
    }

    // ------------------------------------------------------------- grid

    /** The photo on the whole screen; swipe goes through the photos shown here. */
    override fun open(f: Stock.Item) = ViewerActivity.open(this, shown, shown.indexOf(f), "Photos")
    override fun ticked(f: Stock.Item) = f.path in selected
    override fun tick(l: List<Stock.Item>, on: Boolean) {
        for (f in l) if (on) selected.add(f.path) else selected.remove(f.path)
        selectionChanged()
    }
    override fun delete(f: Stock.Item) { if (!bin.busy) bin.delete(listOf(f), "Photos", { gone(it.paths) }, ::back) }
    override fun note(f: Stock.Item) = if (newest) null else Ui.size(f.size)

    // ---------------------------------------------------------- buttons

    override fun gone(paths: Set<String>) {
        before = all
        selected.removeAll(paths)
        all = all.filter { it.path !in paths }
        applyFilter()
    }

    override fun back(paths: Set<String>) { all = Bin.with(all, before, paths) { it.path }; applyFilter() }
    override fun paint(back: CloudAway) { all = Cloud.plus(all, back.photos) { it.path }; applyFilter() }
    override fun reload() = load()
    override fun whole() = wantGroup == null && find.text.isBlank() && allTicked()
}
