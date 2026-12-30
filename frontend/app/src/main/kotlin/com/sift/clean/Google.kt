package com.sift.clean

import android.accounts.Account
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * The user's Google account in Swift. Google Play services asks which account and what Swift may do, and
 * gives this phone a key that works for an hour. The key, the names of files and the mails stay on this
 * phone: nothing of it goes to the Swift server, and none of it is written down.
 */
object Google {
    enum class Part(val title: String, val icon: Int, val color: Int, val unit: String, val access: String) {
        FILES("Large files in Drive", R.drawable.ic_drive, 0xFF4F7D69.toInt(), "file", GoogleApi.DRIVE_ACCESS),
        MAILS("Mails with large files", R.drawable.ic_mail, 0xFFA44B4B.toInt(), "mail", GoogleApi.MAIL_ACCESS),
        PROMOS("Old promotions", R.drawable.ic_mail, 0xFFB48E4B.toInt(), "mail", GoogleApi.MAIL_ACCESS),
        TRASH("Trash of Drive", R.drawable.ic_trash, 0xFF9D5B52.toInt(), "file", GoogleApi.DRIVE_ACCESS),
    }

    /** What was found for one part. [ids]: all of them, also those that are not read yet; [more]: Google has even more. */
    class Found(val items: List<GoogleApi.Item>, val ids: List<String>, val more: Boolean) {
        val bytes: Long get() = items.sumOf { it.bytes }
        fun without(gone: Set<String>) = Found(items.filter { it.id !in gone }, ids.filter { it !in gone }, more)
    }

    /** The access was taken back at Google, or needs a new yes. */
    class Ended : Exception()

    private val ui = Handler(Looper.getMainLooper())
    /** Called on the main thread after every change. */
    val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile var space: GoogleApi.Space? = null
        private set
    private val found = ConcurrentHashMap<Part, Found>()
    fun found(p: Part): Found? = found[p]
    /** Trashed here: an answer that was on its way meanwhile must not bring them back into a list. */
    private val trashed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The same for what left the trash of Drive: restored, or deleted for good. */
    private val left: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private fun hidden(p: Part) = if (p == Part.TRASH) left else trashed
    @Volatile var loading = false
        private set
    /** What went wrong, for the screen. */
    @Volatile var problem: String? = null
        private set
    /** Google wants a new yes from the user. */
    @Volatile var ended = false
        private set
    private var loadedAt = 0L
    /** Grows with every connection, so an answer for an old one is thrown away. */
    @Volatile private var turn = 0
    @Volatile private var key: String? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("google", Context.MODE_PRIVATE)
    private fun granted(ctx: Context): Set<String> = prefs(ctx).getStringSet("access", null).orEmpty()
    fun isOn(ctx: Context) = granted(ctx).isNotEmpty()
    /**
     * May Swift ask for the access to clean? Not in the version for Google Play until Google has checked the app: its rules
     * keep that access out of a public app before, and only 100 people in all can give it, counted for good.
     */
    val cleans: Boolean get() = BuildConfig.GOOGLE_CLEANING
    fun email(ctx: Context): String? = prefs(ctx).getString("email", null)
    /** The user may have allowed only to see the storage, only Drive or only Gmail. */
    fun can(ctx: Context, access: String) = access in granted(ctx)
    private fun tell() { ui.post { listeners.forEach { it() } } }

    // -------------------------------------------------------------- sign-in

    private fun request(access: Collection<String>, email: String?) = AuthorizationRequest.builder().setRequestedScopes(access.map { Scope(it) })
        .apply { if (email != null) setAccount(Account(email, "com.google")) }.build()

    /**
     * Opens Google's own page: which account, and what Swift may do. Without [more] it asks only for the light access that
     * shows how full the account is, which Google gives to apps it has not checked too. What was allowed before stays.
     */
    fun connect(act: Activity, more: List<String>, say: (String) -> Unit) {
        val client = Identity.getAuthorizationClient(act)
        val want = granted(act) + more
        client.authorize(request(if (want.any { it in GoogleApi.SPACE_ACCESS }) want else want + GoogleApi.FILE_ACCESS, email(act)))
            .addOnSuccessListener(act) { r ->
                val page = r.pendingIntent
                if (!r.hasResolution() || page == null) return@addOnSuccessListener connected(act, r, say)
                try {
                    @Suppress("DEPRECATION")
                    act.startIntentSenderForResult(page.intentSender, MainActivity.GOOGLE, null, 0, 0, 0)
                } catch (e: Exception) { failed(e, say) }
            }
            .addOnFailureListener(act) { failed(it, say) }
    }

