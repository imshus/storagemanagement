package com.sift.clean

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Move to cloud": files go to the user's account on the server and then leave the phone, those of the
 * camera too; and back, and then they leave the cloud. CloudMove decides when a copy may be deleted,
 * CloudAway remembers what the lists knew about a file, so it is back in them at once when it returns,
 * CloudService keeps the work alive, CloudTab is the page, and the only place that shows files of the
 * cloud. The Trash is left out. Every login has its own storage, and nothing on this phone goes over
 * to another login.
 */
object Cloud {
    enum class Doing(val text: String) { MOVE("Moving"), COPY("Copying"), BACK("Moving back") }

    /** [key]: the file that is on its way (see [mine]). [done] and [total] are bytes, of everything in this run. */
    class Progress(val doing: Doing, val at: Int, val of: Int, val name: String, val percent: Int, val key: String = "", val done: Long = 0, val total: Long = 0) {
        val whole: Int get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else percent
    }

    /** How a run ended. [clean]: everything went well, and there is nothing else to say. */
    class End(val back: Boolean, val files: Int, val bytes: Long, val clean: Boolean)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    // -------------------------------------------------------------- account

    /** Does the server offer the cloud? Known from the last time it was asked. */
    fun on(ctx: Context) = prefs(ctx).getBoolean("cloud_on", false)
    fun email(ctx: Context): String? = prefs(ctx).getString("cloud_email", null)
    fun used(ctx: Context) = prefs(ctx).getLong("cloud_used", 0)
    fun quota(ctx: Context) = prefs(ctx).getLong("cloud_quota", 0)
    fun count(ctx: Context) = prefs(ctx).getInt("cloud_files", 0)
    val host: String get() = Backend.DEFAULT_URL.substringAfter("://")

    /** Writes down what the server says about the account. */
    fun save(ctx: Context, s: JSONObject) {
        if (s.optBoolean("signed_in")) {
            // What waits here and what is known of the cloud belongs to one login only.
            val before = prefs(ctx).getString("cloud_owner", null)
            if (before != null && before != s.getString("email")) forget(ctx)
            prefs(ctx).edit().putString("cloud_owner", s.getString("email")).apply()
        }
        val e = prefs(ctx).edit().putBoolean("cloud_on", s.optBoolean("on"))
            .putInt("cloud_chunk", s.optInt("chunk_bytes", 900_000).coerceIn(1_000, 8_000_000))
        if (s.optBoolean("signed_in")) {
            e.putString("cloud_email", s.getString("email")).putLong("cloud_used", s.optLong("used_bytes"))
                .putLong("cloud_quota", s.optLong("quota_bytes")).putInt("cloud_files", s.optInt("files"))
        } else e.remove("cloud_email").remove("cloud_used").remove("cloud_quota").remove("cloud_files")
        e.apply()
        main.post { listeners.forEach { it(emptySet()) } }
    }

    /** Asks the server; [full]: reads the list of files again in any case. Not on the main thread. */
    fun check(ctx: Context, full: Boolean = false) {
        Backend.ensureConnected(ctx)
        if (Backend.health(ctx).optJSONObject("cloud")?.optBoolean("on") == true) save(ctx, Backend.cloud(ctx, "GET", ""))
        else save(ctx, JSONObject())
        sync(ctx, full)
    }

    // ----------------------------------------------------------------- list

    private val ID = Regex("[0-9a-f-]{36}")

    /** One page of the files in the cloud, and where the next one starts (null: that was all). */
    fun list(ctx: Context, before: String?): Pair<List<CloudStored>, String?> {
        val r = Backend.cloud(ctx, "GET", "/files?limit=200" + if (before != null) "&before=$before" else "")
        val a = r.getJSONArray("files")
        val l = (0 until a.length()).map { a.getJSONObject(it) }.filter { ID.matches(it.getString("id")) }.map {
            CloudStored(it.getString("id"), it.getString("sha256"), it.getLong("size"), it.getString("name"), it.optString("path"), it.optString("kind"), it.optLong("taken_at"), it.optLong("saved_at"), it.optBoolean("thumb"))
        }
        return l to if (r.isNull("next")) null else r.getString("next")
    }

    // ---------------------------------- what is in the cloud, known here too

    @Volatile private var known: CloudShelf? = null
    private fun shelf(ctx: Context): CloudShelf = known ?: synchronized(this) { known ?: CloudShelf(File(ctx.filesDir, "cloud_files.txt")).also { known = it } }

    /** The files that are only in the cloud, as the lists would know them. */
    @Volatile private var away = CloudAway()

    /** The file that was at [path], when it is only in the cloud now. */
    fun far(path: String): CloudStored? = away[path]

