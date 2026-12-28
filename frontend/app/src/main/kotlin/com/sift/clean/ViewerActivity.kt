package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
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
 * One file on the whole screen: swipe to the next, pinch or double tap to zoom. Photos, videos, audio,
 * the pages of a PDF, the tables of Excel files and the words of other documents show here; Open shows a
 * file in its own app.
 * Delete, or pushing a picture up, moves the file to the Trash with Undo; a file from the Trash can
 * be restored or deleted for good. Files in the cloud have a green cloud and open straight from
 * there: videos and audio play while they load, the others are fetched into the app's own folder for
 * a while. A file that goes to the cloud or comes back stays on screen, as what it is now.
 */
class ViewerActivity : Activity() {

    companion object {
        private class Show(val files: ArrayList<Stock.Item>, var at: Int, val what: String, val trash: Map<String, Engine.TrashItem>, val listen: Boolean)
        /** Too long for an Intent, so the list is handed over here. Gone when Android has closed the app: then the viewer closes too. */
        private var show: Show? = null

        /** Path and size of files that left their list here. Minus = it left the Trash. 0 = it went to the cloud, or left it. */
        private val gone = HashMap<String, Long>()

        /** A video plays at once; a recording only with [listen], when its play button was tapped. */
        fun open(from: Activity, files: List<Stock.Item>, at: Int, what: String, trash: Map<String, Engine.TrashItem> = emptyMap(), listen: Boolean = false) {
            if (files.isEmpty()) return
            show = Show(files.mapTo(ArrayList(files.size)) { f -> f.cloud?.let { Cloud.item(from, it, f) } ?: f }, at.coerceIn(0, files.size - 1), what, trash, listen)
            from.startActivity(Intent(from, ViewerActivity::class.java))
        }

        /** Files that are in the cloud, not on the phone. */
        fun openCloud(from: Activity, files: List<CloudStored>, at: Int) = open(from, files.map { Cloud.item(from, it) }, at, "Cloud")

        /** For the page that opened the viewer: what is gone since it asked last. */
        fun takeGone(): Map<String, Long> = HashMap(gone).also { gone.clear() }

        /** Shows a file in the phone's own app for it. */
        fun openOutside(from: Activity, path: String, say: (String) -> Unit) {
            Thread {
                val f = File(path)
                val type = mime(f)
                val uri = try {
                    from.contentResolver.query(
                        MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Files.FileColumns._ID),
                        "${MediaStore.Files.FileColumns.DATA} = ?", arrayOf(path), null,
                    )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), c.getLong(0)) else null }
                } catch (_: Exception) { null }
                // Documents of WhatsApp and new files are often not in Android's list; then Swift hands them over itself.
                from.runOnUiThread { if (f.isFile) hand(from, uri ?: CloudFiles.uri(from, f), type, say) else say("This file is not on the phone any more") }
            }.start()
        }

        private fun known(name: String): String? = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.ROOT))

        /** By its name, or by how it begins: WhatsApp saves some documents without an ending. */
        fun mime(f: File): String = known(f.name) ?: if (isPdf(f)) "application/pdf" else "*/*"

        private fun isPdf(f: File): Boolean = try { f.inputStream().use { s -> val b = ByteArray(5); s.read(b) == 5 && String(b, Charsets.ISO_8859_1) == "%PDF-" } } catch (_: java.io.IOException) { false }

        private fun hand(from: Activity, uri: Uri, type: String, say: (String) -> Unit) = try {
            from.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) { say("There is no app on this phone to open this file") }

        /** On mobile data the app asks before it loads more than this. */
        private const val MUCH = 20_000_000L

        private val AUDIO = setOf("mp3", "m4a", "aac", "opus", "ogg", "oga", "amr", "wav", "flac", "awb", "mid")
        private val SHEETS = setOf("xlsx", "xlsm", "xls", "ods", "csv", "tsv")
    }

    private enum class Look { IMAGE, VIDEO, AUDIO, PDF, SHEET, WORDS, OTHER }

    private fun look(f: Stock.Item): Look {
        val ext = f.path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            // Some phones save calls as .3gp, which is a video by its name.
            f.kind in Audio.KINDS || ext in AUDIO -> Look.AUDIO
            Thumbs.isImage(f.path) -> Look.IMAGE
            Thumbs.isVideo(f.path) -> Look.VIDEO
            ext == "pdf" -> Look.PDF
            ext in SHEETS -> Look.SHEET
            Docs.isDoc(f.file) -> Look.WORDS
            else -> odd.getOrPut(f.file.path) { if (isPdf(f.file)) Look.PDF else Look.OTHER }
        }
    }

    /** Files whose name does not say what they are. */
    private val odd = HashMap<String, Look>()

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
    private val net = lazy { Executors.newFixedThreadPool(3) }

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
        pager = SwipePager(this, { Cell() }, { c, i -> c.fill(on.files[i]) }, { c, dir -> if (dir == 0) !c.canPush else c.pans(dir) })
        pager.onPage = { i ->
            val swiped = i != on.at
            on.at = i
            pager.each { if (it !== pager.current) it.stop() }
            titles()
            pager.current.arrive()
            // The next video starts too; from the cloud only when that costs nothing.
            if (swiped && (on.files[i].cloud == null || Cloud.metered(this) != true)) pager.current.play(listen = false)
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

    /** What a file is after it went to the cloud, or came back from there; null when nothing changed. */
    private fun now(f: Stock.Item): Stock.Item? {
        val c = f.cloud ?: return Cloud.far(f.path)?.let { Cloud.item(this, it, f) }
        val back = Cloud.landed(this, c) ?: return null
        return Stock.Item(back.path, c.size, c.time, f.kind, who = f.who, tag = f.tag, camera = Rules.folderKind(back.path) == Rules.CAMERA)
    }

    private val cloudTold = { changed: Set<String> ->
        if (changed.isNotEmpty() && on.trash.isEmpty()) {
            val new = HashMap<Stock.Item, Stock.Item>()
            for ((i, f) in on.files.withIndex()) now(f)?.let { new[f] = it; on.files[i] = it; gone[f.path] = 0 }
            if (new.isNotEmpty()) pager.each { it.swap(new) }
        }
        if (!Cloud.running) Cloud.news()?.let { say(it) }
        titles()
    }
    override fun onStart() { super.onStart(); Cloud.listeners.add(cloudTold) }
    override fun onStop() { Cloud.listeners.remove(cloudTold); super.onStop() }

    override fun onPause() {
        super.onPause()
        if (::pager.isInitialized) pager.each { it.stop() }
    }

    override fun onDestroy() {
        pool.shutdownNow()
        if (net.isInitialized()) net.value.shutdownNow()
        if (::pager.isInitialized) pager.each { it.leave() }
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
        mark = kit.icon(R.drawable.ic_cloud_done, 0xFF34D399.toInt(), 24)
        r.addView(mark, LinearLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = dp(10) })
        return r
    }

    private fun buildBottom(): LinearLayout {
        val r = LinearLayout(this).apply { background = shade(false); setPadding(dp(8), dp(24), dp(8), dp(10)) }
        fun add(icon: Int, name: String, tap: () -> Unit): LinearLayout {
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
            return b
        }
        if (on.trash.isEmpty()) {
            add(R.drawable.ic_trash, "Delete") { if (file()?.cloud != null) deleteStored() else delete() }
            move = add(R.drawable.ic_cloud, "To cloud") { file()?.let { f -> f.cloud?.let { Cloud.restore(this, listOf(it), ::say) } ?: Cloud.send(this, listOf(f), ::say) } }
            add(R.drawable.ic_info, "Details") { details() }
            add(R.drawable.ic_open, "Open") { file()?.let { pager.current.outside(it) } }
        } else {
            add(R.drawable.ic_restore, "Restore") { restore() }
            add(R.drawable.ic_info, "Details") { details() }
            add(R.drawable.ic_trash, "Delete forever") { forever() }
        }
        return r
    }

    /** "To cloud", or "To phone" for a file that is in the cloud. */
    private var move: LinearLayout? = null
    /** The green cloud next to the name. */
    private lateinit var mark: View

    private fun titles() {
        val f = file() ?: return
        mark.visibility = if (on.trash.isEmpty() && Cloud.has(this, f)) View.VISIBLE else View.GONE
        mark.contentDescription = if (f.cloud != null) "In the cloud" else "In the cloud too"
        move?.let { b ->
            val far = f.cloud != null
            b.visibility = if (far || Cloud.on(this)) View.VISIBLE else View.GONE
            (b.getChildAt(0) as ImageView).setImageResource(if (far) R.drawable.ic_restore else R.drawable.ic_cloud)
            (b.getChildAt(1) as TextView).text = if (far) "To phone" else "To cloud"
            b.contentDescription = if (far) "Move this file back to the phone" else "Move this file to cloud"
        }
        title.text = f.name
        sub.text = listOfNotNull("${kit.fmt(pager.at + 1)} of ${kit.fmt(pager.count)}", Ui.size(f.size), if (f.cloud != null) "in the cloud" else null, if (f.modified > 0) kit.day(f.modified) else null, f.who).joinToString(" · ")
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
        /** All pages of a PDF, and the tables of an Excel file; made when the first one is opened. */
        private var pdf: PdfView? = null
        private var sheet: SheetPage? = null
        /** The file that is open as a table. */
        private var book: Book? = null
        private val pages = kit.across().apply { background = Ui.shape(context, 0xB3000000.toInt(), 999); setPadding(dp(4), 0, dp(4), 0) }
        private val pageText = kit.text("", 13f, Color.WHITE, 600)
        /** The words of a Word, PowerPoint or text file. */
        private val words = kit.text("", 15f, 0xF0FFFFFF.toInt()).apply { setLineSpacing(0f, 1.25f); setPadding(dp(20), dp(84), dp(20), dp(128)); setOnClickListener { bars() } }
        private val page = ScrollView(context).apply { isFillViewport = true; visibility = GONE; addView(words) }
        private var player: VideoView? = null
        private var f: Stock.Item? = null
        private var pdfAt = 0
        private var pdfCount = 0
        private var sharp = false
        /** How far a file from the cloud has come. */
        private val wait = kit.text("", 13f, Color.WHITE, 600).apply { background = Ui.shape(context, 0xB3000000.toInt(), 999); setPadding(dp(16), dp(9), dp(16), dp(9)); visibility = GONE }
        /** A file of the cloud that is fetched once its page is on screen. */
        private var todo: Stock.Item? = null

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
            addView(wait, LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(104) })
            zoom.onTap = { bars() }
            zoom.onZoom = { f?.let { if (!sharp && look(it) != Look.VIDEO) { sharp = true; read(it, again = true) } } }
            middle.setOnClickListener { bars() }
        }

        /** Pictures, videos and recordings can be pushed up to delete them; in a document that is reading on. */
        val canPush: Boolean get() = on.trash.isEmpty() && f?.cloud == null && !zoom.zoomed && f?.let { look(it) in setOf(Look.IMAGE, Look.VIDEO, Look.AUDIO) } == true

        /** The page itself uses a finger that moves right (1) or left (-1). */
        fun pans(dir: Int): Boolean = when {
            zoom.visibility == View.VISIBLE -> zoom.canPan(dir)
            pdf?.visibility == View.VISIBLE -> pdf!!.canPan(dir)
            sheet?.visibility == View.VISIBLE -> sheet!!.canPan(dir)
            else -> false
        }

        /** Closes the document that is open here. */
        fun leave() {
            pdf?.run { close(); visibility = View.GONE }
            sheet?.visibility = View.GONE
            book = null
        }

        /** Starts a video at once, and a recording when it is to be heard. */
        fun play(listen: Boolean) { f?.let { if (look(it) == Look.VIDEO || listen && look(it) == Look.AUDIO) start(it) } }

        /** The file of this page went to the cloud or came back. */
        fun swap(new: Map<Stock.Item, Stock.Item>) {
            fill(f?.let { new[it] } ?: return)
            if (this === pager.current) arrive()
        }

        fun fill(item: Stock.Item) {
            stop()
            leave()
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
            wait.visibility = View.GONE
            words.text = ""
            todo = null
            val c = item.cloud
            if (c != null && !item.file.isFile) far(item, c) else near(item)
        }

        // ------------------------------------------------- from the cloud

        /** A file that is only in the cloud: its small picture now, the rest as soon as it is here. */
        private fun far(item: Stock.Item, c: CloudStored) {
            val l = look(item)
            if (l == Look.AUDIO || l == Look.OTHER) return near(item) // these have no picture to wait for
            Cloud.small(c.id)?.let { zoom.show(it) } ?: later {
                val b = Cloud.readSmall(applicationContext, c)
                runOnUiThread { if (b != null && f === item && !isDestroyed && !item.file.isFile) zoom.show(b) }
            }
            if (l == Look.VIDEO) return offerPlay(item) // plays while it loads
            // The photo next to this one is fetched ahead, unless that costs something.
            if (l == Look.IMAGE && item.size < MUCH && Cloud.metered(context) != true) fetch(item, c) { near(item) } else todo = item
        }

        /** This page is on screen now. */
        fun arrive() {
            val item = todo ?: return
            todo = null
            item.cloud?.let { c -> costly(item) { fetch(item, c) { near(item) } } }
        }

        /** Asks before much is loaded with mobile data. */
        private fun costly(item: Stock.Item, go: () -> Unit) {
            if (item.size < MUCH || Cloud.metered(context) != true) return go()
            play.visibility = View.GONE
            tell(if (look(item) == Look.VIDEO) R.drawable.ic_video else R.drawable.ic_cloud, "${item.name}\n\nThe phone is on mobile data. Loading this file uses ${Ui.size(item.size)} of it.", "Load it") {
                middle.visibility = View.GONE
                zoom.visibility = View.VISIBLE
                go()
            }
        }

        private fun later(job: () -> Unit) { try { net.value.execute(job) } catch (_: java.util.concurrent.RejectedExecutionException) {} } // closing

        /** Loads the whole file; stops when the page shows another one. */
        private fun fetch(item: Stock.Item, c: CloudStored, done: () -> Unit) {
            wait.text = "Loading…"
            wait.visibility = View.VISIBLE
            later {
                var said = 0L
                val r = try {
                    Result.success(Cloud.open(applicationContext, c, { have ->
                        val t = System.currentTimeMillis()
                        if (t - said > 200) { said = t; runOnUiThread { if (f === item) wait.text = "Loading ${have * 100 / maxOf(1, c.size)}%" } }
                    }) { if (f !== item || isDestroyed) throw CloudMove.Stopped("") })
                } catch (e: Exception) { Result.failure(e) }
                runOnUiThread {
                    if (f !== item || isDestroyed) return@runOnUiThread
                    wait.visibility = View.GONE
                    r.onSuccess { done() }.onFailure { e ->
                        CleanLog.add("CLOUD: not opened (${e.javaClass.simpleName}: ${e.message})")
                        tell(R.drawable.ic_cloud, Cloud.trouble(e), "Try again") { fill(item); arrive() }
                    }
                }
            }
        }

        /** Opens the file in the phone's own app for it. */
        fun outside(item: Stock.Item) {
            val c = item.cloud ?: return openOutside(this@ViewerActivity, item.path, ::say)
            fun go() = hand(this@ViewerActivity, CloudFiles.uri(context, c.id, item.name), mime(item.file), ::say)
            if (item.file.isFile) return go()
            stop()
            costly(item) { fetch(item, c) { near(item); go() } }
        }

        /** A file that can be read here and now. */
        private fun near(item: Stock.Item) {
            when (look(item)) {
                Look.IMAGE -> { zoom.visibility = View.VISIBLE; Thumbs.ready(item.path)?.let { zoom.show(it) }; read(item) }
                Look.PDF -> readPdf(item, null)
                Look.SHEET -> readSheet(item)
                Look.WORDS -> readWords(item)
                Look.VIDEO -> { Thumbs.ready(item.path)?.let { zoom.show(it) }; read(item); offerPlay(item) }
                Look.AUDIO -> { tell(R.drawable.ic_audio, item.who ?: item.name, null); offerPlay(item) }
                Look.OTHER -> tell(R.drawable.ic_doc, "${item.name}\n\nSwift cannot show ${item.file.extension.uppercase(Locale.ROOT).ifEmpty { "these" }} files here.", "Open in another app")
            }
        }

        /** Text instead of a picture. */
        private fun tell(icon: Int, t: String, button: String?, tap: () -> Unit = { f?.let { outside(it) } }) {
            zoom.visibility = View.GONE
            middle.visibility = View.VISIBLE
            badge.setImageResource(icon)
            badge.setColorFilter(0xDDFFFFFF.toInt())
            text.text = t
            action.visibility = if (button == null || on.trash.isNotEmpty()) View.GONE else View.VISIBLE
            action.text = button
            action.setOnClickListener { tap() }
        }

        private fun later(item: Stock.Item, job: () -> Unit) { try { pool.execute { if (f === item) job() } } catch (_: java.util.concurrent.RejectedExecutionException) {} } // closing

        private fun readPdf(item: Stock.Item, password: String?) {
            val v = pdf ?: PdfView(context).also { v ->
                pdf = v
                v.onTap = { bars() }
                v.onPage = { p, n -> pdfAt = p; pageText.text = "Page ${kit.fmt(p + 1)} of ${kit.fmt(n)}" }
                addView(v, 1, LayoutParams(MATCH, MATCH))
            }
            v.visibility = View.VISIBLE
            v.open(item.file, password) { r ->
                if (f !== item || isDestroyed) return@open
                r.onSuccess { n ->
                    zoom.visibility = View.GONE
                    pdfCount = n
                    pages.visibility = if (n > 1) View.VISIBLE else View.GONE
                }.onFailure { e ->
                    v.visibility = View.GONE
                    CleanLog.add("VIEWER: PDF not opened (${e.javaClass.simpleName})")
                    if (e !is SecurityException) return@onFailure tell(R.drawable.ic_doc, "${item.name}\n\nThis PDF cannot be shown here. It is damaged or not complete.", "Open in another app")
                    if (!PdfBook.knowsPasswords()) return@onFailure tell(R.drawable.ic_doc, "${item.name}\n\nThis PDF has a password. This phone's Android cannot open it inside Swift, but a PDF app can.", "Open in another app")
                    tell(R.drawable.ic_doc, "${item.name}\n\n" + if (password == null) "This PDF has a password." else "This password is not right.", "Enter password") { askPassword(item) }
                }
            }
        }

        /** The password is only used to open the file now; it is not kept. */
        private fun askPassword(item: Stock.Item) {
            val field = android.widget.EditText(this@ViewerActivity).apply {
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                hint = "Password of this PDF"
            }
            val box = FrameLayout(context).apply { setPadding(dp(22), dp(8), dp(22), 0); addView(field) }
            AlertDialog.Builder(this@ViewerActivity).setTitle("Open with password").setView(box)
                .setPositiveButton("Open") { _, _ -> if (f === item && field.text.isNotEmpty()) { middle.visibility = View.GONE; readPdf(item, field.text.toString()) } }
                .setNegativeButton("Cancel", null).show()
            field.requestFocus()
        }

        private fun readSheet(item: Stock.Item) {
            val india = Locale.getDefault().country == "IN" || java.util.TimeZone.getDefault().id in setOf("Asia/Kolkata", "Asia/Calcutta")
            later(item) {
                val r = try { SheetTable.open(item.file, india).let { b -> Result.success(b to b.read(0)) } } catch (e: Throwable) { Result.failure(e) }
                runOnUiThread {
                    if (f !== item || isDestroyed) return@runOnUiThread
                    r.onSuccess { (b, s) ->
                        zoom.visibility = View.GONE
                        val v = sheet ?: SheetPage(kit, ::readTable).also { v ->
                            sheet = v
                            addView(v, 1, LayoutParams(MATCH, MATCH).apply { topMargin = dp(64); bottomMargin = dp(84) })
                        }
                        book = b
                        v.visibility = View.VISIBLE
                        v.show(b.names, s)
                    }.onFailure { e ->
                        CleanLog.add("VIEWER: table not opened (${e.javaClass.simpleName})")
                        tell(R.drawable.ic_doc, "${item.name}\n\n${(e as? SheetProblem)?.message ?: "This file is damaged or not complete."}", "Open in another app")
                    }
                }
            }
        }

        /** Another sheet of the open file. */
        private fun readTable(i: Int, done: (Sheet) -> Unit) {
            val item = f ?: return
            val b = book ?: return
            later(item) {
                val s = try { b.read(i) } catch (_: Throwable) { null }
                runOnUiThread { if (book === b && !isDestroyed) { if (s != null) done(s) else say("This sheet cannot be read") } }
            }
        }

        private fun readWords(item: Stock.Item) {
            zoom.visibility = View.GONE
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
            val px = if (again) minOf(4096, screen * 2) else screen
            try {
                pool.execute {
                    if (f !== item) return@execute // swiped on
                    val b: Bitmap? = try {
                        when (look(item)) {
                            Look.VIDEO -> Thumbs.large(applicationContext, item.path, item.id, px)
                            else -> Pictures.load(item.path, px, screen = true)
                        }
                    } catch (_: Throwable) { null }
                    runOnUiThread {
                        if (f !== item || isDestroyed) return@runOnUiThread
                        if (b != null) zoom.show(b, again)
                        else if (!again && look(item) != Look.VIDEO) tell(R.drawable.ic_photo, "This photo cannot be opened. The file is damaged or not complete.", "Open in another app")
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {} // closing
        }

        private fun turn(step: Int) {
            val to = pdfAt + step
            if (to in 0 until pdfCount) pdf?.go(to)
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
            val c = item.cloud?.takeIf { !item.file.isFile }
            v.setOnPreparedListener { v.start(); wait.visibility = View.GONE; if (!audio) zoom.visibility = View.GONE }
            v.setOnCompletionListener { stop(); offerPlay(item) }
            v.setOnErrorListener { _, _, _ ->
                stop()
                offerPlay(item)
                // It does not play while it loads: then the whole file first.
                if (c != null) costly(item) { play.visibility = View.GONE; fetch(item, c) { near(item); start(item) } } else say("This file cannot be played here. Tap Open.")
                true
            }
            if (c == null) return v.setVideoPath(item.path)
            wait.text = "Loading…"
            wait.visibility = View.VISIBLE
            val (uri, key) = Backend.cloudAddress(context, "/files/${c.id}")
            v.setVideoURI(uri, key)
        }

        fun stop() {
            val v = player ?: return
            player = null
            v.stopPlayback()
            removeView(v)
            wait.visibility = View.GONE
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
        bin.delete(listOf(f), on.what, gone = { b ->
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

    /** Deletes a file in the cloud. */
    private fun deleteStored() {
        val f = file() ?: return
        val c = f.cloud ?: return
        val twins = Cloud.twins(this, c)
        AlertDialog.Builder(this).setTitle("Delete from the cloud?")
            .setMessage("${c.name}, ${Ui.size(c.size)}, will be deleted from your cloud for good. If it is not on a phone too, there is no other copy. This cannot be undone." +
                if (twins.isEmpty()) "" else "\n\nThe same file is also in ${twins.joinToString(", ") { it.path.substringBeforeLast('/', "the main folder").substringAfterLast('/') }}, and the cloud keeps it only once. It goes from there too.")
            .setPositiveButton("Delete forever") { _, _ ->
                work({ Cloud.delete(applicationContext, listOf(c)) }) {
                    drop(f, 0)
                    if (on.files.isEmpty()) { android.widget.Toast.makeText(this, "Deleted from the cloud", android.widget.Toast.LENGTH_SHORT).show(); finish() } else say("Deleted from the cloud")
                }
            }.setNegativeButton("Cancel", null).show()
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
        f.cloud?.let { c ->
            val l = listOfNotNull(
                "Size: ${Ui.size(c.size)}", if (c.taken > 0) "Date: ${kit.day(c.taken)}" else null, "In your cloud since ${kit.day(c.savedAt)}",
                if (c.path.isNotEmpty()) "Folder on the phone: ${c.path.substringBeforeLast('/', "the main folder")}" else null, "Storage: ${Cloud.email(this) ?: "signed out"}",
            )
            AlertDialog.Builder(this).setTitle(c.name).setMessage(l.joinToString("\n")).setPositiveButton("Close", null).show()
            return
        }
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
