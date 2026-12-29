package com.sift.clean

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * What Swift asks Google Drive and Gmail, and what their answers mean. [net] sends one request with
 * the user's own access. No Android classes, so it can be tested on a PC.
 */
class GoogleApi(private val net: Net, private val pause: (Long) -> Unit = { Thread.sleep(it) }) {
    interface Net {
        /** The answer to one request; [body] is JSON. Throws [Problem] for any answer that is not 2xx. */
        fun send(method: String, url: String, body: String?): String
    }

    /** Google said no. [reason] is its own short word for it. */
    class Problem(val code: Int, val reason: String) : Exception("$code $reason")

    /** What fills the account, in bytes. [limit] 0 = unlimited. */
    class Space(val email: String, val limit: Long, val used: Long, /** Without its trash. */ val drive: Long, val trash: Long) {
        /** Gmail and Google Photos: Google gives them only together. */
        val rest: Long get() = maxOf(0L, used - drive - trash)
    }

    /** One file of Drive or one mail. */
    class Item(
        val id: String, val name: String, /** The sender of a mail. */ val from: String, val bytes: Long, val at: Long,
        val type: String, /** The page that shows it. */ val link: String?, val shared: Boolean, /** It may be moved to the trash; for what is there already: out of it. */ val canTrash: Boolean, /** The first words of a mail. */ val words: String,
    )

    /** [failed]: how many Google did not move. */
    class Moved(val ids: Set<String>, val failed: Int)

    // ---------------------------------------------------------------- Drive

    fun space(): Space {
        val r = get("$DRIVE/about?fields=" + enc("user(emailAddress),storageQuota(limit,usage,usageInDrive,usageInDriveTrash)"))
        val q = r.optJSONObject("storageQuota") ?: JSONObject()
        val trash = q.num("usageInDriveTrash")
        return Space(r.optJSONObject("user")?.optString("emailAddress").orEmpty(), q.num("limit"), q.num("usage"), maxOf(0L, q.num("usageInDrive") - trash), trash)
    }

    /** The user's own files, the largest first. Files of other people take no space of this account. */
    fun files(min: Long = MIN_FILE, most: Int = 1000): List<Item> {
        val out = ArrayList<Item>()
        var next = ""
        do {
            val r = get(
                "$DRIVE/files?q=" + enc("trashed = false and 'me' in owners and mimeType != 'application/vnd.google-apps.folder'") +
                    "&orderBy=" + enc("quotaBytesUsed desc") + "&pageSize=200&fields=" +
                    enc("nextPageToken,files(id,name,quotaBytesUsed,mimeType,modifiedTime,webViewLink,shared,capabilities(canTrash))") +
                    if (next.isEmpty()) "" else "&pageToken=" + enc(next),
            )
            val l = r.list("files").map { item(it, it.num("quotaBytesUsed"), "canTrash") }
            val big = l.takeWhile { it.bytes >= min }
            out.addAll(big)
            next = if (big.size < l.size) "" else r.optString("nextPageToken")
        } while (next.isNotEmpty() && out.size < most)
        return out.distinctBy { it.id }
    }

    /**
     * What lies in the trash of Drive, as Drive itself shows it, the largest first. A folder there counts with all that is
     * in it; its files are not listed one by one, because they come back only together with it.
     */
    fun trashed(most: Int = 5000): List<Item> {
        val all = LinkedHashMap<String, JSONObject>()
        var next = ""
        do {
            val r = get(
                "$DRIVE/files?q=" + enc("trashed = true and 'me' in owners") + "&orderBy=" + enc("quotaBytesUsed desc") + "&pageSize=1000&fields=" +
                    enc("nextPageToken,files(id,name,quotaBytesUsed,mimeType,modifiedTime,webViewLink,shared,parents,explicitlyTrashed,capabilities(canUntrash,canDelete))") +
                    if (next.isEmpty()) "" else "&pageToken=" + enc(next),
            )
            r.list("files").forEach { all.putIfAbsent(it.getString("id"), it) }
            next = r.optString("nextPageToken")
        } while (next.isNotEmpty() && all.size < most)
        // The thing in the trash that this file belongs to: itself, or the folder above it that was put there.
        fun top(f: JSONObject): String {
            var at = f
            val seen = HashSet<String>()
            while (!at.optBoolean("explicitlyTrashed", true) && seen.add(at.getString("id"))) at = all[at.optJSONArray("parents")?.optString(0).orEmpty()] ?: break
            return at.getString("id")
        }
        val bytes = HashMap<String, Long>()
        for (f in all.values) top(f).let { bytes[it] = (bytes[it] ?: 0L) + f.num("quotaBytesUsed") }
        return bytes.map { (id, n) -> item(all.getValue(id), n, "canUntrash") }.sortedByDescending { it.bytes }
    }