    /** What came back to the phone in this run, as the lists knew it: they show it until the phone's files are read again. */
    @Volatile var returned = CloudAway()
        private set

    /** [l] with the files that have just come back and are not in it yet. */
    fun <T> plus(l: List<T>, back: List<T>, path: (T) -> String): List<T> = if (back.isEmpty()) l else l.mapTo(HashSet(), path).let { have -> l + back.filter { path(it) !in have } }

    /** Everything in the cloud, for its page: known on the phone, so it is there at once and without a network. The same photo from two folders is stored, and listed, once. */
    fun all(ctx: Context): List<CloudStored> = shelf(ctx).all().distinctBy { it.id }

    /** Works out again which files are only in the cloud. Not on the main thread. */
    @Synchronized fun sort(ctx: Context) {
        away = try { CloudAway.read(ctx, shelf(ctx).all()) } catch (e: Exception) { CleanLog.add("CLOUD: not sorted (${e.javaClass.simpleName}: ${e.message})"); CloudAway() }
    }

    /** Changes with everything that goes into the cloud or leaves it; see [learn]. */
    fun mark(ctx: Context) = shelf(ctx).changes

    /** Reads the whole list again when the server has another number of files than this phone knows of. */
    private fun sync(ctx: Context, full: Boolean) {
        if (email(ctx) == null || running || !full && shelf(ctx).let { it.count() == count(ctx) && it.bytes() == used(ctx) }) return
        val since = mark(ctx)
        val l = ArrayList<CloudStored>()
        var next: String? = null
        do { val (page, more) = list(ctx, next); l += page; next = more } while (next != null)
        learn(ctx, l, since)
    }

    /** The whole list of the cloud has been read; [since] is the [mark] from before. Not on the main thread. */
    fun learn(ctx: Context, all: List<CloudStored>, since: Int) {
        if (running || !shelf(ctx).replace(all, since)) return
        saved(ctx).replace(shelf(ctx).all().mapNotNull { s -> here(s)?.let { it.path to s.size } }.toMap())
        sort(ctx)
        main.post { listeners.forEach { it(emptySet()) } }
    }

    // ----------------------------------------------- opened from the cloud

    @Volatile private var kept: CloudCache? = null
    private fun cache(ctx: Context): CloudCache = kept ?: synchronized(this) { kept ?: CloudCache(File(ctx.cacheDir, "cloud"), 200_000_000).also { kept = it } }
    private val opening = ConcurrentHashMap<String, Any>()

    /** A file of the cloud as the viewer knows files: its path is where [open] puts it. [f]: how a list shows it. */
    fun item(ctx: Context, s: CloudStored, f: Stock.Item? = null) = Stock.Item(cache(ctx).place(s.id, s.name).path, s.size, s.time, f?.kind ?: s.kind, who = f?.who, tag = f?.tag ?: "", cloud = s)

    /** Fetches a file of the cloud to look at it. It does not come back to the phone's folders. Not on the main thread. */
    fun open(ctx: Context, s: CloudStored, progress: (Long) -> Unit, check: () -> Unit): File = synchronized(opening.getOrPut(s.id) { Any() }) {
        val c = cache(ctx)
        c.have(s.id, s.name, s.size)?.let { it.setLastModified(System.currentTimeMillis()); return@synchronized it }
        if (!c.room(s.id, s.size)) throw CloudMove.Unreadable("The phone does not have enough free space")
        val part = c.part(s.id)
        CloudMove.fetch(part, s.size, s.sha256, { from -> bytes(ctx, s, from) }, progress, check) { ms ->
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { check(); Thread.sleep(200) }
        }
        val to = c.place(s.id, s.name)
        to.parentFile?.mkdirs()
        if (!part.renameTo(to)) { part.delete(); throw CloudMove.Unreadable("The file could not be opened on the phone") }
        to
    }

    private fun bytes(ctx: Context, s: CloudStored, from: Long) = try { Backend.cloudOpen(ctx, "/files/${s.id}", from) } catch (e: Backend.ApiException) { throw refused(e) }

    /** What to say when [open] did not work. */
    fun trouble(e: Throwable) = when (e) {
        is CloudMove.Refused -> when (e.code) { 401, 403 -> "Sign in to your cloud again"; 404 -> "This file is not in your cloud any more"; else -> e.message ?: "The server does not answer" }
        is CloudMove.Unreadable -> e.message ?: "The file could not be opened"
        is IOException -> "No connection to the cloud"
        else -> "That did not work: ${e.message ?: e.javaClass.simpleName}"
    }

    /** The copy that [open] made, for another app (see CloudFiles). */
    fun opened(ctx: Context, id: String): File? = if (!ID.matches(id)) null else File(ctx.cacheDir, "cloud/$id").listFiles()?.singleOrNull { it.isFile }

