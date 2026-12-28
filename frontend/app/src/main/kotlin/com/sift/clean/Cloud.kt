package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Move to cloud": files go to the user's account on the server and then leave the phone; and back.
 * CloudMove decides when a file may be deleted here, CloudService keeps the work alive, CloudActivity
 * is the page. Camera files, the Trash and the memory card are never touched.
 */
object Cloud {
    /** A file in the cloud. */
    class Stored(val id: String, val sha256: String, val size: Long, val name: String, val path: String, val kind: String, val taken: Long, val savedAt: Long, val thumb: Boolean)

    class Progress(val back: Boolean, val at: Int, val of: Int, val name: String, val percent: Int)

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
        val e = prefs(ctx).edit().putBoolean("cloud_on", s.optBoolean("on"))
            .putInt("cloud_chunk", s.optInt("chunk_bytes", 900_000).coerceIn(1_000, 8_000_000))
        if (s.optBoolean("signed_in")) {
            e.putString("cloud_email", s.getString("email")).putLong("cloud_used", s.optLong("used_bytes"))
                .putLong("cloud_quota", s.optLong("quota_bytes")).putInt("cloud_files", s.optInt("files"))
        } else e.remove("cloud_email").remove("cloud_used").remove("cloud_quota").remove("cloud_files")
        e.apply()
        main.post { listeners.forEach { it(emptySet()) } }
    }

    /** Asks the server. Not on the main thread. */
    fun check(ctx: Context) {
        Backend.ensureConnected(ctx)
        if (Backend.health(ctx).optJSONObject("cloud")?.optBoolean("on") == true) save(ctx, Backend.cloud(ctx, "GET", ""))
        else save(ctx, JSONObject())
    }

    // ----------------------------------------------------------------- list

    private val ID = Regex("[0-9a-f-]{36}")

    /** One page of the files in the cloud, and where the next one starts (null: that was all). */
    fun list(ctx: Context, before: String?): Pair<List<Stored>, String?> {
        val r = Backend.cloud(ctx, "GET", "/files?limit=200" + if (before != null) "&before=$before" else "")
        val a = r.getJSONArray("files")
        val l = (0 until a.length()).map { a.getJSONObject(it) }.filter { ID.matches(it.getString("id")) }.map {
            Stored(it.getString("id"), it.getString("sha256"), it.getLong("size"), it.getString("name"), it.optString("path"), it.optString("kind"), it.optLong("taken_at"), it.optLong("saved_at"), it.optBoolean("thumb"))
        }
        return l to if (r.isNull("next")) null else r.getString("next")
    }

    // ---------------------------------------------------------------- queue

    @Volatile private var waiting: CloudQueue? = null
    private fun queue(ctx: Context): CloudQueue = waiting ?: synchronized(this) { waiting ?: CloudQueue(File(ctx.filesDir, "cloud_queue.txt")).also { waiting = it } }
    private val wanted = ConcurrentLinkedQueue<Stored>()

    fun left(ctx: Context) = queue(ctx).all().size + wanted.size
    fun clear(ctx: Context) { queue(ctx).clear(); wanted.clear(); note = null }

    /** May this file leave the phone? Asked again right before it is sent. */
    private fun mayGo(path: String) = !FileGroups.onCard(path) && Rules.folderKind(path) != Rules.CAMERA && !path.startsWith(Engine.trashRoot.path + "/")

    /** Is there anything here that can go to the cloud? Then the pages show their button. */
    fun offers(ctx: Context, files: List<Stock.Item>) = on(ctx) && files.any { !it.camera && !it.card && mayGo(it.path) }

    /** What the cloud button of one file does; null when it cannot go there. */
    fun button(act: Activity, f: Stock.Item): (() -> Unit)? =
        if (offers(act, listOf(f))) ({ ask(act, listOf(f), { Toast.makeText(act, it, Toast.LENGTH_LONG).show() }) }) else null

    /** Null without a network; true when it costs data. */
    private fun metered(ctx: Context): Boolean? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return if (cm.activeNetwork == null) null else cm.isActiveNetworkMetered
    }

    /** Asks, then sends [files] and deletes each one here once it is safe there. [done] runs when they are on their way. */
    fun ask(act: Activity, files: List<Stock.Item>, say: (String) -> Unit, done: () -> Unit = {}) {
        if (!on(act)) return say("The cloud is not available on the server yet")
        if (email(act) == null) {
            Toast.makeText(act, "Sign in to your cloud first", Toast.LENGTH_LONG).show()
            return act.startActivity(Intent(act, CloudActivity::class.java))
        }
        val can = files.filter { !it.camera && !it.card && mayGo(it.path) }.distinctBy { it.path }
        if (can.isEmpty()) return say(if (files.any { it.camera }) "Camera files are always kept on the phone" else if (files.any { it.card }) "Files on the SD card stay there" else "Nothing to move")
        val size = can.sumOf { it.size }
        val room = maxOf(0, quota(act) - used(act))
        val costs = metered(act) == true
        val msg = StringBuilder("${Ui.size(size)} go to your cloud (${email(act)}) and are kept there encrypted until you delete them. Each file is deleted from this phone once the server has checked that its copy is complete. You can bring files back from the Cloud page.")
        if (size > room) msg.append("\n\nThe cloud has ${Ui.size(room)} free. What does not fit stays on the phone.")
        if (costs) msg.append("\n\nThe phone is on mobile data now, and this uses it.")
        val camera = files.count { it.camera }
        if (camera > 0) msg.append("\n\n${Ui.count(camera, "camera file")} will stay.")
        AlertDialog.Builder(act).setTitle("Move ${Ui.count(can.size, "file")} to the cloud?").setMessage(msg.toString())
            .setPositiveButton("Move to cloud") { _, _ ->
                queue(act).add(can.map { CloudQueue.Entry(it.path, it.kind) })
                goOn(act, costs)
                say("Moving ${Ui.count(can.size, "file")} to the cloud")
                done()
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Copies files back to the phone. They stay in the cloud. */
    fun restore(act: Activity, files: List<Stored>) {
        fun go(data: Boolean) {
            val ids = wanted.mapTo(HashSet()) { it.id }
            wanted.addAll(files.filter { it.id !in ids })
            goOn(act, data)
        }
        if (metered(act) != true) return go(false)
        AlertDialog.Builder(act).setTitle("Use mobile data?").setMessage("The phone is not on Wi-Fi. Bringing back ${Ui.count(files.size, "file")} uses ${Ui.size(files.sumOf { it.size })} of mobile data.")
            .setPositiveButton("Bring back") { _, _ -> go(true) }.setNegativeButton("Cancel", null).show()
    }

    /** Starts the work, or goes on with it. [data]: mobile data may be used too. */
    fun goOn(ctx: Context, data: Boolean = metered(ctx) == true) {
        mobileOk = data
        stopText = null
        note = null
        CloudService.start(ctx)
    }

    // ----------------------------------------------------------------- work

    private val busy = AtomicBoolean(false)
    val running: Boolean get() = busy.get()
    @Volatile var now: Progress? = null
        private set
    /** How the last run ended, when there is something to say. */
    @Volatile var note: String? = null
    @Volatile private var stopText: String? = null
    @Volatile private var mobileOk = false

    /** Told on the main thread when a run ended or the account changed: which files left the phone. */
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
        if (metered(ctx) == true) throw CloudMove.Stopped("Paused, because the phone left the Wi-Fi. Go on uses mobile data")
    }

    private fun refused(e: Backend.ApiException) = CloudMove.Refused(e.code, e.plain, e.offset)

    private class Phone(val ctx: Context, val f: File, val kind: String) : CloudMove.Server {
        private fun <T> api(job: () -> T): T = try { job() } catch (e: Backend.ApiException) { throw refused(e) }

        override fun begin(sha256: String, size: Long): CloudMove.Place = api {
            val root = Environment.getExternalStorageDirectory().path + "/"
            val r = Backend.cloud(ctx, "POST", "/files", JSONObject().put("sha256", sha256).put("size", size).put("name", f.name).put("path", f.path.removePrefix(root)).put("kind", kind).put("taken_at", f.lastModified()))
            CloudMove.Place(r.getString("id"), r.getLong("offset"), r.getBoolean("done"))
        }
        override fun put(id: String, offset: Long, part: ByteArray): Long = api { Backend.cloud(ctx, "PUT", "/files/$id?offset=$offset", bytes = part).getLong("offset") }
        override fun finish(id: String): Pair<String, Long> = api { Backend.cloud(ctx, "POST", "/files/$id/finish").let { it.getString("sha256") to it.getLong("size") } }

        /** A small picture for the list in the cloud. */
        fun picture(id: String) {
            if (!Thumbs.has(f.path)) return
            val b = Thumbs.large(ctx, f.path, -1, 160) ?: return
            for (q in intArrayOf(75, 40)) {
                val out = ByteArrayOutputStream()
                b.compress(Bitmap.CompressFormat.JPEG, q, out)
                if (out.size() < 200_000) { Backend.cloud(ctx, "PUT", "/files/$id/thumb", bytes = out.toByteArray()); return }
            }
        }
    }

    /** Does everything that waits. Not on the main thread; see [begin]. */
    fun run(ctx: Context) {
        val gone = HashSet<String>()
        val q = queue(ctx)
        var n = 0
        var moved = 0
        var movedBytes = 0L
        var back = 0
        var backBytes = 0L
        var failed = 0
        var why: String? = null
        var problem: String? = null
        fun step(isBack: Boolean, name: String, size: Long, have: Long) { now = Progress(isBack, n, n - 1 + left(ctx), name, if (size > 0) (have * 100 / size).toInt() else 0) }
        fun wait(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { guard(ctx); Thread.sleep(250) } }
        try {
            Backend.ensureConnected(ctx)
            while (true) {
                val b = wanted.peek()
                val e = if (b != null) null else q.first()
                if (b == null && e == null) break
                n++
                val f = File(e?.path ?: "")
                fun over() { if (b != null) wanted.remove(b) else q.done(f.path) }
                try {
                    guard(ctx)
                    if (b != null) {
                        step(true, b.name, b.size, 0)
                        bring(ctx, b, { step(true, b.name, b.size, it) }, ::wait)
                        back++
                        backBytes += b.size
                    } else if (mayGo(f.path)) {
                        val size = f.length()
                        step(false, f.name, size, 0)
                        val phone = Phone(ctx, f, e!!.kind)
                        val end = CloudMove.move(
                            f, phone, prefs(ctx).getInt("cloud_chunk", 900_000), { it.delete() },
                            progress = { step(false, f.name, size, it) }, stored = phone::picture, check = { guard(ctx) }, wait = ::wait,
                        )
                        if (end == CloudMove.End.MOVED) {
                            moved++
                            movedBytes += size
                            gone.add(f.path)
                            MediaScannerConnection.scanFile(ctx, arrayOf(f.path), null, null)
                        } else if (end != CloudMove.End.GONE) {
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
        CleanLog.add("CLOUD: $moved moved, $back brought back, failed=$failed" + if (why != null) ", $why" else "")
        try {
            if (moved > 0) ServerSync.report(ctx, "cloud", moved, movedBytes, failed)
            if (back > 0) ServerSync.report(ctx, "restore", back, backBytes, what = "From the cloud")
            if (moved > 0) save(ctx, Backend.cloud(ctx, "GET", ""))
        } catch (_: Exception) {}
        val files = left(ctx)
        note = listOfNotNull(
            if (moved > 0) "${Ui.count(moved, "file")} moved to the cloud, ${Ui.size(movedBytes)} freed on this phone." else null,
            if (back > 0) "${Ui.count(back, "file")} brought back. ${if (back == 1) "It is" else "They are"} still in the cloud too." else null,
            if (failed > 0) "${Ui.count(failed, "file")} could not be moved: ${problem?.trimEnd('.')}." else null,
            if (why != null) why.trimEnd('.') + (if (files > 0) ". ${Ui.count(files, "file")} waiting." else ".") else null,
        ).joinToString(" ").ifEmpty { null }
        now = null
        ended = why != null
        busy.set(false)
        main.post { listeners.forEach { it(gone) } }
    }

    @Volatile private var ended = false
    /** Were files added in the very last moment, when the run was over but still counted as running? */
    fun again(ctx: Context) = !ended && stopText == null && left(ctx) > 0

    private fun bring(ctx: Context, c: Stored, progress: (Long) -> Unit, wait: (Long) -> Unit) {
        val root = Environment.getExternalStorageDirectory()
        var to = CloudMove.target(root, c.path, c.name)
        val stop = { guard(ctx) }
        if (to.isFile && to.length() == c.size && CloudMove.sha256(to, stop) == c.sha256) return // it is here already
        if (to.parentFile?.let { it.isDirectory || it.mkdirs() } != true) {
            to = CloudMove.target(root, "", c.name)
            if (to.parentFile?.let { it.isDirectory || it.mkdirs() } != true) throw CloudMove.Unreadable("Swift may not write files. Allow All files access in Settings")
        }
        if (root.usableSpace < c.size + 50_000_000) throw CloudMove.Unreadable("The phone does not have enough free space")
        val part = File(to.parentFile, ".swift-${c.id}.part")
        CloudMove.fetch(part, c.size, c.sha256, { from -> try { Backend.cloudOpen(ctx, "/files/${c.id}", from) } catch (e: Backend.ApiException) { throw refused(e) } }, progress, stop, wait)
        to = Engine.freeName(to)
        if (!part.renameTo(to)) { part.delete(); throw CloudMove.Unreadable("The file could not be saved on the phone") }
        if (c.taken > 0) to.setLastModified(c.taken)
        // Brought back on purpose: the automatic clean leaves it alone.
        LabelStore.get(ctx).keep(c.sha256)
        Rules.keepFiles(ctx, listOf(to.path))
        MediaScannerConnection.scanFile(ctx, arrayOf(to.path), null, null)
    }

    // --------------------------------------------------------------- button

    /** "Move to cloud" for the pages with ticks: shown while [picked] gives files that can go. */
    class Button(private val act: Activity, private val picked: () -> List<Stock.Item>, private val after: () -> Unit) : FrameLayout(act) {
        private val kit = Kit(act)
        private val b = kit.button("Move to cloud") { ask(act, picked(), { Toast.makeText(act, it, Toast.LENGTH_LONG).show() }) }
        private val told = { gone: Set<String> -> if (gone.isNotEmpty() && !act.isDestroyed) after() }

        init {
            setBackgroundColor(Ui.CARD)
            setPadding(kit.dp(10), kit.dp(8), kit.dp(10), 0)
            addView(b, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            visibility = View.GONE
        }

        fun update() {
            val l = if (on(act)) picked() else emptyList()
            visibility = if (offers(act, l)) View.VISIBLE else View.GONE
            b.text = "Move ${kit.fmt(l.size)} to cloud"
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); listeners.add(told) }
        override fun onDetachedFromWindow() { listeners.remove(told); super.onDetachedFromWindow() }
    }
}
