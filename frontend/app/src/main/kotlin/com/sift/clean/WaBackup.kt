package com.sift.clean

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.Environment
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Names from the user's own WhatsApp backup. WhatsApp saves its chats on the phone every night;
 * with "End-to-end encrypted backup" and a 64-digit key, that file can be opened with the key.
 *
 * Everything happens on the phone. The backup is opened into the app's private folder, read for
 * file path, chat and sender only (never message text), and the opened copy is deleted at once.
 * The key is stored encrypted by the Android Keystore; it is never logged, shown again or sent.
 */
object WaBackup {

    class Result(val ok: Boolean, val named: Int, val text: String)

    /** One WhatsApp on the phone (WhatsApp or WhatsApp Business). */
    private class Source(val name: String, val base: File) {
        /** The newest full chat backup that is end-to-end encrypted. */
        fun chats(): File? = File(base, "Databases").listFiles { f -> f.isFile && CHATS.matches(f.name) }?.maxByOrNull { it.lastModified() }
        fun contacts(): File? = File(base, "Backups/wa.db.crypt15").takeIf { it.isFile }
        val id: String get() = "done2_" + base.path.hashCode()
    }

    private val CHATS = Regex("""msgstore(-\d{4}-\d{2}-\d{2}\.\d+)?\.db\.crypt15""")
    private const val ALIAS = "sift_wa_backup"
    private const val JOB = 41
    /** Kept free on the phone while the backup is open. */
    private const val SPARE = 300L * 1024 * 1024

    private val busy = AtomicBoolean(false)
    val running: Boolean get() = busy.get()

    /** What is happening now, for the screen. */
    @Volatile var progress: String = ""
        private set

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wa_backup", Context.MODE_PRIVATE)

    /** The last result in words, or null before the first one. */
    fun lastText(ctx: Context): String? = prefs(ctx).getString("last", null)

    private fun sources(): List<Source> {
        val s = Environment.getExternalStorageDirectory()
        return listOf(
            Source("WhatsApp", File(s, "Android/media/com.whatsapp/WhatsApp")),
            Source("WhatsApp", File(s, "WhatsApp")),
            Source("WhatsApp Business", File(s, "Android/media/com.whatsapp.w4b/WhatsApp Business")),
            Source("WhatsApp Business", File(s, "WhatsApp Business")),
        ).filter { it.base.isDirectory }
    }

    // ---------------------------------------------------------------- key

    fun hasKey(ctx: Context): Boolean = prefs(ctx).contains("key")