    /** Google does not say why its page was closed: by the user, or because it let the account in no further. */
    private const val LEFT = "Not connected: Google's page was closed before the last step"

    /** The user has answered on Google's page. */
    fun answered(act: Activity, data: Intent?, say: (String) -> Unit) {
        if (data == null) return say(LEFT) // Back was pressed
        try {
            connected(act, Identity.getAuthorizationClient(act).getAuthorizationResultFromIntent(data), say)
        } catch (e: ApiException) { failed(e, say) }
    }

    private fun connected(act: Activity, r: AuthorizationResult, say: (String) -> Unit) {
        val ok = r.grantedScopes.filterTo(HashSet()) { it in GoogleApi.SPACE_ACCESS || it == GoogleApi.MAIL_ACCESS }
        if (r.accessToken == null || ok.isEmpty()) return say("Not connected: nothing was allowed at Google")
        prefs(act).edit().putStringSet("access", ok).apply()
        CleanLog.add("GOOGLE: connected, space=${ok.any { it in GoogleApi.SPACE_ACCESS }} drive=${GoogleApi.DRIVE_ACCESS in ok} mail=${GoogleApi.MAIL_ACCESS in ok}")
        forget()
        key = r.accessToken
        load(act.applicationContext, now = true)
    }

    private fun failed(e: Exception, say: (String) -> Unit) {
        val code = (e as? ApiException)?.statusCode
        CleanLog.add("GOOGLE: not connected, ${e.javaClass.simpleName} $code")
        say(
            when {
                code == CommonStatusCodes.DEVELOPER_ERROR || e.message.orEmpty().contains("console", ignoreCase = true) -> "Swift is not registered at Google yet, so it cannot connect"
                code == CommonStatusCodes.CANCELED -> LEFT
                code == CommonStatusCodes.NETWORK_ERROR -> "No connection to Google. Try again"
                else -> "Google did not connect. Is Google Play services up to date?"
            },
        )
    }

    /** Ends the access at Google too, so the key is worth nothing any more. */
    fun disconnect(ctx: Context, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        val access = granted(app).map { Scope(it) }
        val email = email(app)
        prefs(app).edit().clear().apply()
        forget()
        CleanLog.add("GOOGLE: disconnected")
        tell()
        if (email == null) return done(false)
        Identity.getAuthorizationClient(app).revokeAccess(RevokeAccessRequest.builder().setAccount(Account(email, "com.google")).setScopes(access).build())
            .addOnCompleteListener { done(it.isSuccessful) }
    }

    private fun forget() {
        turn++
        key = null
        space = null
        found.clear()
        trashed.clear()
        left.clear()
        problem = null
        ended = false
        loading = false
        loadedAt = 0
    }