    private fun item(f: JSONObject, bytes: Long, may: String) = Item(
        f.getString("id"), f.optString("name").ifEmpty { "No name" }, "", bytes, time(f.optString("modifiedTime")), f.optString("mimeType"),
        f.optString("webViewLink").takeIf { it.startsWith("https://") }, f.optBoolean("shared"), f.optJSONObject("capabilities")?.optBoolean(may, true) ?: true, "",
    )

    /** Deletes files that are in the trash of Drive for good, a folder with all that is in it. One that was taken out of it meanwhile stays. */
    fun deleteFiles(ids: Collection<String>): Moved = moved(ids) {
        if (!get("$DRIVE/files/${enc(it)}?fields=trashed").optBoolean("trashed")) throw Problem(409, "notInTrash")
        send("DELETE", "$DRIVE/files/${enc(it)}", null)
    }

    /** To the trash of Drive ([on]) or out of it again. */
    fun trashFiles(ids: Collection<String>, on: Boolean): Moved = moved(ids) { send("PATCH", "$DRIVE/files/${enc(it)}?fields=id", JSONObject().put("trashed", on)) }

    /** Deletes everything in the trash of Drive for good. */
    fun emptyTrash() { send("DELETE", "$DRIVE/files/trash", null) }

    // ---------------------------------------------------------------- Gmail

    fun address(): String = get("$GMAIL/profile").optString("emailAddress")

    /** The mails a search finds, the newest first. True: Google has more than [most]. */
    fun mails(search: String, most: Int = 2000): Pair<List<String>, Boolean> {
        val out = LinkedHashSet<String>()
        var next = ""
        do {
            val r = get("$GMAIL/messages?q=${enc(search)}&maxResults=500" + if (next.isEmpty()) "" else "&pageToken=" + enc(next))
            r.list("messages").mapTo(out) { it.getString("id") }
            next = r.optString("nextPageToken")
        } while (next.isNotEmpty() && out.size < most)
        return out.toList() to next.isNotEmpty()
    }

    /** Sender, subject, date and size; not the mail itself. A mail that is gone meanwhile is left out. */
    fun read(ids: List<String>): List<Item> = each(ids) { id ->
        try {
            mail(get("$GMAIL/messages/${enc(id)}?format=metadata&metadataHeaders=Subject&metadataHeaders=From&fields=" + enc("id,snippet,internalDate,sizeEstimate,payload/headers")))
        } catch (e: Problem) {
            if (e.code == 404) null else throw e
        }
    }.mapNotNull { it.getOrThrow() }

    private fun mail(m: JSONObject): Item {
        val head = m.optJSONObject("payload")?.list("headers").orEmpty().associate { it.optString("name").lowercase() to it.optString("value") }
        return Item(m.getString("id"), head["subject"].orEmpty().trim().ifEmpty { "No subject" }, sender(head["from"].orEmpty()), m.num("sizeEstimate"), m.num("internalDate"), MAIL_TYPE, null, false, true, m.optString("snippet"))
    }

