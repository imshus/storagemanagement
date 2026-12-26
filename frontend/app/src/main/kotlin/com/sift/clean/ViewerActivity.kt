package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.TextView
import android.widget.VideoView
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * One file on the whole screen: swipe to the next, pinch or double tap to zoom. Photos, videos,
 * audio, PDF pages and the words of other documents show here; Open shows a file in its own app.
 * Delete, or pushing a picture up, moves the file to the Trash with Undo; a file from the Trash can
 * be restored or deleted for good.
 */
class ViewerActivity : Activity() {

    companion object {
        private class Show(val files: ArrayList<Stock.Item>, var at: Int, val what: String, val trash: Map<String, Engine.TrashItem>, val listen: Boolean)
        /** Too long for an Intent, so the list is handed over here. Gone when Android has closed the app: then the viewer closes too. */
        private var show: Show? = null

        /** Path and size of files that left their list here. Minus = it left the Trash. */
        private val gone = HashMap<String, Long>()

        /** A video plays at once; a recording only with [listen], when its play button was tapped. */
        fun open(from: Activity, files: List<Stock.Item>, at: Int, what: String, trash: Map<String, Engine.TrashItem> = emptyMap(), listen: Boolean = false) {
            if (files.isEmpty()) return
            show = Show(ArrayList(files), at.coerceIn(0, files.size - 1), what, trash, listen)
            from.startActivity(Intent(from, ViewerActivity::class.java))
        }

        /** For the page that opened the viewer: what is gone since it asked last. */
        fun takeGone(): Map<String, Long> = HashMap(gone).also { gone.clear() }

        /** Shows a file in the phone's own app for it. */
        fun openOutside(from: Activity, path: String, say: (String) -> Unit) {
            Thread {
                val uri = try {
                    from.contentResolver.query(
                        MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Files.FileColumns._ID),
                        "${MediaStore.Files.FileColumns.DATA} = ?", arrayOf(path), null,
                    )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), c.getLong(0)) else null }
                } catch (_: Exception) { null }
                from.runOnUiThread {
                    if (uri == null) return@runOnUiThread say("Not in the phone's file list; open it from the Files app")
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(File(path).extension.lowercase(Locale.ROOT)) ?: "*/*"
                    try {
                        from.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (_: Exception) { say("No app to open this file") }
                }
            }.start()
        }

        private val AUDIO = setOf("mp3", "m4a", "aac", "opus", "ogg", "oga", "amr", "wav", "flac", "awb", "mid")
    }

    private enum class Look { IMAGE, VIDEO, AUDIO, PDF, WORDS, OTHER }

    private fun look(f: Stock.Item): Look {
        val ext = f.path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            // Some phones save calls as .3gp, which is a video by its name.
            f.kind in Audio.KINDS || ext in AUDIO -> Look.AUDIO
            Thumbs.isImage(f.path) -> Look.IMAGE
            Thumbs.isVideo(f.path) -> Look.VIDEO
            ext == "pdf" -> Look.PDF
            Docs.isDoc(f.file) -> Look.WORDS
            else -> Look.OTHER
        }
    }

    private lateinit var on: Show
    private lateinit var kit: Kit
    private lateinit var pager: SwipePager<Cell>
    private lateinit var top: View
    private lateinit var bottom: LinearLayout
    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var bin: Bin
    private lateinit var hint: TextView
    private val pool = Executors.newFixedThreadPool(2)

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(v: Int) = Ui.dp(this, v)
    private fun file(): Stock.Item? = on.files.getOrNull(pager.at)
    /** The long side of the screen, in pixels. */
    private val screen: Int get() = resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels) }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppDark) // black behind the picture, in light mode too
        super.onCreate(savedInstanceState)
        on = show ?: return finish()
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.systemUiVisibility = 0
        kit = Kit(this)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); fitsSystemWindows = true }
        pager = SwipePager(this, { Cell() }, { c, i -> c.fill(on.files[i]) }, { c, dir -> if (dir == 0) !c.canPush else c.zoom.visibility == View.VISIBLE && c.zoom.canPan(dir) })
        pager.onPage = { i ->
            val swiped = i != on.at
            on.at = i
            pager.each { if (it !== pager.current) it.stop() }
            titles()
            if (swiped) pager.current.play(listen = false) // the next video starts too
        }
        root.addView(pager, FrameLayout.LayoutParams(MATCH, MATCH))
        top = buildTop()
        root.addView(top, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))
        bottom = buildBottom()
        root.addView(bottom, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        bin = Bin(this, Snack(this, root, 104))
        hint = kit.text("", 14f, Color.WHITE, 700).apply {
            background = Ui.shape(context, Ui.BAD_FILL, 999)
            setPadding(dp(20), dp(11), dp(20), dp(11))
            visibility = View.GONE
        }
        root.addView(hint, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(116) })
        pager.onPush = { far ->
            hint.visibility = if (far > 0.02f) View.VISIBLE else View.GONE
            hint.text = if (far >= SwipePager.FAR) "Let go to delete" else "Push up to delete"
            hint.alpha = if (far >= SwipePager.FAR) 1f else 0.75f
        }
        pager.onPushed = { if (!bin.busy) delete() }
        setContentView(root)
        pager.show(on.files.size, on.at)
        if (savedInstanceState == null) pager.current.play(on.listen)
    }

    private fun say(msg: String) = bin.snack.show(msg)
    private fun <T> work(job: () -> T, done: (T) -> Unit) = bin.work(job, done)

    /** Files that went to the cloud leave the list. */
    private val cloudTold = { left: Set<String> ->
        for (f in on.files.filter { it.path in left }) drop(f, f.size)
        if (left.isNotEmpty() && on.files.isEmpty()) finish() else if (left.isNotEmpty()) Cloud.note?.let { say(it) }
    }
    override fun onStart() { super.onStart(); Cloud.listeners.add(cloudTold) }
    override fun onStop() { Cloud.listeners.remove(cloudTold); super.onStop() }

    override fun onPause() {
        super.onPause()
        if (::pager.isInitialized) pager.each { it.stop() }
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    // ----------------------------------------------------------------- bars

    private fun shade(down: Boolean) = GradientDrawable(
        if (down) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000),
    )

    private fun buildTop(): View {
        val r = kit.across().apply { background = shade(true); setPadding(dp(8), dp(8), dp(16), dp(24)) }
        r.addView(FrameLayout(this).apply {
            contentDescription = "Back"
            setOnClickListener { finish() }
            addView(kit.icon(R.drawable.ic_back, Color.WHITE, 22))
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        val t = kit.column()
        title = kit.text("", 15f, Color.WHITE, 700).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        sub = kit.text("", 12f, 0xCCFFFFFF.toInt()).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END }
        t.addView(title)
        t.addView(sub)
        r.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
        return r
    }

    private fun buildBottom(): LinearLayout {
        val r = LinearLayout(this).apply { background = shade(false); setPadding(dp(8), dp(24), dp(8), dp(10)) }
        fun add(icon: Int, name: String, tap: () -> Unit) {
            val b = kit.column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                contentDescription = name
                setPadding(0, dp(8), 0, dp(6))
                setOnClickListener { if (!bin.busy) tap() }
                addView(ImageView(context).apply { setImageResource(icon); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(kit.text(name, 12f, Color.WHITE, 600), LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(4) })
            }
            kit.ripple(b)
            r.addView(b, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        if (on.trash.isEmpty()) {
            add(R.drawable.ic_trash, "Delete") { delete() }
            if (Cloud.on(this)) add(R.drawable.ic_cloud, "To cloud") { file()?.let { Cloud.ask(this, listOf(it), ::say) } }
            add(R.drawable.ic_info, "Details") { details() }
            add(R.drawable.ic_open, "Open") { file()?.let { openOutside(this, it.path) { m -> say(m) } } }
        } else {
            add(R.drawable.ic_restore, "Restore") { restore() }
            add(R.drawable.ic_info, "Details") { details() }
            add(R.drawable.ic_trash, "Delete forever") { forever() }
        }
        return r
    }

    private fun titles() {
        val f = file() ?: return
        title.text = f.name
        sub.text = listOfNotNull("${kit.fmt(pager.at + 1)} of ${kit.fmt(pager.count)}", Ui.size(f.size), if (f.modified > 0) kit.day(f.modified) else null, f.who).joinToString(" · ")
    }

    /** A tap on the picture hides everything but the picture. */
    private fun bars() {
        val hide = top.visibility == View.VISIBLE
        for (v in listOf(top, bottom)) v.visibility = if (hide) View.GONE else View.VISIBLE
    }

    // ----------------------------------------------------------------- page

    private inner class Cell : FrameLayout(this@ViewerActivity) {
        val zoom = ZoomImage(context)
        private val middle = kit.column().apply { gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), 0) }
        private val badge = ImageView(context)
        private val text = kit.text("", 14f, 0xDDFFFFFF.toInt()).apply { gravity = Gravity.CENTER; maxLines = 4 }
        private val action = kit.button("", Kit.Style.PRIMARY) {}
        private val play = FrameLayout(context).apply {
            background = Ui.shape(context, 0x99000000.toInt(), 999)
            contentDescription = "Play"
            addView(kit.icon(R.drawable.ic_play, Color.WHITE, 34))
        }
        private val pages = kit.across().apply { background = Ui.shape(context, 0xB3000000.toInt(), 999); setPadding(dp(4), 0, dp(4), 0) }
        private val pageText = kit.text("", 13f, Color.WHITE, 600)
        /** The words of a Word, Excel, PowerPoint or text file. */
        private val words = kit.text("", 15f, 0xF0FFFFFF.toInt()).apply { setLineSpacing(0f, 1.25f); setPadding(dp(20), dp(84), dp(20), dp(128)); setOnClickListener { bars() } }
        private val page = ScrollView(context).apply { isFillViewport = true; visibility = GONE; addView(words) }
        private var player: VideoView? = null
        private var f: Stock.Item? = null
        private var pdfAt = 0
        private var pdfCount = 0
        private var sharp = false

        init {
            addView(zoom, LayoutParams(MATCH, MATCH))
            middle.addView(badge, LinearLayout.LayoutParams(dp(64), dp(64)).apply { bottomMargin = dp(16) })
            middle.addView(text, LinearLayout.LayoutParams(MATCH, WRAP))
            middle.addView(action, LinearLayout.LayoutParams(dp(200), WRAP).apply { topMargin = dp(20) })
            addView(middle, LayoutParams(MATCH, MATCH))
            addView(page, LayoutParams(MATCH, MATCH))
            addView(play, LayoutParams(dp(76), dp(76), Gravity.CENTER))
            for ((name, step) in listOf("‹" to -1, "›" to 1)) {
                val b = kit.text(name, 22f, Color.WHITE, 700).apply {
                    gravity = Gravity.CENTER
                    contentDescription = if (step < 0) "Previous page" else "Next page"
                    setOnClickListener { turn(step) }
                }
                pages.addView(b, LinearLayout.LayoutParams(dp(48), dp(44)))
            }
            pages.addView(pageText, 1)
            addView(pages, LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(104) })
            zoom.onTap = { bars() }
            zoom.onZoom = { f?.let { if (!sharp && look(it) != Look.VIDEO) { sharp = true; read(it, again = true) } } }
            zoom.onFlick = { dir -> if (pdfCount > 1) turn(dir) }
            middle.setOnClickListener { bars() }
        }

        /** Pictures, videos and recordings can be pushed up to delete them; in a document that is reading on. */
        val canPush: Boolean get() = on.trash.isEmpty() && !zoom.zoomed && f?.let { look(it) in setOf(Look.IMAGE, Look.VIDEO, Look.AUDIO) } == true

        /** Starts a video at once, and a recording when it is to be heard. */
        fun play(listen: Boolean) { f?.let { if (look(it) == Look.VIDEO || listen && look(it) == Look.AUDIO) start(it) } }

        fun fill(item: Stock.Item) {
            stop()
            f = item
            sharp = false
            pdfAt = 0
            pdfCount = 0
            zoom.show(null)
            zoom.contentDescription = item.name
            zoom.visibility = View.VISIBLE
            pages.visibility = View.GONE
            play.visibility = View.GONE
            middle.visibility = View.GONE
            page.visibility = View.GONE
            words.text = ""
            when (look(item)) {
                Look.IMAGE -> { Thumbs.ready(item.path)?.let { zoom.show(it) }; read(item) }
                Look.PDF -> read(item)
                Look.WORDS -> { zoom.visibility = View.GONE; readWords(item) }
                Look.VIDEO -> { Thumbs.ready(item.path)?.let { zoom.show(it) }; read(item); offerPlay(item) }
                Look.AUDIO -> { tell(R.drawable.ic_audio, item.who ?: item.name, null); offerPlay(item) }
                Look.OTHER -> tell(R.drawable.ic_doc, "${item.name}\n\nSwift cannot show ${item.file.extension.uppercase(Locale.ROOT).ifEmpty { "these" }} files here.", "Open in another app")
            }
        }

        /** Text instead of a picture. */
        private fun tell(icon: Int, t: String, button: String?) {
            zoom.visibility = View.GONE
            middle.visibility = View.VISIBLE
            badge.setImageResource(icon)
            badge.setColorFilter(0xDDFFFFFF.toInt())
            text.text = t
            action.visibility = if (button == null || on.trash.isNotEmpty()) View.GONE else View.VISIBLE
            action.text = button
            action.setOnClickListener { f?.let { openOutside(this@ViewerActivity, it.path) { m -> say(m) } } }
        }

        private fun readWords(item: Stock.Item) {
            try {
                pool.execute {
                    if (f !== item) return@execute
                    val s = Docs.preview(item.file)
                    runOnUiThread {
                        if (f !== item || isDestroyed) return@runOnUiThread
                        if (s == null) return@runOnUiThread tell(R.drawable.ic_doc, "${item.name}\n\nThere are no words to show here.", "Open in another app")
                        words.text = s
                        page.visibility = View.VISIBLE
                        page.scrollTo(0, 0)
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {} // closing
        }

        /** Reads the picture in the background: as large as the screen, or in detail once zoomed in ([again]). */
        private fun read(item: Stock.Item, again: Boolean = false) {
            val page = pdfAt
            val px = if (again) minOf(4096, screen * 2) else screen
            try {
                pool.execute {
                    if (f !== item || pdfAt != page) return@execute // swiped on
                    var n = 0
                    val b: Bitmap? = try {
                        when (look(item)) {
                            Look.PDF -> Pictures.pdf(item.file, page, px) { n = it }
                            Look.VIDEO -> Thumbs.large(applicationContext, item.path, item.id, px)
                            else -> Pictures.load(item.path, px, screen = true)
                        }
                    } catch (_: Throwable) { null }
                    runOnUiThread {
                        if (f !== item || pdfAt != page || isDestroyed) return@runOnUiThread
                        if (n > 1) { pdfCount = n; pages.visibility = View.VISIBLE; pageText.text = "Page ${page + 1} of $n" }
                        if (b != null) zoom.show(b, again)
                        else if (!again && look(item) != Look.VIDEO) tell(
                            if (look(item) == Look.PDF) R.drawable.ic_doc else R.drawable.ic_photo,
                            if (look(item) == Look.PDF) "This PDF cannot be shown here. It may have a password." else "This photo cannot be opened. The file is damaged or not complete.",
                            "Open in another app",
                        )
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {} // closing
        }

        private fun turn(step: Int) {
            val to = pdfAt + step
            if (to !in 0 until pdfCount) return
            pdfAt = to
            sharp = false
            f?.let { read(it) }
        }

        private fun offerPlay(item: Stock.Item) {
            play.visibility = View.VISIBLE
            play.setOnClickListener { start(item) }
        }

        private fun start(item: Stock.Item) {
            stop()
            play.visibility = View.GONE
            val audio = look(item) == Look.AUDIO
            val v = VideoView(context)
            player = v
            // Above the buttons at the bottom; for audio only its controls are seen.
            addView(v, LayoutParams(if (audio) dp(1) else MATCH, if (audio) dp(1) else MATCH, Gravity.CENTER).apply { bottomMargin = dp(if (audio) 0 else 96); topMargin = dp(if (audio) 0 else 64) })
            v.setMediaController(MediaController(this@ViewerActivity).apply { setAnchorView(if (audio) this@Cell else v) })
            v.setOnPreparedListener { v.start(); if (!audio) zoom.visibility = View.GONE }
            v.setOnCompletionListener { stop(); offerPlay(item) }
            v.setOnErrorListener { _, _, _ -> stop(); offerPlay(item); say("This file cannot be played here. Tap Open."); true }
            v.setVideoPath(item.path)
        }

        fun stop() {
            val v = player ?: return
            player = null
            v.stopPlayback()
            removeView(v)
            f?.let { if (look(it) == Look.VIDEO) zoom.visibility = View.VISIBLE; offerPlay(it) }
        }
    }

    // -------------------------------------------------------------- buttons

    /** Takes the file out of the list and shows the next one. */
    private fun drop(f: Stock.Item, bytes: Long): Int {
        val i = on.files.indexOf(f)
        gone[f.path] = bytes
        on.files.remove(f)
        if (on.files.isNotEmpty()) pager.show(on.files.size, minOf(i, on.files.size - 1))
        return i
    }

    private fun delete() {
        val f = file() ?: return
        var i = 0
        bin.delete(f, on.what, gone = { b ->
            i = drop(f, b.bytes)
            if (on.files.isEmpty()) { // the list below shows that it is empty
                android.widget.Toast.makeText(this, if (b.items.firstOrNull()?.day == "") "Deleted for good" else "Moved to Trash", android.widget.Toast.LENGTH_SHORT).show()
                finish()
            }
        }, back = {
            gone.remove(f.path)
            on.files.add(i.coerceIn(0, on.files.size), f)
            pager.show(on.files.size, i)
        })
    }

    private fun restore() {
        val f = file() ?: return
        val t = on.trash[f.path] ?: return
        work({ Engine.restoreItems(applicationContext, listOf(t)) }) { (n, _) ->
            if (n == 0) return@work say("It could not be put back: a file with this name is there already")
            left(f, "Restored")
        }
    }

    private fun forever() {
        val f = file() ?: return
        val t = on.trash[f.path] ?: return
        AlertDialog.Builder(this)
            .setTitle("Delete forever?")
            .setMessage("${f.name}, ${Ui.size(f.size)}, will be deleted from the phone for good. This cannot be undone.")
            .setPositiveButton("Delete forever") { _, _ ->
                work({ Engine.deleteFromTrash(applicationContext, listOf(t)) }) { m -> CleanLog.add(m); left(f, "Deleted for good") }
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** A file has left the Trash. */
    private fun left(f: Stock.Item, msg: String) {
        drop(f, -f.size)
        if (on.files.isEmpty()) { android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show(); finish() } else say(msg)
    }

    private fun details() {
        val f = file() ?: return
        val t = on.trash[f.path]
        val path = t?.orig ?: f.path
        work({ if (f.id >= 0 && Thumbs.isImage(path)) LabelStore.get(applicationContext).labelOf(f.id) else null }) { l ->
            val sb = StringBuilder()
            if (f.kind.isNotEmpty()) sb.append("Kind: ").append(Engine.kindName(f.kind)).append('\n')
            if (f.who != null) sb.append(f.who).append('\n')
            sb.append("Size: ").append(Ui.size(f.size)).append('\n')
            if (f.modified > 0) sb.append("Date: ").append(kit.day(f.modified)).append('\n')
            if (t != null) sb.append("In the Trash: ").append(Ui.count(t.daysLeft, "day")).append(" left\n")
            sb.append("Folder: ").append(File(path).parent)
            if (l != null && l.caption.isNotBlank()) sb.append("\n\nAI: ").append(l.caption)
            if (l != null && l.ocr.isNotBlank()) sb.append("\n\nText in the photo:\n").append(l.ocr)
            AlertDialog.Builder(this).setTitle(f.name).setMessage(sb.toString()).setPositiveButton("Close", null).show()
        }
    }
}
