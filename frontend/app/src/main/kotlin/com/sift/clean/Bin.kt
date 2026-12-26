package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.util.concurrent.Executors

/** The dark bar near the bottom with a short message and Undo, for the pages outside the main screen. */
class Snack(from: Activity, root: FrameLayout, bottom: Int) {
    private val kit = Kit(from)
    private val main = Handler(Looper.getMainLooper())
    private val hide = Runnable { box.visibility = View.GONE }
    private val text = kit.text("", 13f, Color.WHITE).apply { setPadding(0, kit.dp(8), kit.dp(8), kit.dp(8)) }
    private val link = kit.text("Undo", 13f, 0xFFB4B0FF.toInt(), 700).apply { setPadding(kit.dp(8), kit.dp(10), kit.dp(8), kit.dp(10)) }
    private val box: LinearLayout = kit.across().apply {
        background = Ui.shape(from, 0xF22A2E45.toInt(), 16)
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
        text.text = msg
        link.visibility = if (undo == null) View.GONE else View.VISIBLE
        link.setOnClickListener { main.removeCallbacks(hide); box.visibility = View.GONE; undo?.invoke() }
        box.visibility = View.VISIBLE
        main.removeCallbacks(hide)
        main.postDelayed(hide, if (undo != null) 5000 else 4000)
    }
}

/** Moves single files to the Trash, with Undo (or deletes them for good when the user chose that): the Delete button of the viewer and the swipe in the lists. */
class Bin(private val from: Activity, val snack: Snack) {
    private var jobs = 0
    val busy: Boolean get() = jobs > 0

    /** Runs [job] off the main thread, one after the other. */
    fun <T> work(job: () -> T, done: (T) -> Unit) {
        jobs++
        one.execute {
            val r = try { Result.success(job()) } catch (e: Exception) { Result.failure(e) }
            from.runOnUiThread {
                jobs--
                if (from.isDestroyed) return@runOnUiThread
                r.onSuccess(done).onFailure { CleanLog.add("FILE: ${it.javaClass.simpleName}: ${it.message}"); snack.show("That did not work: ${it.message ?: it.javaClass.simpleName}") }
            }
        }
    }

    /** [what] is the name of the part for the history (never the name of a chat). [gone] and [back] change the page. */
    fun delete(f: Stock.Item, what: String, gone: (Engine.Batch) -> Unit, back: () -> Unit) {
        if (f.camera || Rules.folderKind(f.path) == Rules.CAMERA) return snack.show("Swift always keeps camera files. Use your Gallery to delete this one.")
        if (f.card) return snack.show("Files on the SD card cannot go to the Trash.")
        fun go() = work({ Engine.moveChosen(from.applicationContext, listOf(f.file to f.kind), what) }) { b ->
            if (b.moved == 0) return@work snack.show("This file could not be moved")
            gone(b)
            snack.show("Moved to Trash") {
                work({ Engine.restoreItems(from.applicationContext, b.items, keep = false) }) { (n, _) ->
                    if (n == 0) return@work snack.show("It could not be put back. It is in the Trash.")
                    back()
                    snack.show("Restored")
                }
            }
        }
        if (Engine.direct(from)) {
            AlertDialog.Builder(from)
                .setTitle("Delete forever?")
                .setMessage("${f.name}, ${Ui.size(f.size)}, will be deleted from the phone for good. This cannot be undone." +
                    if (f.read == WaAuto.Read.IMPORTANT) "\n\nThis looks like an ID card, an important paper or a photo of a person." else "")
                .setPositiveButton("Delete forever") { _, _ ->
                    work({ Engine.deleteChosen(from.applicationContext, listOf(f.file to f.kind), what) }) { b ->
                        if (b.moved == 0) return@work snack.show("This file could not be deleted")
                        gone(b)
                        snack.show("Deleted for good")
                    }
                }
                .setNeutralButton("Move to Trash") { _, _ -> go() }
                .setNegativeButton("Cancel", null).show()
        } else if (f.read != WaAuto.Read.IMPORTANT) go() else AlertDialog.Builder(from)
            .setTitle("Move to Trash?")
            .setMessage("${f.name}\n\nThis looks like an ID card, an important paper or a photo of a person. You can restore it for 7 days.")
            .setPositiveButton("Move to Trash") { _, _ -> go() }
            .setNegativeButton("Cancel", null).show()
    }

    /** Says once that rows can be swiped. */
    fun tip() {
        val p = from.getSharedPreferences("clean", 0)
        if (p.getBoolean("tip_swipe", false)) return
        p.edit().putBoolean("tip_swipe", true).apply()
        snack.show("Tip: swipe a file to the left to delete it")
    }

    companion object {
        /** The list [now] with the restored [file] back in its place, as it was in [before]. The list may have been read again since. */
        fun <T> with(now: List<T>, before: List<T>, file: T, path: (T) -> String): List<T> {
            if (now.any { path(it) == path(file) }) return now
            val above = before.subList(0, maxOf(0, before.indexOf(file))).mapTo(HashSet(), path)
            val at = now.indexOfLast { path(it) in above } + 1
            return now.subList(0, at) + file + now.subList(at, now.size)
        }

        private val one = Executors.newSingleThreadExecutor { r -> Thread(r, "bin").apply { isDaemon = true } }
        /** The bar and the bin for a page with buttons at its bottom. */
        fun on(a: Activity): Bin = Bin(a, Snack(a, a.findViewById(android.R.id.content), 132))
    }
}
