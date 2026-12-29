package com.sift.clean

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.io.File
import java.util.concurrent.Executors

/** The dark bar near the bottom with a short message and Undo, for the pages outside the main screen. */
class Snack(from: Activity, private val root: FrameLayout, private val bottom: Int) {
    private val kit = Kit(from)
    private val main = Handler(Looper.getMainLooper())
    private val hide = Runnable { box.visibility = View.GONE }
    private val text = kit.text("", 12.5f, Ui.TOAST_INK).apply { setPadding(0, kit.dp(8), kit.dp(8), kit.dp(8)) }
    private val link = kit.text("Undo", 12.5f, Ui.TOAST_LINK, 700).apply { setPadding(kit.dp(8), kit.dp(10), kit.dp(8), kit.dp(10)) }
    private val box: LinearLayout = kit.across().apply {
        background = Ui.shape(from, Ui.TOAST, 16)
        setPadding(kit.dp(16), kit.dp(4), kit.dp(8), kit.dp(4))
        minimumHeight = kit.dp(46)
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(link)
    }

    init {
        root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(kit.dp(16), 0, kit.dp(16), kit.dp(bottom)) })
    }

    fun show(msg: String, undo: (() -> Unit)? = null) {
        // Above the panel of the cloud, when that is there.
        val more = if (root.findViewWithTag<View>(CloudPanel.TAG)?.visibility == View.VISIBLE) CloudPanel.HIGH else 0
        box.layoutParams = (box.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = kit.dp(bottom + more) }
        text.text = msg
        link.visibility = if (undo == null) View.GONE else View.VISIBLE
        link.setOnClickListener { main.removeCallbacks(hide); box.visibility = View.GONE; undo?.invoke() }
        box.visibility = View.VISIBLE
        main.removeCallbacks(hide)
        main.postDelayed(hide, if (undo != null) 7000 else 4000)
    }
}

/** Deletes files with one tap: to the Trash, with Undo and without a question (or for good, after one, when the user chose that). */
class Bin(private val from: Activity, val snack: Snack) {
    private var jobs = 0
    val busy: Boolean get() = jobs > 0

    /** Runs [job] off the main thread, one after the other. */
    fun <T> work(job: () -> T, done: (T) -> Unit) {
        jobs++
        queue.execute {
            val r = try { Result.success(job()) } catch (e: Exception) { Result.failure(e) }
            from.runOnUiThread {
                jobs--
                if (from.isDestroyed) return@runOnUiThread
                r.onSuccess(done).onFailure { CleanLog.add("FILE: ${it.javaClass.simpleName}: ${it.message}"); snack.show("That did not work: ${it.message ?: it.javaClass.simpleName}") }
            }
        }
    }

    /**
     * [what] is the name of the part for the history (never the name of a chat). [gone] takes the files off
     * the page, [back] gets the paths that Undo has put back.
     */
    fun delete(files: List<Stock.Item>, what: String, gone: (Engine.Batch) -> Unit, back: (Set<String>) -> Unit) {
        val can = able(files) ?: return
        if (Engine.direct(from)) forever(can, what, gone, orTrash = { trash(can, what, gone, back) }) else trash(can, what, gone, back)
    }

    /** Those that may be deleted; says why when there are none. */
    private fun able(files: List<Stock.Item>): List<Stock.Item>? {
        val can = files.filter { !it.stays }
        if (can.isEmpty()) snack.show(when {
            files.isEmpty() -> "Choose something first"
            files.all { it.cloud != null } -> if (files.size == 1) "This file is in the cloud, not on the phone." else "These files are in the cloud, not on the phone."
            else -> "Files on the SD card cannot go to the Trash."
        })
        return can.ifEmpty { null }
    }