    private fun keystoreKey(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private fun saveKey(ctx: Context, root: ByteArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keystoreKey(true)) }
        val sealed = c.doFinal(root)
        prefs(ctx).edit().clear()
            .putString("key", Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP))
            .apply()
    }

    private fun loadKey(ctx: Context): ByteArray? = try {
        val (iv, sealed) = prefs(ctx).getString("key", null)!!.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, keystoreKey(false)!!, GCMParameterSpec(128, iv))
            doFinal(sealed)
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Checks the typed key against the backup on the phone and keeps it when it opens it.
     * Returns null when saved, else what is wrong. Outside the main thread.
     */
    fun trySaveKey(ctx: Context, typed: String): String? {
        val root = WaCrypt.parseKey(typed)
            ?: return "The key has 64 characters, only 0-9 and a-f. You entered ${typed.count { !it.isWhitespace() && it != '-' }}."
        try {
            val files = sources().mapNotNull { it.chats() }
            if (files.isEmpty()) return NO_BACKUP
            if (files.none { WaCrypt.fits(it, root) }) {
                return "This key does not open the backup on this phone. Check the key. If you just turned on the encrypted backup, " +
                    "tap Back up in WhatsApp first and wait until it finishes."
            }
            saveKey(ctx, root)
            schedule(ctx)
            CleanLog.add("WHATSAPP BACKUP: key saved")
            return null
        } catch (e: Exception) {
            CleanLog.add("WHATSAPP BACKUP: could not save the key (${e.javaClass.simpleName})")
            return "This phone could not store the key safely, so it was not saved."
        } finally {
            root.fill(0)
        }
    }

    fun forgetKey(ctx: Context) {
        prefs(ctx).edit().clear().apply()
        try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) } catch (_: Exception) {}
        ctx.getSystemService(JobScheduler::class.java).cancel(JOB)
        CleanLog.add("WHATSAPP BACKUP: key removed")
    }

    // ---------------------------------------------------------------- run

    private fun allowed() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    /** Reads the backup when WhatsApp has saved a newer one since the last time; null when there is nothing to do. */
    fun runIfNew(ctx: Context, stop: () -> Boolean = { false }): Result? = if (hasKey(ctx)) run(ctx, false, stop) else null

    /** Reads every backup the key opens. [force]: also one that was read before. Outside the main thread. */
    fun run(ctx: Context, force: Boolean, stop: () -> Boolean = { false }): Result? {
        if (!allowed()) return if (force) Result(false, 0, "Sift needs 'All files access' (Settings tab) to find the backup.") else null
        if (!busy.compareAndSet(false, true)) return null
        val dir = File(ctx.noBackupFilesDir, "wa-open")
        try {
            // Left behind only if Android closed the app in the middle of the last run.
            dir.deleteRecursively()
            val todo = sources().mapNotNull { s -> s.chats()?.let { s to it } }.filter { (s, f) ->
                // A file changed in the last 2 minutes may still be being written.
                force || (f.lastModified() != prefs(ctx).getLong(s.id, 0) && System.currentTimeMillis() - f.lastModified() > 120_000)
            }
            if (todo.isEmpty()) return if (force) finish(ctx, Result(false, 0, NO_BACKUP)) else null
            progress = "Opening the backup…"
            val root = loadKey(ctx) ?: return finish(ctx, Result(false, 0, "The saved key can no longer be read. Remove it and enter it again."))
            dir.mkdirs()
            var named = 0
            val lines = ArrayList<String>()
            var ok = false
            for ((s, f) in todo) {
                val stamp = f.lastModified()
                try {
                    val (n, chats) = read(ctx, s, f, root, dir, stop)
                    named += n
                    ok = true
                    lines.add("${s.name}: ${Ui.count(n, "file")} named, from ${Ui.count(chats, "chat")}")
                } catch (e: WaCrypt.Stopped) {
                    CleanLog.add("WHATSAPP BACKUP: stopped, will try again later")
                    return null
                } catch (e: Exception) {
                    val why = if (e is IOException) e.message else "this WhatsApp version stores its chats in a way Sift does not know (${e.javaClass.simpleName})"
                    lines.add("${s.name}: could not read the backup: $why")
                    CleanLog.add("WHATSAPP BACKUP: ${s.name} failed: ${e.javaClass.simpleName}")
                }
                // Also after a failure: the same file would only fail again. "Read now" still tries it.
                prefs(ctx).edit().putLong(s.id, stamp).apply()
            }
            root.fill(0)
            return finish(ctx, Result(ok, named, lines.joinToString("\n")))
        } finally {
            dir.deleteRecursively()
            progress = ""
            busy.set(false)
        }
    }

    private fun finish(ctx: Context, r: Result): Result {
        val day = java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.US).format(java.util.Date())
        prefs(ctx).edit().putString("last", "$day\n${r.text}").apply()
        CleanLog.add("WHATSAPP BACKUP: ok=${r.ok} named=${r.named}")
        return r
    }

    /** Opens one backup and links its files; returns files named and chats seen. */
    private fun read(ctx: Context, s: Source, backup: File, root: ByteArray, dir: File, stop: () -> Boolean): Pair<Int, Int> {
        val contacts = HashMap<String, String>()
        s.contacts()?.let { f ->
            // Without the contacts file the names are numbers; still better than nothing.
            try {
                opened(f, root, File(dir, "contacts.db"), stop) { db ->
                    if (columns(db, "wa_vnames").containsAll(listOf("jid", "verified_name"))) {
                        db.rawQuery(WaRows.BUSINESS_SQL, null).use { c -> while (c.moveToNext()) contacts[c.getString(0)] = c.getString(1) }
                    }
                    val business = contacts.size
                    var rows = 0
                    WaRows.contactsSql(columns(db, "wa_contacts"))?.let { sql ->
                        db.rawQuery(sql, null).use { c -> while (c.moveToNext()) { rows++; c.getString(1)?.let { contacts[c.getString(0)] = it } } }
                    }
                    CleanLog.add("WHATSAPP BACKUP: contacts=$rows, with a name=${contacts.size} (business=$business)")
                }
            } catch (e: WaCrypt.Stopped) {
                throw e
            } catch (e: Exception) {
                CleanLog.add("WHATSAPP BACKUP: contact names not readable (${e.javaClass.simpleName})")
            }
        }
        val media = WhatsApp.allMedia().filter { it.first.path.startsWith(s.base.path + "/") }.associateBy { it.first.path }
        val byName = media.keys.groupBy { it.substringAfterLast('/').lowercase() }
        val store = LabelStore.get(ctx)
        val before = store.waFiles()
        val links = LinkedHashMap<String, WhatsApp.WaFile>()
        progress = "Opening the backup…"
        opened(backup, root, File(dir, "chats.db"), stop) { db ->
            progress = "Reading who sent each file…"
            val lids = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'jid_map'", null).use { it.moveToFirst() }
            db.rawQuery(WaRows.mediaSql(lids), null).use { c ->
                while (c.moveToNext()) {
                    if (stop()) throw WaCrypt.Stopped()
                    val path = WaRows.locate(c.getString(0), s.base.path, media.keys, byName) ?: continue
                    if (path in links) continue
                    val w = WaRows.who(c.getInt(1) == 1, c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getString(6), contacts) ?: continue
                    if (!w.sure && path in before) continue // a name from a notification beats a bare number
                    val (f, kind, sent) = media.getValue(path)
                    links[path] = WhatsApp.WaFile(path, 0, f.lastModified(), kind, sent, w.chat, w.isGroup, w.sender)
                }
            }
        }
        store.putWaFiles(links.values)
        return links.size to links.values.map { it.chat }.distinct().size
    }

    private fun columns(db: SQLiteDatabase, table: String): Set<String> =
        db.rawQuery("SELECT name FROM pragma_table_info(?)", arrayOf(table)).use { c -> HashSet<String>().apply { while (c.moveToNext()) add(c.getString(0)) } }

    /** Opens [f] into [to], hands the database to [use], and always deletes the opened copy. */
    private fun opened(f: File, root: ByteArray, to: File, stop: () -> Boolean, use: (SQLiteDatabase) -> Unit) {
        try {
            WaCrypt.open(f, root, to, room = (to.parentFile!!.usableSpace - SPARE).coerceAtLeast(0), stop = stop)
            // Read-write only because a database in WAL mode needs it; this is our own copy.
            SQLiteDatabase.openDatabase(
                to.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ) { /* damaged: the query fails; do not let Android repair or replace it */ }.use(use)
        } finally {
            SQLiteDatabase.deleteDatabase(to)
        }
    }

    // ---------------------------------------------------------------- job

    /** A quick check every 6 hours; the backup itself is read only when it is a new one. */
    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB) != null) return
        js.schedule(
            JobInfo.Builder(JOB, ComponentName(ctx, WaBackupJob::class.java))
                .setPeriodic(6L * 3600 * 1000)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .setPersisted(true)
                .build(),
        )
    }

    const val NO_BACKUP = "There is no end-to-end encrypted WhatsApp backup on this phone yet. In WhatsApp: Settings › Chats › Chat backup › " +
        "End-to-end encrypted backup › Turn on, choose the 64-digit key, then tap Back up and wait until it finishes."
}

/** Reads a new WhatsApp backup in the background, once WhatsApp has saved one. */
class WaBackupJob : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        CleanLog.init(this)
        Thread {
            try {
                WaBackup.runIfNew(this) { stopped }
            } catch (e: Exception) {
                CleanLog.add("WHATSAPP BACKUP: ${e.javaClass.simpleName}")
            }
            if (!stopped) jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }
}