    /** The key for the next request. Not on the main thread. */
    @Synchronized
    private fun key(ctx: Context): String {
        key?.let { return it }
        val r = try {
            Tasks.await(Identity.getAuthorizationClient(ctx).authorize(request(granted(ctx), email(ctx))), 30, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw if ((e.cause as? ApiException)?.statusCode == CommonStatusCodes.NETWORK_ERROR) IOException("offline") else e.cause ?: e
        }
        if (r.hasResolution()) throw Ended()
        return (r.accessToken ?: throw Ended()).also { key = it }
    }

    /** Google does not take [old] any more. */
    @Synchronized
    private fun drop(ctx: Context, old: String) {
        if (key != old) return // another request has a new one already
        key = null
        try { Tasks.await(Identity.getAuthorizationClient(ctx).clearToken(ClearTokenRequest.builder().setToken(old).build()), 10, TimeUnit.SECONDS) } catch (_: Exception) {}
    }

    private fun api(ctx: Context) = GoogleApi(object : GoogleApi.Net {
        override fun send(method: String, url: String, body: String?): String {
            val k = key(ctx)
            return try { http(method, url, body, k) } catch (e: GoogleApi.Problem) {
                if (e.code != 401) throw e
                drop(ctx, k)
                try { http(method, url, body, key(ctx)) } catch (e: GoogleApi.Problem) { throw if (e.code == 401) Ended() else e }
            }
        }
    })

    private fun http(method: String, url: String, body: String?, key: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Accept", "application/json")
            if (body != null || method == "POST") {
                val b = body.orEmpty().toByteArray()
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(b.size)
                c.outputStream.use { it.write(b) }
            }
            if (c.responseCode !in 200..299) throw GoogleApi.problem(c.responseCode, c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty())
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    /** The reason in plain words. */
    fun plain(e: Throwable): String = when {
        e is Ended -> "Google ended the connection. Connect again"
        e is GoogleApi.Problem && (e.reason.contains("accessNotConfigured") || e.reason.contains("SERVICE_DISABLED")) -> "Google has not switched this on for Swift yet"
        e is GoogleApi.Problem && (e.reason.contains("nsufficient") || e.reason.contains("INSUFFICIENT")) -> "Swift may not do that. Disconnect, connect again and tick every box"
        e is GoogleApi.Problem && (e.code == 429 || e.reason.contains("ateLimitExceeded")) -> "Google is busy. Try again in a minute"
        e is GoogleApi.Problem && e.reason == "notInTrash" -> "It is not in the Trash any more, so it was not deleted"
        e is GoogleApi.Problem -> "Google answered with an error (${e.code})"
        e is IOException || e is java.util.concurrent.TimeoutException -> "No connection to Google. Try again"
        else -> "That did not work: ${e.message ?: e.javaClass.simpleName}"
    }

    // ----------------------------------------------------------------- read

    /** Reads everything again; without [now] only when the last time is some minutes ago. */
    fun load(ctx: Context, now: Boolean = false) {
        val app = ctx.applicationContext
        if (!isOn(app) || loading || !now && (ended || System.currentTimeMillis() - loadedAt < 5 * 60_000L)) return
        loading = true
        problem = null
        val my = turn
        tell()
        Thread {
            val api = api(app)
            var trouble: Throwable? = null
            fun step(vararg access: String, job: () -> Unit) {
                if (my != turn || trouble is Ended || access.none { can(app, it) }) return
                try { job() } catch (e: Exception) {
                    CleanLog.add("GOOGLE: ${e.javaClass.simpleName} ${(e as? GoogleApi.Problem)?.message.orEmpty()}")
                    if (trouble == null || e is Ended) trouble = e
                }
            }
            fun keep(p: Part, f: Found) { if (my == turn) { found[p] = f.without(hidden(p)); tell() } }
            fun mails(p: Part, search: String, first: Int) {
                val (ids, more) = api.mails(search)
                var items = emptyList<GoogleApi.Item>()
                // Some at a time, so the page fills while it reads.
                for (part in ids.take(first).chunked(STEP)) { if (my != turn) return; items = items + api.read(part); keep(p, Found(items, ids, more)) }
                if (ids.isEmpty()) keep(p, Found(items, ids, more))
            }
            step(*GoogleApi.SPACE_ACCESS.toTypedArray()) { val s = api.space(); if (my == turn) { space = s; remember(app, s.email); tell() } }
            if (space == null) step(GoogleApi.MAIL_ACCESS) { val a = api.address(); if (my == turn) remember(app, a) }
            step(GoogleApi.DRIVE_ACCESS) { val l = api.files(); keep(Part.FILES, Found(l, l.map { it.id }, false)) }
            step(GoogleApi.DRIVE_ACCESS) { val l = api.trashed(); keep(Part.TRASH, Found(l, l.map { it.id }, false)); if (my == turn) { count(); tell() } }
            step(GoogleApi.MAIL_ACCESS) { mails(Part.MAILS, GoogleApi.LARGE_MAILS, 5 * STEP) }
            step(GoogleApi.MAIL_ACCESS) { mails(Part.PROMOS, GoogleApi.PROMOS, STEP) }
            ui.post {
                if (my != turn) return@post
                loading = false
                loadedAt = System.currentTimeMillis() // after a failure too: then the page has a button to try again
                ended = trouble is Ended
                problem = trouble?.let { plain(it) }
                tell()
            }
        }.start()
    }

    private fun remember(ctx: Context, email: String) { if (email.isNotEmpty()) prefs(ctx).edit().putString("email", email).apply() }

    /** Reads the next mails of a part. Not on the main thread. */
    fun readMore(ctx: Context, p: Part) {
        val f = found[p] ?: return
        val my = turn
        val known = f.items.mapTo(HashSet()) { it.id }
        val next = f.ids.filter { it !in known }.take(STEP)
        val new = api(ctx.applicationContext).read(next)
        // Mails that are gone meanwhile are not in the answer: they leave the list.
        val gone = next.toSet() - new.mapTo(HashSet()) { it.id }
        if (my == turn) found[p]?.let { now -> found[p] = Found(now.items + new, now.ids.filter { it !in gone }, now.more).without(hidden(p)) }
        tell()
    }

    // ---------------------------------------------------------------- clean

    /** Moves files or mails to Google's own trash ([on]) or out of it. Not on the main thread. */
    fun trash(ctx: Context, p: Part, ids: Collection<String>, on: Boolean): GoogleApi.Moved {
        val api = api(ctx.applicationContext)
        val r = if (p.access == GoogleApi.DRIVE_ACCESS) api.trashFiles(ids, on) else api.trashMails(ids, on)
        if (on) { trashed.addAll(r.ids); left.removeAll(r.ids) } else { trashed.removeAll(r.ids); left.addAll(r.ids) }
        CleanLog.add("GOOGLE: ${if (on) "to the trash" else "back"}: ${r.ids.size} ${p.unit}s, failed=${r.failed}")
        return r
    }

    /** Deletes files in the trash of Drive for good. Not on the main thread. */
    fun deleteForever(ctx: Context, ids: Collection<String>): GoogleApi.Moved {
        val r = api(ctx.applicationContext).deleteFiles(ids)
        left.addAll(r.ids)
        CleanLog.add("GOOGLE: deleted for good: ${r.ids.size} files, failed=${r.failed}")
        return r
    }

    /** The lists and the storage after [ids] of [p] went to the trash. */
    fun gone(p: Part, ids: Set<String>) {
        val items = found[p]?.items.orEmpty().filter { it.id in ids }
        for (q in Part.entries) if (q.access == p.access && q != Part.TRASH) found[q]?.let { found[q] = it.without(ids) }
        if (p == Part.FILES) {
            add(Part.TRASH, items)
            val bytes = items.sumOf { it.bytes }
            space?.let { s -> space = GoogleApi.Space(s.email, s.limit, s.used, maxOf(0L, s.drive - bytes), s.trash + bytes) }
        }
        tell()
    }

    /** The lists and the storage after [ids] left the trash of Drive: [back] in Drive, or deleted for good. */
    fun leftTrash(ids: Set<String>, back: Boolean) {
        val items = found[Part.TRASH]?.items.orEmpty().filter { it.id in ids }
        val bytes = items.sumOf { it.bytes }
        found[Part.TRASH]?.let { found[Part.TRASH] = it.without(ids) }
        if (back) add(Part.FILES, items.filter { it.bytes >= GoogleApi.MIN_FILE && it.type != GoogleApi.FOLDER_TYPE })
        space?.let { s -> space = GoogleApi.Space(s.email, s.limit, if (back) s.used else maxOf(0L, s.used - bytes), if (back) s.drive + bytes else s.drive, maxOf(0L, s.trash - bytes)) }
        tell()
    }

    private fun add(p: Part, items: List<GoogleApi.Item>) {
        val f = found[p] ?: return // not read yet: it will be in the answer
        val new = items.filter { it.id !in f.ids }
        found[p] = Found((f.items + new).sortedByDescending { it.bytes }, f.ids + new.map { it.id }, f.more)
    }

    /** Google counts the trash late: right after a delete its number can still be 0. The list of files is right at once. */
    private fun count() {
        val s = space ?: return
        val bytes = found[Part.TRASH]?.bytes ?: return
        space = GoogleApi.Space(s.email, s.limit, s.used, maxOf(0L, s.drive + s.trash - bytes), bytes)
    }

    /** Everything as it is now, to go back to with Undo. */
    fun snapshot(): () -> Unit {
        val s = space
        val f = HashMap(found)
        val my = turn
        return { if (my == turn) { space = s; for ((p, l) in f) found[p] = l.without(hidden(p)); tell() } }
    }

    /** Empties the trash of Drive for good. Not on the main thread. */
    fun emptyTrash(ctx: Context) {
        api(ctx.applicationContext).emptyTrash()
        // Google clears it in the background, so for a while its answers can still have these files.
        found[Part.TRASH]?.let { left.addAll(it.ids) }
        found[Part.TRASH] = Found(emptyList(), emptyList(), false)
        CleanLog.add("GOOGLE: trash of Drive emptied")
        space?.let { s -> space = GoogleApi.Space(s.email, s.limit, maxOf(0L, s.used - s.trash), s.drive, 0L) }
        tell()
    }

    /** So many mails are read at a time. */
    private const val STEP = 40
}