    /** The page changes at once, the files follow in the background. */
    private fun trash(can: List<Stock.Item>, what: String, gone: (Engine.Batch) -> Unit, back: (Set<String>) -> Unit) {
        val app = from.applicationContext
        val batch = java.util.concurrent.atomic.AtomicReference<Engine.Batch?>()
        val paths = can.mapTo(HashSet()) { it.path }
        leaving.addAll(paths)
        gone(Engine.Batch(can.size, 0, can.sumOf { it.size }, can.map { Engine.TrashItem(it.path, it.file, it.kind, Engine.dayStamp()) }))
        val camera = if (can.size > 1) can.count { it.camera } else 0
        snack.show((if (can.size == 1) "Moved to Trash" else "${Ui.count(can.size, "file")} moved to Trash") + if (camera > 0) ", with ${Ui.count(camera, "camera file")}" else "") {
            leaving.removeAll(paths)
            back(paths)
            work({
                val b = batch.get()
                if (b != null) Engine.restoreItems(app, b.items, keep = false)
                can.map { it.path }.filterTo(HashSet()) { File(it).isFile }
            }) { on ->
                if (on.size < can.size) gone(Engine.Batch(0, 0, 0, can.filter { it.path !in on }.map { Engine.TrashItem(it.path, it.file, it.kind, "") }))
                snack.show(if (on.isEmpty()) "It could not be put back. It is in the Trash." else if (on.size == can.size) "Restored" else "${Ui.count(on.size, "file")} restored, the others are in the Trash")
            }
        }
        work({ try { Engine.moveChosen(app, can.map { it.file to it.kind }, what).also(batch::set) } finally { leaving.removeAll(paths) } }) { b ->
            if (b.moved == can.size) return@work
            back(can.filter { it.path !in b.paths && it.file.isFile }.mapTo(HashSet()) { it.path })
            snack.show(if (b.moved > 0) "${Ui.count(b.moved, "file")} moved to Trash, ${can.size - b.moved} could not be" else if (can.size == 1) "This file could not be moved" else "These files could not be moved")
        }
    }

    /** Deletes files for good; this does ask. [orTrash]: the Trash is offered instead. */
    fun forever(files: List<Stock.Item>, what: String, gone: (Engine.Batch) -> Unit, orTrash: (() -> Unit)? = null) {
        val can = able(files) ?: return
        val risky = can.count { it.read == WaAuto.Read.IMPORTANT }
        val unread = can.count { it.read == WaAuto.Read.NOT_YET }
        val camera = can.count { it.camera }
        val b = AlertDialog.Builder(from)
            .setTitle(if (can.size == 1) "Delete forever?" else "Delete ${Ui.count(can.size, "file")} forever?")
            .setMessage(
                (if (can.size == 1) "${can[0].name}, ${Ui.size(can[0].size)}," else Ui.size(can.sumOf { it.size })) + " will be deleted from the phone for good. This cannot be undone." +
                    (if (camera == 0) "" else "\n\n${if (can.size == 1) "It was" else "$camera of them were"} taken with the camera.") +
                    (if (risky == 0) "" else "\n\n${if (can.size == 1) "This looks" else "$risky of them look"} like an ID card, an important paper or a photo of a person.") +
                    if (unread == 0) "" else "\n\nThe AI has not read ${if (can.size == 1) "it" else "$unread of them"} yet, so Swift cannot tell if ${if (unread == 1) "it is" else "they are"} important.",
            )
            .setPositiveButton("Delete forever") { _, _ ->
                work({ Engine.deleteChosen(from.applicationContext, can.map { it.file to it.kind }, what) }) { x ->
                    if (x.moved == 0) return@work snack.show(if (can.size == 1) "This file could not be deleted" else "These files could not be deleted")
                    gone(x)
                    snack.show("${if (can.size == 1) "Deleted for good" else "${Ui.count(x.moved, "file")} deleted for good"}, ${Ui.size(x.bytes)} freed" + if (x.failed > 0) ". ${x.failed} could not be deleted" else "")
                }
            }
            .setNegativeButton("Cancel", null)
        if (orTrash != null) b.setNeutralButton("Move to Trash") { _, _ -> orTrash() }
        b.show()
    }

