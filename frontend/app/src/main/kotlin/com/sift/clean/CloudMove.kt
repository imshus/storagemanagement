package com.sift.clean

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * The part of "Move to cloud" that decides. A file leaves the phone only when the server has read
 * its own copy back and named the same sha256, and the file here has not changed meanwhile.
 * Nothing of Android in here, so it is tested on a computer against the real server.
 */
object CloudMove {
    class Place(val id: String, val offset: Long, val done: Boolean)

    /** The server said no. [offset]: where it wants the upload to go on, or -1. */
    class Refused(val code: Int, message: String, val offset: Long = -1) : Exception(message)

    /** The user, or the end of the Wi-Fi, stopped it. */
    class Stopped(message: String) : Exception(message)

    /** The file on the phone cannot be read or written. Not an IOException: those mean the network. */
    class Unreadable(message: String) : Exception(message)

    interface Server {
        fun begin(sha256: String, size: Long): Place
        /** Sends one part; returns where the next one starts. */
        fun put(id: String, offset: Long, part: ByteArray): Long
        /** What the server read back from its disk: sha256 and size. */
        fun finish(id: String): Pair<String, Long>
    }

    enum class End {
        /** In the cloud, and gone from the phone. */
        MOVED,
        /** It was not there any more. */
        GONE,
        /** It changed while it was sent, so it stays. */
        CHANGED,
        /** In the cloud, but the phone did not let go of it. */
        STAYS,
    }

    private val WAITS = longArrayOf(1_000, 3_000, 8_000, 20_000)

    /** Tries again when the connection breaks or a proxy in between has a bad moment. */
    private fun <T> tries(check: () -> Unit, wait: (Long) -> Unit, job: () -> T): T {
        for (ms in WAITS) {
            check()
            try { return job() } catch (_: IOException) {} catch (e: Refused) { if (e.code !in intArrayOf(500, 502, 504)) throw e }
            wait(ms)
        }
        check()
        return job()
    }

