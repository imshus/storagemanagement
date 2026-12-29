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
 * the pages of PDF and Word files, the tables of Excel files and the words of other documents show here;
 * Open shows a file in its own app. A document is told by what is in it, so one without an ending
 * ("DOC-20251229-WA0001.") or with a wrong one opens too. A file with a password asks for it.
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
                // Other apps go by the ending: a file without one is handed over with the right one.
                val uri = if (FileType.ending(f.name).isEmpty()) null else try {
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

        /** By what is in it, then by its name: WhatsApp saves some documents without an ending. */
        fun mime(f: File): String = known("x." + FileType.real(f)) ?: known(f.name) ?: "*/*"

        /** The copies of locked files that were opened with their password: only for as long as they are looked at. */
        private fun openDir(ctx: android.content.Context) = File(ctx.cacheDir, "unlocked")
        fun wipe(ctx: android.content.Context) { openDir(ctx).deleteRecursively() }

        private fun hand(from: Activity, uri: Uri, type: String, say: (String) -> Unit) = try {
            from.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) { say("There is no app on this phone to open this file") }

        /** On mobile data the app asks before it loads more than this. */
        private const val MUCH = 20_000_000L

        private val WORDS = setOf("txt", "md", "rtf", "odt", "odp", "ppt", "pptx", "epub", "log", "json", "xml", "vcf", "ics")
        /** Office files, which can have a password. */
        private val OFFICE = FileType.TABLES + FileType.PAGES + setOf("ppt", "pptx", FileType.LOCKED)
    }

    private enum class Look { IMAGE, VIDEO, AUDIO, PDF, SHEET, PAGE, WORDS, OTHER }

    /** What files really are, once somebody has looked: an ending, or "" when nobody knows. By path. */
    private val found = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Files that need a password. */
    private val locked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Locked files that are open now: their copy without the lock, or the password for a PDF. Forgotten with this page. */
    private val unlocked = java.util.concurrent.ConcurrentHashMap<String, File>()
    private val passwords = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun ending(f: Stock.Item): String = found[f.file.path] ?: FileType.ending(f.path)

    private fun look(f: Stock.Item): Look {
        val e = ending(f)
        return when {
            // Some phones save calls as .3gp, which is a video by its name.
            f.kind in Audio.KINDS || e in FileType.SOUNDS -> Look.AUDIO
            e in FileType.PICTURES -> Look.IMAGE
            e in FileType.VIDEOS -> Look.VIDEO
            e == "pdf" -> Look.PDF
            e in FileType.TABLES -> Look.SHEET
            e in FileType.PAGES || e == FileType.LOCKED -> Look.PAGE
            e in WORDS -> Look.WORDS
            else -> Look.OTHER
        }
    }

    /** Finds out what a file is: by its content, its name, and at last by trying to open it as one kind after the other. Reads the file. */
    private fun identify(f: File): String {
        val seen = try { FileType.of(f) } catch (_: Exception) { "" }
        val e = FileType.real(f)
        if (e.isNotEmpty()) return e
        if (seen == FileType.LOCKED) return seen
        android.graphics.BitmapFactory.Options().let { o ->
            o.inJustDecodeBounds = true
            android.graphics.BitmapFactory.decodeFile(f.path, o)
            if (o.outWidth > 0) return MimeTypeMap.getSingleton().getExtensionFromMimeType(o.outMimeType)?.takeIf { it in FileType.PICTURES } ?: "jpg"
        }
        val m = android.media.MediaMetadataRetriever()
        try {
            m.setDataSource(f.path)
            if (m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null) return "mp4"
            if (m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null) return "m4a"
        } catch (_: Exception) {} finally { try { m.release() } catch (_: Exception) {} }
        try { PdfBook.open(f, null).use { if (it.pages > 0) return "pdf" } } catch (_: SecurityException) { return "pdf" } catch (_: Throwable) {}
        try { if (WordPage.read(f).width > 0) return "docx" } catch (_: Throwable) {}
        return ""
    }

    /** Opens the lock of a file; throws [WrongPassword]. Not on the main thread. */
    private fun unlock(item: Stock.Item, password: String) {
        val path = item.file.path
        if (look(item) == Look.PDF && PdfBook.knowsPasswords()) {
            try { PdfBook.open(item.file, password).close() } catch (_: SecurityException) { throw WrongPassword() }
            passwords[path] = password
        } else {
            val to = File(openDir(this).apply { mkdirs() }, "${System.nanoTime()}")
            try {
                if (look(item) == Look.PDF) PdfLock.open(item.file, password, to) else OfficeLock.open(item.file, password, to).let { if (it.isNotEmpty()) found[path] = it }
            } catch (e: Throwable) { to.delete(); throw e }
            unlocked[path] = to
        }
        locked.remove(path)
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
        if (savedInstanceState == null) wipe(this)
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
        if (::pager.isInitialized) pager.each { it.leave(); it.close() }
        passwords.clear()
        if (isFinishing) wipe(this)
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
        // A name without an ending does not say what the file is.
        val type = if (FileType.ending(f.name).isEmpty()) found[f.file.path]?.takeIf { it.isNotEmpty() && it != FileType.LOCKED }?.uppercase(Locale.ROOT) else null
        sub.text = listOfNotNull("${kit.fmt(pager.at + 1)} of ${kit.fmt(pager.count)}", type, Ui.size(f.size), if (f.cloud != null) "in the cloud" else null, if (f.modified > 0) kit.day(f.modified) else null, f.who).joinToString(" · ")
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
        /** All pages of a PDF, those of a Word file, and the tables of an Excel file; made when the first one is opened. */
        private var pdf: PdfView? = null
        private var paper: PageView? = null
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
        /** A locked file whose password is asked for once its page is on screen. */
        private var ask: Stock.Item? = null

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
            paper?.visibility == View.VISIBLE -> paper!!.canPan(dir)
            sheet?.visibility == View.VISIBLE -> sheet!!.canPan(dir)
            else -> false
        }

        /** Closes the document that is open here. */
        fun leave() {
            pdf?.run { close(); visibility = View.GONE }
            paper?.run { if (visibility == View.VISIBLE) clear(); visibility = View.GONE }
            sheet?.visibility = View.GONE
            book = null
        }

        /** The whole page is closed. */
        fun close() { paper?.let { removeView(it); it.destroy() }; paper = null }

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
            ask = null
            val c = item.cloud
            if (c != null && !item.file.isFile) far(item, c) else near(item)
        }

        // ------------------------------------------------- from the cloud

        /** A file that is only in the cloud: its small picture now, the rest as soon as it is here. */
        private fun far(item: Stock.Item, c: CloudStored) {
            val l = look(item)
            // These have no picture to wait for; one that does not say what it is must be here to be looked at.
            if (l == Look.AUDIO || l == Look.OTHER && FileType.ending(item.name).isNotEmpty()) return near(item)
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
            ask?.let { ask = null; if (it === f) askPassword(it) }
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
            fun go() = later {
                val uri = CloudFiles.uri(context, c.id, CloudFiles.named(item.file))
                val type = mime(item.file)
                runOnUiThread { if (!isDestroyed) hand(this@ViewerActivity, uri, type, ::say) }
            }
            if (item.file.isFile) return go()
            stop()
            costly(item) { fetch(item, c) { near(item); go() } }
        }

        /** A file that can be read here and now. */
        private fun near(item: Stock.Item) {
            val path = item.file.path
            // Documents and files without a known ending are looked into first; pictures only when they do not open.
            if (!found.containsKey(path) && look(item) !in setOf(Look.IMAGE, Look.VIDEO, Look.AUDIO) && item.file.isFile) return study(item)
            if (path in locked) return needPassword(item)
            when (look(item)) {
                Look.IMAGE -> { zoom.visibility = View.VISIBLE; Thumbs.ready(item.path)?.let { zoom.show(it) }; read(item) }
                Look.PDF -> readPdf(item)
                Look.SHEET -> readSheet(item)
                Look.PAGE -> readPage(item)
                Look.WORDS -> readWords(item)
                Look.VIDEO -> { Thumbs.ready(item.path)?.let { zoom.show(it) }; read(item); offerPlay(item) }
                Look.AUDIO -> { tell(R.drawable.ic_audio, item.who ?: item.name, null); offerPlay(item) }
                Look.OTHER -> tell(R.drawable.ic_doc, "${item.name}\n\n" + ending(item).uppercase(Locale.ROOT).let { if (it.isEmpty()) "Swift tried every kind of file it knows, but this one is none of them." else "Swift cannot show $it files here." }, "Open in another app")
            }
        }

        /** Looks into the file: what it is, and whether it has a password. */
        private fun study(item: Stock.Item) = later(item) {
            val path = item.file.path
            val e = try { identify(item.file) } catch (_: Throwable) { FileType.ending(item.name) }
            found[path] = e
            if (e != FileType.ending(item.name)) CleanLog.add("VIEWER: a file called .${FileType.ending(item.name)} is ${e.ifEmpty { "not known" }}")
            // A table that is only locked against changes opens without a question.
            if (e in OFFICE && OfficeLock.needs(item.file)) { locked.add(path); try { unlock(item, OfficeLock.READER) } catch (_: Throwable) {} }
            runOnUiThread { if (f === item && !isDestroyed) { near(item); if (this === pager.current) titles() } }
        }

        /** A picture or a video that does not open may be something else. False when that was looked at before. */
        private fun other(item: Stock.Item): Boolean {
            if (found.containsKey(item.file.path) || !item.file.isFile) return false
            val was = look(item)
            later(item) {
                val e = try { identify(item.file) } catch (_: Throwable) { "" }
                if (e.isNotEmpty()) found[item.file.path] = e
                runOnUiThread {
                    if (f !== item || isDestroyed) return@runOnUiThread
                    if (e.isNotEmpty() && look(item) != was) { zoom.show(null); play.visibility = View.GONE; study(item) } else { found[item.file.path] = ending(item); broken(item) }
                }
            }
            return true
        }

        private fun broken(item: Stock.Item) =
            if (look(item) == Look.VIDEO) say("This file cannot be played here. Tap Open.")
            else tell(R.drawable.ic_photo, "This photo cannot be opened. The file is damaged or not complete.", "Open in another app")

        /** Text instead of a picture. */
        private fun tell(icon: Int, t: String, button: String?, trash: Boolean = false, tap: () -> Unit = { f?.let { outside(it) } }) {
            zoom.visibility = View.GONE
            middle.visibility = View.VISIBLE
            badge.setImageResource(icon)
            badge.setColorFilter(0xDDFFFFFF.toInt())
            text.text = t
            action.visibility = if (button == null || on.trash.isNotEmpty() && !trash) View.GONE else View.VISIBLE
            action.text = button
            action.setOnClickListener { tap() }
        }

        private fun later(item: Stock.Item, job: () -> Unit) { try { pool.execute { if (f === item) job() } } catch (_: java.util.concurrent.RejectedExecutionException) {} } // closing

        private fun readPdf(item: Stock.Item) {
            val v = pdf ?: PdfView(context).also { v ->
                pdf = v
                v.onTap = { bars() }
                v.onPage = { p, n -> pdfAt = p; pageText.text = "Page ${kit.fmt(p + 1)} of ${kit.fmt(n)}" }
                addView(v, 1, LayoutParams(MATCH, MATCH))
            }
            v.visibility = View.VISIBLE
            v.open(unlocked[item.file.path] ?: item.file, passwords[item.file.path]) { r ->
                if (f !== item || isDestroyed) return@open
                r.onSuccess { n ->
                    zoom.visibility = View.GONE
                    pdfCount = n
                    pages.visibility = if (n > 1) View.VISIBLE else View.GONE
                }.onFailure { e ->
                    v.visibility = View.GONE
                    CleanLog.add("VIEWER: PDF not opened (${e.javaClass.simpleName})")
                    if (e is SecurityException) { locked.add(item.file.path); needPassword(item) }
                    else tell(R.drawable.ic_doc, "${item.name}\n\nThis PDF cannot be shown here. It is damaged or not complete.", "Open in another app")
                }
            }
        }

        /** The question for the password comes by itself, as soon as the page is on screen. */
        private fun needPassword(item: Stock.Item) {
            tell(R.drawable.ic_key, "${item.name}\n\nThis file has a password.", "Enter password", trash = true) { askPassword(item) }
            if (this === pager.current && !isFinishing) askPassword(item) else ask = item
        }

        private var box: AlertDialog? = null
        /** The password is only used to open the file now; it is not kept. */
        private fun askPassword(item: Stock.Item) {
            if (box?.isShowing == true || isFinishing || isDestroyed) return
            val hidden = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            val field = android.widget.EditText(this@ViewerActivity).apply {
                inputType = hidden
                hint = "Password"
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                if (android.os.Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            val wrong = kit.text("", 13f, 0xFFFF8A80.toInt(), 600).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            val open = android.widget.CheckBox(this@ViewerActivity).apply {
                text = "Show password"
                setOnCheckedChangeListener { _, on ->
                    field.inputType = if (on) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else hidden
                    field.setSelection(field.text.length)
                }
            }
            val col = kit.column().apply {
                setPadding(dp(22), dp(8), dp(22), 0)
                addView(field)
                addView(wrong)
                addView(open)
                addView(kit.text("Banks and Aadhaar often use your birth date, PAN or part of your name. The mail or message with the file says which.", 12.5f, 0xB3FFFFFF.toInt()), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
            }
            val d = AlertDialog.Builder(this@ViewerActivity).setTitle("This file has a password").setView(ScrollView(context).apply { addView(col) }).setPositiveButton("Open", null).setNegativeButton("Cancel", null).create()
            box = d
            fun go() {
                val w = field.text.toString()
                val b = d.getButton(AlertDialog.BUTTON_POSITIVE)
                if (w.isEmpty() || !b.isEnabled) return
                b.isEnabled = false
                wrong.visibility = View.GONE
                try {
                    pool.execute {
                        val r = try { unlock(item, w); null } catch (e: Throwable) { e }
                        runOnUiThread {
                            if (isDestroyed || !d.isShowing) return@runOnUiThread
                            b.isEnabled = true
                            if (r is WrongPassword) { wrong.text = "This password is not right. Try again."; wrong.visibility = View.VISIBLE; field.selectAll(); return@runOnUiThread }
                            d.dismiss()
                            if (f !== item) return@runOnUiThread
                            if (r == null) { middle.visibility = View.GONE; near(item) }
                            else {
                                CleanLog.add("VIEWER: lock not opened (${r.javaClass.simpleName})")
                                tell(R.drawable.ic_key, "${item.name}\n\nSwift does not know this kind of lock. The app for this file does.", "Open in another app")
                            }
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {} // closing
            }
            field.setOnEditorActionListener { _, id, e -> if (id == android.view.inputmethod.EditorInfo.IME_ACTION_DONE || e?.keyCode == android.view.KeyEvent.KEYCODE_ENTER) { go(); true } else false }
            d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            d.show()
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { go() }
            field.requestFocus()
        }

        /** A Word file or a saved web page, as it looks on paper. */
        private fun readPage(item: Stock.Item) {
            zoom.visibility = View.GONE
            val wide = resources.displayMetrics.run { widthPixels / density }
            later(item) {
                val file = unlocked[item.file.path] ?: item.file
                val e = ending(item)
                val r = try {
                    if (e == "htm" || e == "html") Result.success(PageView.web(file) to false) else {
                        val p = if (e == "doc" || e == "dot") OldWord.read(file) else WordPage.read(file)
                        Result.success(p.page((72 * p.width / wide).toInt(), (120 * p.width / wide).toInt()) to true)
                    }
                } catch (x: Throwable) { Result.failure(x) }
                runOnUiThread {
                    if (f !== item || isDestroyed) return@runOnUiThread
                    r.onSuccess { (html, isPaper) ->
                        // Some phones are without a web view for a while, when it is updated.
                        val v = try { paper ?: PageView(context, { bars() }, ::link) { close(); f?.let(::readWords) }.also { addView(it, 1, LayoutParams(MATCH, MATCH)); paper = it } } catch (x: Throwable) { CleanLog.add("VIEWER: no web view (${x.javaClass.simpleName})"); null }
                        if (v == null) return@onSuccess readWords(item)
                        // The pages of Word have room for the bars; a web page stands between them.
                        v.layoutParams = LayoutParams(MATCH, MATCH).apply { if (!isPaper) { topMargin = dp(64); bottomMargin = dp(84) } }
                        v.visibility = View.VISIBLE
                        v.show(file, html, isPaper)
                    }.onFailure { x ->
                        CleanLog.add("VIEWER: $e not opened as pages (${x.javaClass.simpleName})")
                        readWords(item)
                    }
                }
            }
        }

        /** A link in a document leaves the app, so the whole address is shown first. */
        private fun link(to: Uri) {
            if (to.scheme !in setOf("http", "https", "mailto", "tel")) return
            AlertDialog.Builder(this@ViewerActivity).setTitle("Open this link?").setMessage(to.toString())
                .setPositiveButton("Open") { _, _ -> try { startActivity(Intent(Intent.ACTION_VIEW, to)) } catch (_: Exception) { say("There is no app on this phone to open this link") } }
                .setNegativeButton("Cancel", null).show()
        }

        private fun readSheet(item: Stock.Item) {
            val india = Locale.getDefault().country == "IN" || java.util.TimeZone.getDefault().id in setOf("Asia/Kolkata", "Asia/Calcutta")
            later(item) {
                val r = try { SheetTable.open(unlocked[item.file.path] ?: item.file, india).let { b -> Result.success(b to b.read(0)) } } catch (e: Throwable) { Result.failure(e) }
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
                    val s = Docs.preview(unlocked[item.file.path] ?: item.file, ending(item))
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
                        else if (!again && look(item) != Look.VIDEO && !other(item)) broken(item)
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
                if (c != null) costly(item) { play.visibility = View.GONE; fetch(item, c) { near(item); start(item) } } else if (!other(item)) broken(item)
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