    /** To the trash of Gmail ([on]) or out of it again. */
    fun trashMails(ids: Collection<String>, on: Boolean): Moved {
        val ok = LinkedHashSet<String>()
        var failed = 0
        for (part in ids.distinct().chunked(1000)) {
            try {
                send("POST", "$GMAIL/messages/batchModify", JSONObject().put("ids", JSONArray(part)).put(if (on) "addLabelIds" else "removeLabelIds", JSONArray(listOf("TRASH"))))
                ok.addAll(part)
            } catch (e: Problem) {
                if (e.code != 400) { if (ok.isEmpty()) throw e; failed += part.size; continue }
                // Not all together: then one by one.
                moved(part) { send("POST", "$GMAIL/messages/${enc(it)}/" + if (on) "trash" else "untrash", null) }.let { ok.addAll(it.ids); failed += it.failed }
            }
        }
        return Moved(ok, failed)
    }

    // ------------------------------------------------------------- requests

    private fun moved(ids: Collection<String>, one: (String) -> Unit): Moved {
        val l = ids.distinct()
        val r = each(l) { one(it) }
        val ok = l.filterIndexedTo(LinkedHashSet()) { i, _ -> r[i].isSuccess }
        // Not one of them went: say why instead of "0 moved".
        if (ok.isEmpty()) r.firstOrNull()?.exceptionOrNull()?.let { throw it }
        return Moved(ok, l.size - ok.size)
    }

    /** A few at a time: Google refuses many requests at once. */
    private fun <T, R> each(l: List<T>, job: (T) -> R): List<Result<R>> {
        if (l.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(minOf(5, l.size))
        try {
            return l.map { pool.submit(Callable { runCatching { job(it) } }) }.map { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun get(url: String) = JSONObject(send("GET", url, null))

    /** Waits and asks again when Google is busy or finds that this is too fast. */
    private fun send(method: String, url: String, body: JSONObject?): String {
        var wait = 1000L
        while (true) {
            try {
                return net.send(method, url, body?.toString())
            } catch (e: Problem) {
                val busy = e.code == 429 || e.code in 500..599 || e.code == 403 && e.reason.contains("ateLimitExceeded")
                if (!busy || wait > 16_000) throw e
                pause(wait)
                wait *= 2
            }
        }
    }

    companion object {
        /** What the user allows at Google: see and trash files of Drive; read, sort and trash mails, never delete them for good. */
        const val DRIVE_ACCESS = "https://www.googleapis.com/auth/drive"
        /** Only files Swift itself makes there, which it never does; but it also tells how full the account is. */
        const val FILE_ACCESS = "https://www.googleapis.com/auth/drive.file"
        /** Either of them shows how full the account is. */
        val SPACE_ACCESS = setOf(DRIVE_ACCESS, FILE_ACCESS)
        const val MAIL_ACCESS = "https://www.googleapis.com/auth/gmail.modify"

        const val LARGE_MAILS = "has:attachment larger:5M"
        /** Not what the user marked or Gmail finds important. */
        const val PROMOS = "category:promotions older_than:6m -is:starred -is:important"
        const val MAIL_TYPE = "mail"
        const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        const val MIN_FILE = 1_000_000L

        private const val DRIVE = "https://www.googleapis.com/drive/v3"
        private const val GMAIL = "https://gmail.googleapis.com/gmail/v1/users/me"

        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private fun JSONObject.num(key: String): Long = optString(key).toLongOrNull() ?: 0L
        private fun JSONObject.list(key: String): List<JSONObject> = optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        private fun time(s: String): Long = try { Instant.parse(s).toEpochMilli() } catch (_: Exception) { 0L }

        /** "Rohan" from "Rohan <rohan@example.com>"; the address when there is no name. */
        fun sender(from: String): String {
            val name = from.substringBefore('<').trim().trim('"').trim()
            return name.ifEmpty { from.substringAfter('<').substringBefore('>').trim() }.ifEmpty { "No sender" }
        }

        /** Google's answer to a request it refused. */
        fun problem(code: Int, answer: String): Problem {
            val e = try { JSONObject(answer).optJSONObject("error") } catch (_: Exception) { null }
            val all = e?.list("errors").orEmpty().map { it.optString("reason") } + e?.list("details").orEmpty().map { it.optString("reason") } + e?.optString("status").orEmpty()
            return Problem(code, all.filter { it.isNotEmpty() }.distinct().joinToString(" "))
        }
    }
}