    private val small = object : LruCache<String, Bitmap>(8_000_000) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }

    private fun smallFile(ctx: Context, id: String) = File(ctx.cacheDir, "cloud_small/$id")
    private fun keepSmall(ctx: Context, id: String, b: ByteArray) = try { smallFile(ctx, id).run { parentFile?.mkdirs(); writeBytes(b) } } catch (_: IOException) {}

    /** The small picture of a file in the cloud, if it has been read already. */
    fun small(id: String): Bitmap? = small.get(id)

    /** Reads it from the phone, or the first time from the server. Not on the main thread. */
    fun readSmall(ctx: Context, s: CloudStored): Bitmap? = small.get(s.id) ?: if (!s.thumb) null else try {
        fun show(b: ByteArray) = BitmapFactory.decodeByteArray(b, 0, b.size)?.also { small.put(s.id, it) }
        smallFile(ctx, s.id).takeIf { it.isFile }?.let { show(it.readBytes()) }
            ?: Backend.cloudOpen(ctx, "/files/${s.id}/thumb", 0).use { it.readBytes() }.let { b -> show(b)?.also { keepSmall(ctx, s.id, b) } }
    } catch (_: Exception) { null }

    private val pictures = Executors.newFixedThreadPool(3) { r -> Thread(r, "cloud pictures").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }

    /** Like Thumbs.into, for a file that is only in the cloud. */
    fun into(ctx: Context, v: ImageView, s: CloudStored, ready: (Boolean) -> Unit = {}) {
        v.tag = s.id
        v.foreground = if (Thumbs.isVideo(s.name)) ctx.getDrawable(R.drawable.ic_play_mark) else null
        v.foregroundGravity = Gravity.CENTER
        val there = small.get(s.id)
        v.setImageBitmap(there)
        ready(there != null)
        if (!s.thumb || there != null) return
        val app = ctx.applicationContext
        pictures.execute {
            if (v.tag != s.id) return@execute // scrolled away
            val b = readSmall(app, s) ?: return@execute
            v.post { if (v.tag == s.id) { v.setImageBitmap(b); ready(true) } }
        }
    }

    private fun drop(ctx: Context, s: CloudStored) {
        try { Backend.cloud(ctx, "DELETE", "/files/${s.id}") } catch (e: Backend.ApiException) { if (e.code != 404) throw e }
        val all = shelf(ctx).others(s) + s
        shelf(ctx).remove(s.id)
        cache(ctx).remove(s.id)
        smallFile(ctx, s.id).delete()
        for (p in all) here(p)?.let { saved(ctx).remove(it.path) }
    }

    /** The other places that show this file and have it only in the cloud: the same photo in two folders is stored once. */
    fun twins(ctx: Context, s: CloudStored): List<CloudStored> = shelf(ctx).others(s).filter { here(it) == null }

    /** Deletes files in the cloud for good. Not on the main thread. */
    fun delete(ctx: Context, l: List<CloudStored>) { try { l.forEach { drop(ctx, it) } } finally { sort(ctx) } }

    // ------------------------------------------------------ also on the phone

    @Volatile private var both: CloudSaved? = null
    private fun saved(ctx: Context): CloudSaved = both ?: synchronized(this) { both ?: CloudSaved(File(ctx.filesDir, "cloud_saved.txt")).also { both = it } }

    /** Is there a copy of this file in the cloud, as far as the phone knows? Only to show it. */
    fun has(ctx: Context, f: Stock.Item) = f.cloud != null || email(ctx) != null && saved(ctx).has(f.path, f.size)

    /** Where a file of the cloud was on this phone, if one of the same size is there. */
    private fun here(s: CloudStored): File? = s.home(Environment.getExternalStorageDirectory().path)?.let(::File)?.takeIf { it.length() == s.size }

    // ---------------------------------------------------------------- queue

    @Volatile private var waiting: CloudQueue? = null
    private fun queue(ctx: Context): CloudQueue = waiting ?: synchronized(this) { waiting ?: CloudQueue(File(ctx.filesDir, "cloud_queue.txt")).also { waiting = it } }
    /** Files on their way back; each one leaves the cloud then. */
    private val wanted = ConcurrentLinkedQueue<CloudStored>()
    /** Where files that came back lie now, by their id in the cloud and their old place. */
    private val landed = ConcurrentHashMap<String, File>()
    private fun mine(s: CloudStored) = "${s.id}\t${s.path}"

    /** What waits or is on its way now, with its size: the path of a file of the phone, or [mine] for one of the cloud. Only to show it. */
    private val moving = ConcurrentHashMap<String, Long>()
    private fun key(f: Stock.Item) = f.cloud?.let(::mine) ?: f.path
    private fun moves(f: Stock.Item) = moving.containsKey(key(f))
    /** Everything that is on its way now goes back to the phone. */
    val onlyBack: Boolean get() = moving.isNotEmpty() && moving.keys.all { '\t' in it }
    private fun repaint() { main.post { listeners.forEach { it(emptySet()) } } }

    fun left(ctx: Context) = queue(ctx).all().size + wanted.size
    fun clear(ctx: Context) { queue(ctx).clear(); wanted.clear(); moving.clear(); note = null }
    /** The work could not start. */
    fun stuck(why: String) { note = why; moving.clear(); repaint() }

    /** Nothing of this login is left on the phone: what waits, the files that were opened, the small pictures. */
    fun forget(ctx: Context) {
        clear(ctx)
        saved(ctx).clear()
        shelf(ctx).clear()
        away = CloudAway()
        landed.clear()
        cache(ctx).clear()
        File(ctx.cacheDir, "cloud_small").deleteRecursively()
        small.evictAll()
    }

    /** Where a file of the cloud lies on the phone, when it came back and is not in the cloud any more. */
    fun landed(ctx: Context, s: CloudStored): File? = if (shelf(ctx).has(s)) null else landed[mine(s)]?.takeIf { it.isFile }

    private fun inTrash(path: String) = path.startsWith(Engine.trashRoot.path + "/")

    private fun canGo(f: Stock.Item) = f.cloud == null && !inTrash(f.path)

    /** Is there anything here that can go to the cloud? Then the pages show their button. */
    fun offers(ctx: Context, files: List<Stock.Item>) = on(ctx) && files.any(::canGo)

    /** The cloud button of one file. [saved]: it is in the cloud. [far]: and only there. [part]: it waits or is on its way, and so many percent of it are there. */
    class Act(val saved: Boolean, val far: Boolean, val part: (() -> Int)? = null, val tap: () -> Unit) {
        val busy: Boolean get() = part != null
        fun says(name: String) = if (busy) "$name is on its way" else if (far) "$name is in the cloud. Tap to bring it back to the phone" else if (saved) "$name is in the cloud too" else "Move $name to cloud"
    }

    /** Null when the server has no cloud. */
    fun button(act: Activity, f: Stock.Item): Act? {
        val say = { m: String -> Toast.makeText(act, m, Toast.LENGTH_LONG).show() }
        if (moves(f)) return key(f).let { k -> Act(f.cloud != null, f.cloud != null, part = { now?.takeIf { it.key == k }?.percent ?: 0 }) { say(where() ?: "This file waits for its turn") } }
        val s = f.cloud ?: return if (offers(act, listOf(f))) Act(has(act, f), false) { send(act, listOf(f), say) } else null
        return Act(saved = true, far = true) { restore(act, listOf(s), say) }
    }

    /** The cloud button of a whole category, next to its trash can and for the same files, so never for camera files. Null: nothing to do. */
    fun button(act: Activity, l: List<Stock.Item>, say: (String) -> Unit): Act? {
        if (moving.isNotEmpty() && l.any(::moves)) return Act(saved = false, far = false, part = { now?.whole ?: 0 }) { say(where() ?: "These files wait for their turn") }
        val go = l.filter { !it.stays && !it.camera }
        return if (offers(act, go)) Act(saved = false, far = false) { send(act, go, say) } else null
    }

    /** How far the running work is. */
    private fun where() = now?.let { "${it.doing.text} ${it.at} of ${it.of}, ${it.percent}%" }

    /** "Move 3 to cloud" for a button. */
    fun label(files: List<Stock.Item>) = "Move to cloud · %,d".format(java.util.Locale.US, files.count(::canGo))

    /** "To phone · 3". */
    fun backLabel(files: List<Stock.Item>) = "To phone · %,d".format(java.util.Locale.US, files.count { it.cloud != null })

    /** The memory card can be ticked for the cloud, and what is in the cloud to bring it back. */
    fun canTick(ctx: Context, f: Stock.Item) = f.cloud != null || !f.stays || on(ctx)

    /** What "Select all" takes: every file on the page that can be ticked, camera files too. The buttons say how many each of them is for. */
    fun tickAll(ctx: Context, l: List<Stock.Item>): List<Stock.Item> = l.filter { canTick(ctx, it) }

    private var later: List<Stock.Item>? = null
    /** The files somebody chose before signing in. */
    fun takeLater(): List<Stock.Item>? = later.also { later = null }

    /** Null without a network; true when it costs data. */
    fun metered(ctx: Context): Boolean? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return if (cm.activeNetwork == null) null else cm.isActiveNetworkMetered
    }

    /**
     * Sends [files] at once, without a question, and deletes each one here once it is safe there: camera files too.
     * [done] runs when they are on their way.
     */
    fun send(act: Activity, files: List<Stock.Item>, say: (String) -> Unit, done: () -> Unit = {}) {
        if (!on(act)) return say("The cloud is not available on the server yet")
        val can = files.filter(::canGo).distinctBy { it.path }
        if (can.isEmpty()) return say(if (files.any { it.cloud != null }) "In the cloud already" else "Nothing to move")
        if (email(act) == null) {
            later = can // goes on there after signing in
            Toast.makeText(act, "Sign in to your cloud first", Toast.LENGTH_LONG).show()
            return page(act)
        }
        queue(act).add(can.map { CloudQueue.Entry(it.path, it.kind) })
        for (x in can) moving[x.path] = x.size
        val waits = go(act)
        val room = maxOf(0, quota(act) - used(act))
        // That they are on their way is seen: the panel shows it.
        (waits ?: if (can.sumOf { it.size } > room) "The cloud has ${Ui.size(room)} free, the rest stays on the phone" else null)?.let(say)
        done()
    }

    /** Fetches files back to the phone at once, without a question, and deletes each one in the cloud once it is whole here. */
    fun restore(act: Activity, files: List<CloudStored>, say: (String) -> Unit, done: () -> Unit = {}) {
        if (files.isEmpty()) return
        if (email(act) == null) return page(act)
        val again = files.mapTo(HashSet(), ::mine)
        wanted.removeAll { mine(it) in again }
        wanted.addAll(files)
        for (x in files) moving[mine(x)] = x.size
        val waits = go(act)
        val free = Environment.getExternalStorageDirectory().usableSpace
        (waits ?: if (files.sumOf { it.size } + SPARE > free) "The phone has ${Ui.size(free)} free, the rest stays in the cloud" else null)?.let(say)
        done()
    }

    /** Opens the page Cloud. */
    fun page(act: Activity) = if (act is MainActivity) act.go(MainActivity.Page.CLOUD) else act.startActivity(MainActivity.at(act, MainActivity.Page.CLOUD))

    /** Starts what waits. With mobile data only when it is not much, or that was allowed already; else says that it waits. */
    private fun go(act: Activity): String? {
        val costs = metered(act) == true
        val much = costs && !(running && mobileOk) && queue(act).all().sumOf { File(it.path).length() } + wanted.sumOf { it.size } > MOBILE
        goOn(act, costs && !much)
        repaint()
        return if (much) "Large files wait for Wi-Fi. To use mobile data, open Cloud and tap Go on" else null
    }

    /** Starts the work, or goes on with it. [data]: mobile data may be used too. */
    fun goOn(ctx: Context, data: Boolean = metered(ctx) == true) {
        mobileOk = data
        stopText = null
        note = null
        wifi(ctx, false)
        CloudService.start(ctx)
    }

    /** It stopped only because there is no Wi-Fi. */
    private fun wifi(ctx: Context, waits: Boolean) = prefs(ctx).edit().putBoolean("cloud_wifi", waits).apply()

    /** Goes on by itself when it was waiting for Wi-Fi and that is there now. For a page that comes on screen. */
    fun wake(ctx: Context) {
        if (!running && prefs(ctx).getBoolean("cloud_wifi", false) && left(ctx) > 0 && metered(ctx) == false && email(ctx) != null) goOn(ctx, false)
    }

    // ----------------------------------------------------------------- work

    private val busy = AtomicBoolean(false)
    val running: Boolean get() = busy.get()
    @Volatile var now: Progress? = null
        private set
    /** How the last run ended, when there is something to say. */
    @Volatile var note: String? = null
    private var told: String? = null
    /** How the last run in this start of the app ended. */
    @Volatile var last: End? = null
        private set
    /** [note], but each one only once. [panel]: this page has a panel, and that says it when all went well. On the main thread. */
    fun news(panel: Boolean = false): String? = note?.takeIf { it !== told }?.also { told = it }?.takeIf { !panel || last?.clean != true }
    @Volatile private var stopText: String? = null
    @Volatile private var mobileOk = false

    /** Told on the main thread now and then during a run, when it ended and when the account changed: which files left the phone or came back to it (all of this run). */
    val listeners = CopyOnWriteArraySet<(Set<String>) -> Unit>()

    fun stop(why: String = "Paused") { stopText = why }

    /** True for the one who has to call [run]. */
    fun begin() = busy.compareAndSet(false, true)

    private var askedNet = 0L
    private fun guard(ctx: Context) {
        stopText?.let { throw CloudMove.Stopped(it) }
        val t = System.currentTimeMillis()
        if (mobileOk || t - askedNet in 0..2000) return
        askedNet = t
        if (metered(ctx) == true) { wifi(ctx, true); throw CloudMove.Stopped("Waiting for Wi-Fi. Go on uses mobile data") }
    }

    private fun refused(e: Backend.ApiException) = CloudMove.Refused(e.code, e.plain, e.offset)

    private class Phone(val ctx: Context, val f: File, val kind: String) : CloudMove.Server {
        private fun <T> api(job: () -> T): T = try { job() } catch (e: Backend.ApiException) { throw refused(e) }

        private val path = f.path.removePrefix(Environment.getExternalStorageDirectory().path + "/")
        private val taken = f.lastModified()
        private var sha = ""
        private var size = 0L

        override fun begin(sha256: String, size: Long): CloudMove.Place = api {
            sha = sha256
            this.size = size
            val r = Backend.cloud(ctx, "POST", "/files", JSONObject().put("sha256", sha256).put("size", size).put("name", f.name).put("path", path).put("kind", kind).put("taken_at", taken))
            CloudMove.Place(r.getString("id"), r.getLong("offset"), r.getBoolean("done"))
        }
        override fun put(id: String, offset: Long, part: ByteArray): Long = api { Backend.cloud(ctx, "PUT", "/files/$id?offset=$offset", bytes = part).getLong("offset") }
        override fun finish(id: String): Pair<String, Long> = api { Backend.cloud(ctx, "POST", "/files/$id/finish").let { it.getString("sha256") to it.getLong("size") } }

        /** The server has the whole file: from now on the phone knows about it, with a small picture for the lists. */
        fun stored(id: String) {
            fun put(thumb: Boolean) = shelf(ctx).put(CloudStored(id, sha, size, f.name, path, kind, taken, System.currentTimeMillis(), thumb))
            put(false)
            if (!Thumbs.has(f.path)) return
            val b = Thumbs.large(ctx, f.path, -1, 160) ?: return
            for (q in intArrayOf(75, 40)) {
                val out = ByteArrayOutputStream()
                b.compress(Bitmap.CompressFormat.JPEG, q, out)
                if (out.size() >= 200_000) continue
                keepSmall(ctx, id, out.toByteArray())
                small.put(id, b)
                put(true)
                Backend.cloud(ctx, "PUT", "/files/$id/thumb", bytes = out.toByteArray())
                return
            }
        }
    }

    /** Tells the phone's own list about a file, and waits a moment until it knows. */
    private fun scan(ctx: Context, f: File) {
        val done = CountDownLatch(1)
        MediaScannerConnection.scanFile(ctx, arrayOf(f.path), null) { _, _ -> done.countDown() }
        done.await(3, TimeUnit.SECONDS)
    }

    /** Does everything that waits. Not on the main thread; see [begin]. */
    fun run(ctx: Context) {
        val changed = HashSet<String>()
        val q = queue(ctx)
        var n = 0
        var moved = 0
        var movedBytes = 0L
        var copied = 0
        var copiedBytes = 0L
        var back = 0
        var backBytes = 0L
        var failed = 0
        var why: String? = null
        var problem: String? = null
        val before = away
        val through = ArrayList<String>()
        /** The bytes of the files this run is through with; [counted]: of those that are still in [moving]. */
        var gone = 0L
        var counted = 0L
        var toldAt = System.currentTimeMillis()
        /** The pages show how far it is: every few seconds, and at the end. */
        fun tell(end: Boolean = false) {
            sort(ctx)
            returned = before.back(changed)
            if (end) moving.clear() else through.forEach(moving::remove)
            through.clear()
            counted = 0
            toldAt = System.currentTimeMillis()
            if (end) { now = null; busy.set(false) }
            val all = HashSet(changed)
            main.post { listeners.forEach { it(all) } }
        }
        fun step(doing: Doing, key: String, name: String, size: Long, have: Long) {
            now = Progress(doing, n, n - 1 + left(ctx), name, if (size > 0) (have * 100 / size).toInt() else 0, key, gone + have, maxOf(gone + size, gone - counted + moving.values.sum()))
        }
        fun wait(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { guard(ctx); Thread.sleep(250) } }
        try {
            for (x in q.all()) moving[x.path] = File(x.path).length()
            for (x in wanted) moving[mine(x)] = x.size
            Backend.ensureConnected(ctx)
            while (true) {
                if (through.isNotEmpty() && System.currentTimeMillis() - toldAt > 2500) tell()
                val b = wanted.peek()
                val e = if (b != null) null else q.first()
                if (b == null && e == null) break
                n++
                val f = File(e?.path ?: "")
                val key = if (b != null) mine(b) else f.path
                fun over() { val x = moving[key] ?: 0L; gone += x; counted += x; through.add(key); if (b != null) wanted.remove(b) else q.done(e!!) }
                try {
                    guard(ctx)
                    if (b != null) {
                        step(Doing.BACK, key, b.name, b.size, 0)
                        val to = landed[mine(b)]?.takeIf { it.length() == b.size } ?: bring(ctx, b, { step(Doing.BACK, key, b.name, b.size, it) }, ::wait)
                        landed[mine(b)] = to
                        changed.add(to.path)
                        CloudMove.release(to, b.size, b.sha256, { guard(ctx) }, ::wait) {
                            // The same photo may still be needed at another place of the lists.
                            if (twins(ctx, b).isNotEmpty()) shelf(ctx).leave(b) else try { drop(ctx, b) } catch (x: Backend.ApiException) { throw refused(x) }
                        }
                        saved(ctx).remove(to.path)
                        back++
                        backBytes += b.size
                    } else if (!inTrash(f.path)) {
                        val size = f.length()
                        val copy = e!!.copy
                        val doing = if (copy) Doing.COPY else Doing.MOVE
                        step(doing, key, f.name, size, 0)
                        val phone = Phone(ctx, f, e.kind)
                        val end = CloudMove.move(
                            f, phone, prefs(ctx).getInt("cloud_chunk", 900_000), if (copy) null else ({ it.delete() }),
                            progress = { step(doing, key, f.name, size, it) }, stored = phone::stored, check = { guard(ctx) }, wait = ::wait,
                        )
                        if (end == CloudMove.End.MOVED) {
                            moved++
                            movedBytes += size
                            changed.add(f.path)
                            saved(ctx).remove(f.path)
                            scan(ctx, f)
                        } else if (end == CloudMove.End.COPIED) {
                            copied++
                            copiedBytes += size
                            saved(ctx).add(f.path, size)
                        } else if (end != CloudMove.End.GONE) {
                            if (end == CloudMove.End.STAYS) saved(ctx).add(f.path, size)
                            failed++
                            problem = if (end == CloudMove.End.STAYS) "The phone did not allow deleting it, so it is in both places" else "It changed while it was sent, so it stays on the phone"
                        }
                    }
                    over()
                } catch (x: CloudMove.Refused) {
                    CleanLog.add("CLOUD: refused ${x.code}: ${x.message}")
                    if (x.code == 401 || x.code == 403) { why = "Sign in to your cloud again"; prefs(ctx).edit().remove("cloud_email").apply(); break }
                    if (x.code == 507 || x.code == 503 || x.code >= 500) { why = x.message; break }
                    failed++
                    problem = x.message
                    over()
                } catch (x: CloudMove.Unreadable) {
                    if (b != null) landed.remove(mine(b))
                    failed++
                    problem = x.message
                    over()
                }
            }
        } catch (x: CloudMove.Stopped) {
            why = x.message
        } catch (x: IOException) {
            why = "No connection to the cloud"
        } catch (x: Backend.ApiException) {
            why = "The server does not answer (${x.code})"
        } catch (x: Exception) {
            why = "That did not work: ${x.message ?: x.javaClass.simpleName}"
        }
        CleanLog.add("CLOUD: $moved moved, $copied copied, $back moved back, failed=$failed" + if (why != null) ", $why" else "")
        try {
            if (moved > 0) ServerSync.report(ctx, "cloud", moved, movedBytes, failed)
            if (back > 0) ServerSync.report(ctx, "restore", back, backBytes, what = "From the cloud")
            if (moved + copied + back > 0) save(ctx, Backend.cloud(ctx, "GET", ""))
        } catch (_: Exception) {}
        val files = left(ctx)
        note = listOfNotNull(
            if (moved > 0) "${Ui.count(moved, "file")} moved to the cloud, ${Ui.size(movedBytes)} freed on this phone." else null,
            if (copied > 0) "${Ui.count(copied, "file")} copied to the cloud. ${if (copied == 1) "It stays" else "They stay"} on this phone too." else null,
            if (back > 0) "${Ui.count(back, "file")} moved back to the phone and deleted from the cloud." else null,
            if (failed > 0) "${Ui.count(failed, "file")} did not work: ${problem?.trimEnd('.')}." else null,
            if (why != null) why.trimEnd('.') + (if (files > 0) ". ${Ui.count(files, "file")} waiting." else ".") else null,
        ).joinToString(" ").ifEmpty { null }
        ended = why != null
        last = End(back > 0 && moved + copied == 0, moved + copied + back, movedBytes + copiedBytes + backBytes, clean = why == null && failed == 0 && moved + copied + back > 0)
        tell(end = true)
    }

    @Volatile private var ended = false
    /** Were files added in the very last moment, when the run was over but still counted as running? */
    fun again(ctx: Context) = !ended && stopText == null && left(ctx) > 0

    private const val SPARE = 50_000_000L
    /** More than this does not start by itself with mobile data. */
    private const val MOBILE = 500_000_000L

    /** Fetches a file into its old folder, and says where it is. */
    private fun bring(ctx: Context, c: CloudStored, progress: (Long) -> Unit, wait: (Long) -> Unit): File {
        val root = Environment.getExternalStorageDirectory()
        var to = CloudMove.target(root, c.path, c.name)
        val stop = { guard(ctx) }
        if (to.isFile && to.length() == c.size && CloudMove.sha256(to, stop) == c.sha256) return to // it is here already
        if (to.parentFile?.let { it.isDirectory || it.mkdirs() } != true) {
            to = CloudMove.target(root, "", c.name)
            if (to.parentFile?.let { it.isDirectory || it.mkdirs() } != true) throw CloudMove.Unreadable("Swift may not write files. Allow All files access in Settings")
        }
        if (root.usableSpace < c.size + SPARE) throw CloudMove.Unreadable("The phone does not have enough free space")
        val part = File(to.parentFile, ".swift-${c.id}.part")
        CloudMove.fetch(part, c.size, c.sha256, { from -> bytes(ctx, c, from) }, progress, stop, wait)
        to = Engine.freeName(to)
        if (!part.renameTo(to)) { part.delete(); throw CloudMove.Unreadable("The file could not be saved on the phone") }
        if (c.taken > 0) to.setLastModified(c.taken)
        // The cloud's copy may go next: be sure that the phone keeps this one even if the power fails now.
        for (f in listOf(to, to.parentFile)) try {
            val fd = Os.open(f?.path, OsConstants.O_RDONLY, 0)
            try { Os.fsync(fd) } finally { Os.close(fd) }
        } catch (_: Exception) {} // not every folder can do that
        saved(ctx).add(to.path, c.size)
        // Brought back on purpose: the automatic clean leaves it alone.
        LabelStore.get(ctx).keep(c.sha256)
        Rules.keepFiles(ctx, listOf(to.path))
        scan(ctx, to)
        return to
    }

    // --------------------------------------------------------------- button

    /**
     * For the pages with floating buttons: [paint] shows the clouds as they are now and gets the files that have just come
     * back, [after] reads the phone's files again when some have left or come back. Listens while [v] is on screen.
     */
    fun follow(v: View, act: Activity, paint: (CloudAway) -> Unit, after: () -> Unit) {
        val told = { changed: Set<String> ->
            if (!act.isDestroyed) {
                paint(if (changed.isEmpty()) CloudAway() else returned)
                if (changed.isNotEmpty() && !running) after()
                if (!running) news(panel = true)?.let { Toast.makeText(act, it, Toast.LENGTH_LONG).show() }
            }
        }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) { listeners.add(told) }
            override fun onViewDetachedFromWindow(x: View) { listeners.remove(told) }
        })
    }
}