    fun sha256(f: File, check: () -> Unit = {}): String {
        val md = MessageDigest.getInstance("SHA-256")
        try {
            f.inputStream().use { s ->
                val buf = ByteArray(1 shl 18)
                while (true) { check(); val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
        } catch (_: IOException) { throw Unreadable("The file cannot be read") }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Sends [f] and then calls [delete]. [stored] runs once the server has the file (its small picture);
     * whatever goes wrong there does not matter. [check] throws [Stopped] to end it; the next time the
     * upload goes on where it was.
     */
    fun move(
        f: File, server: Server, chunk: Int, delete: (File) -> Boolean,
        progress: (Long) -> Unit = {}, stored: (String) -> Unit = {}, check: () -> Unit = {}, wait: (Long) -> Unit = { Thread.sleep(it) },
    ): End {
        if (!f.isFile) return End.GONE
        val size = f.length()
        val at = f.lastModified()
        fun changed() = !f.isFile || f.length() != size || f.lastModified() != at
        if (size == 0L) throw Refused(400, "The file is empty")
        val sha = sha256(f, check)
        val place = tries(check, wait) { server.begin(sha, size) }
        var offset = place.offset
        var turns = 0 // how often the server sent us to another place
        var damaged = false
        val file = try { RandomAccessFile(f, "r") } catch (_: IOException) { throw Unreadable("The file cannot be read") }
        file.use { r ->
            while (true) {
                try {
                    while (offset < size) {
                        progress(offset)
                        val part = ByteArray(minOf(chunk.toLong(), size - offset).toInt())
                        try { r.seek(offset); r.readFully(part) } catch (_: EOFException) { return End.CHANGED } catch (_: IOException) { throw Unreadable("The file cannot be read") }
                        offset = tries(check, wait) { server.put(place.id, offset, part) }
                    }
                    progress(size)
                    val (theirs, bytes) = tries(check, wait) { server.finish(place.id) }
                    if (theirs != sha || bytes != size) throw Refused(0, "The cloud has another file under this name")
                    break
                } catch (e: Refused) {
                    if (e.code == 422) { // what arrived is not this file
                        if (changed()) return End.CHANGED
                        if (damaged) throw e
                        damaged = true
                        offset = 0
                    } else if (e.code == 409 && e.offset in 0..size && ++turns <= 20) offset = e.offset
                    else throw e
                }
            }
        }
        try { stored(place.id) } catch (_: Throwable) {} // a picture too large for the memory is no reason to stop
        if (changed()) return End.CHANGED
        return if (delete(f)) End.MOVED else End.STAYS
    }

    /**
     * Fetches a file into [part], going on where an earlier try stopped, and returns only when it is
     * whole and right. [open] gives the bytes from a place on.
     */
    fun fetch(
        part: File, size: Long, sha256: String, open: (Long) -> InputStream,
        progress: (Long) -> Unit = {}, check: () -> Unit = {}, wait: (Long) -> Unit = { Thread.sleep(it) },
    ) {
        for (round in 0..1) {
            if (part.length() > size) part.delete()
            tries(check, wait) {
                if (part.length() < size) open(part.length()).use { from ->
                    val out = try { FileOutputStream(part, true) } catch (_: IOException) { throw Unreadable("There is no place for the file on the phone") }
                    out.use {
                        val buf = ByteArray(1 shl 16)
                        var have = part.length()
                        while (have < size) {
                            check()
                            val n = from.read(buf, 0, minOf(buf.size.toLong(), size - have).toInt())
                            if (n < 0) throw IOException("the connection ended early")
                            try { out.write(buf, 0, n) } catch (_: IOException) { throw Unreadable("The phone is full") }
                            have += n
                            progress(have)
                        }
                        try { out.fd.sync() } catch (_: IOException) { throw Unreadable("The phone is full") }
                    }
                }
            }
            if (sha256(part, check) == sha256) return
            part.delete()
        }
        throw Refused(422, "The file arrived damaged")
    }

    /**
     * Where a file from the cloud goes back to: its old folder under [root], or Download/Swift when
     * the path does not lie inside [root]. The path comes from the server, so it is not trusted.
     */
    fun target(root: File, path: String, name: String): File {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim('.', ' ').ifEmpty { "file" }
        val spare = File(File(root, "Download/Swift"), clean)
        val parts = path.split('/')
        if (path.isEmpty() || parts.any { it.isEmpty() || it == "." || it == ".." }) return spare
        val lower = path.lowercase()
        if (lower.startsWith("android/data/") || lower.startsWith("android/obb/") || lower.startsWith("sifttrash/")) return spare
        val f = File(root, path)
        return if (f.canonicalPath.startsWith(root.canonicalPath + File.separator)) f else spare
    }
}

/**
 * The files that wait for the cloud. Kept in a file, so the move goes on after Android stopped the
 * app. Lines are only added ("+" a file, "-" it is done); a line without its end does not count.
 */
class CloudQueue(private val file: File) {
    class Entry(val path: String, val kind: String)

    private var list: LinkedHashMap<String, Entry>? = null

    private fun read(): LinkedHashMap<String, Entry> = list ?: LinkedHashMap<String, Entry>().also { m ->
        val text = try { file.readText() } catch (_: IOException) { "" }
        for (l in text.substringBeforeLast('\n', "").split('\n')) {
            val p = l.split('\t', limit = 3)
            if (p.size != 3) continue
            if (p[0] == "+") m[p[2]] = Entry(p[2], p[1]) else m.remove(p[2])
        }
        if (text.isNotEmpty() && !text.endsWith('\n')) file.writeText(m.values.joinToString("") { "+\t${it.kind}\t${it.path}\n" })
        list = m
    }

    @Synchronized fun all(): List<Entry> = read().values.toList()

    @Synchronized fun first(): Entry? = read().values.firstOrNull()

    /** Adds files; one with a line break in its name cannot be written down and is left out. */
    @Synchronized fun add(l: List<Entry>): Int {
        val m = read()
        val new = l.filter { it.path !in m && '\n' !in it.path && '\t' !in it.kind && '\n' !in it.kind }.distinctBy { it.path }
        if (new.isNotEmpty()) file.appendText(new.joinToString("") { "+\t${it.kind}\t${it.path}\n" })
        for (e in new) m[e.path] = e
        return new.size
    }

    @Synchronized fun done(path: String) {
        val m = read()
        if (m.remove(path) == null) return
        if (m.isEmpty()) file.delete() else file.appendText("-\t\t$path\n")
    }

    @Synchronized fun clear() { read().clear(); file.delete() }
}