    /** Says once that rows can be swiped. */
    fun tip() {
        val p = from.getSharedPreferences("clean", 0)
        if (p.getBoolean("tip_swipe", false)) return
        p.edit().putBoolean("tip_swipe", true).apply()
        snack.show("Tip: swipe a file to the left to delete it")
    }

    companion object {
        /** The list [now] with those of [before] whose paths are in [back], in their old places. The list may have been read again since. */
        fun <T> with(now: List<T>, before: List<T>, back: Set<String>, path: (T) -> String): List<T> {
            val here = now.associateBy(path)
            val old = before.mapTo(HashSet(), path)
            return before.mapNotNull { here[path(it)] ?: it.takeIf { x -> path(x) in back } } + now.filter { path(it) !in old }
        }

        /** Files on their way to the Trash: a list that is read meanwhile still has them. */
        private val leaving: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        /** Belongs into a list of the phone's files: it did not go to the cloud, and is not on its way to the Trash. */
        fun here(path: String) = path !in leaving && Cloud.far(path) == null

        /** Everything that moves files goes one after the other. */
        val queue: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "bin").apply { isDaemon = true } }
        /** The bar and the bin for a page with buttons at its bottom. */
        fun on(a: Activity): Bin = Bin(a, Snack(a, a.findViewById(android.R.id.content), 84))
    }
}

/**
 * The floating buttons on the pages of their own: the cloud, and Delete with one tap (a long press deletes for good, after a
 * question). They are there only while something is ticked, so no tap can empty a whole list by mistake.
 */
@SuppressLint("ViewConstructor")
class PickBar(private val from: Activity, /** Asked for at the first tap: made earlier, its bar with Undo would be lost when the page gets its content. */ private val bins: () -> Bin, private val what: () -> String, private val picked: () -> List<Stock.Item>, private val page: Page) : FrameLayout(from) {
    interface Page {
        /** These have left the phone. */
        fun gone(paths: Set<String>)
        /** Undo has put these back. */
        fun back(paths: Set<String>)
        /** Shows the clouds as they are now; [back]: files that have just come back to the phone. */
        fun paint(back: CloudAway)
        /** Reads the phone's files again. */
        fun reload()
        /** Why nothing can be deleted at the moment. */
        fun wait(): String? = null
    }

    private val bin: Bin get() = bins()
    private val kit = Kit(from)
    private val pills = PillBar(kit)
    private val panel: CloudPanel = CloudPanel(from) { room() }
    private val live = Live(from, busy = { Cloud.running || bin.busy }) { page.reload() }
    private val say = { m: String -> android.widget.Toast.makeText(from, m, android.widget.Toast.LENGTH_LONG).show() }

    init { Cloud.follow(this, from, page::paint, page::reload) }

    /** The whole screen: [content], and the buttons over its end. Takes the place of the page's own frame. */
    fun over(content: View): View {
        content.fitsSystemWindows = false
        setBackgroundColor(Ui.BG)
        fitsSystemWindows = true
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        addView(content, LayoutParams(match, match))
        addView(kit.column().apply { clipChildren = false; addView(pills.view); addView(panel.view) }, LayoutParams(match, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        return this
    }

    /** While the page is on screen, what changes on the phone changes its list. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) live.start() else live.stop()
    }

    private fun room() { kit.room(this, pills.view.visibility == View.VISIBLE, panel.up) }

    private fun ready(go: () -> Unit) {
        val wait = page.wait()
        if (wait != null) bin.snack.show(wait) else go()
    }

    fun update() {
        val l = picked()
        val can = l.filter { !it.stays }
        val out = ArrayList<Pill>()
        if (Cloud.offers(from, l)) out.add(Pill(Cloud.label(l), R.drawable.ic_cloud) { picked().let { Cloud.send(from, it, say) } })
        if (can.isNotEmpty()) out.add(Pill("Delete · ${kit.fmt(can.size)}", R.drawable.ic_trash, red = true, hold = { ready { bin.forever(picked(), what(), { page.gone(it.paths) }) } }) {
            ready { bin.delete(picked(), what(), { page.gone(it.paths) }, page::back) }
        })
        pills.show(out)
        room()
    }
}