/** The cloud on a row or on a picture: on the phone, green with a tick = in the cloud, a gold ring that fills = on its way. It needs its own click listener. */
class CloudMark(ctx: Context, private val onPicture: Boolean = false) : FrameLayout(ctx) {
    private val kit = Kit(ctx)
    private val face = FrameLayout(ctx)
    private val pic = kit.icon(R.drawable.ic_cloud, Ui.MUTED, if (onPicture) 17 else 20)
    private var ring: Ring? = null

    init {
        face.addView(pic)
        addView(face, LayoutParams(kit.dp(if (onPicture) 25 else 28), kit.dp(if (onPicture) 25 else 28), Gravity.CENTER))
        kit.ripple(this)
    }

    fun show(act: Cloud.Act?, name: String) {
        visibility = if (act == null) View.GONE else View.VISIBLE
        if (act == null) return
        contentDescription = act.says(name)
        pic.visibility = if (act.busy) View.INVISIBLE else View.VISIBLE
        if (act.busy && ring == null) ring = Ring(context, onPicture).also { face.addView(it, LayoutParams(kit.dp(24), kit.dp(24), Gravity.CENTER)) }
        ring?.part = act.part
        ring?.visibility = if (act.busy) View.VISIBLE else View.GONE
        pic.setImageResource(if (act.saved) R.drawable.ic_cloud_done else R.drawable.ic_cloud)
        pic.setColorFilter(if (onPicture) android.graphics.Color.WHITE else if (act.saved) Ui.GOOD else Ui.MUTED)
        face.background = if (onPicture && act.saved && !act.busy) Ui.shape(context, GREEN, 999) else null
    }

    companion object { private val GREEN get() = Ui.GREEN }
}
