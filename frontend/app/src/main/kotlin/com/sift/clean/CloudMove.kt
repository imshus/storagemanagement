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
        /** In the cloud, and on the phone as well, as it was meant to be. */
        COPIED,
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
     * Sends [f] and then calls [delete]; with null it is a copy, and the file stays. [stored] runs
     * once the server has the file (its small picture); whatever goes wrong there does not matter. [check] throws [Stopped] to end it; the next time the
     * upload goes on where it was.
     */
    fun move(
        f: File, server: Server, chunk: Int, delete: ((File) -> Boolean)?,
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
        return if (delete == null) End.COPIED else if (delete(f)) End.MOVED else End.STAYS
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
     * The other way: [f] has come back from the cloud. [delete], which deletes the cloud's copy, is
     * called only when the file lies in its place on the phone and every byte of it is right.
     */
    fun release(f: File, size: Long, sha256: String, check: () -> Unit = {}, wait: (Long) -> Unit = { Thread.sleep(it) }, delete: () -> Unit) {
        if (!f.isFile || f.length() != size || sha256(f, check) != sha256) throw Unreadable("The file did not arrive whole, so it stays in the cloud")
        tries(check, wait, delete)
    }

    /** The name of a file in the cloud, made safe for a file on the phone. */
    fun clean(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim('.', ' ').ifEmpty { "file" }

    /**
     * Where a file from the cloud goes back to: its old folder under [root], or Download/Swift when
     * the path does not lie inside [root]. The path comes from the server, so it is not trusted.
     */
    fun target(root: File, path: String, name: String): File {
        val spare = File(File(root, "Download/Swift"), clean(name))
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
 * app. Lines are only added ("+" a file, "c" one that is only copied, "-" it is done); a line without
 * its end does not count.
 */
class CloudQueue(private val file: File) {
    /** [copy]: the file stays on the phone. */
    class Entry(val path: String, val kind: String, val copy: Boolean = false)

    private var list: LinkedHashMap<String, Entry>? = null
    private fun line(e: Entry) = "${if (e.copy) "c" else "+"}\t${e.kind}\t${e.path}\n"

    private fun read(): LinkedHashMap<String, Entry> = list ?: LinkedHashMap<String, Entry>().also { m ->
        val text = try { file.readText() } catch (_: IOException) { "" }
        for (l in text.substringBeforeLast('\n', "").split('\n')) {
            val p = l.split('\t', limit = 3)
            if (p.size != 3) continue
            if (p[0] == "+" || p[0] == "c") m[p[2]] = Entry(p[2], p[1], p[0] == "c") else m.remove(p[2])
        }
        if (text.isNotEmpty() && !text.endsWith('\n')) file.writeText(m.values.joinToString("", transform = ::line))
        list = m
    }

    @Synchronized fun all(): List<Entry> = read().values.toList()

    @Synchronized fun first(): Entry? = read().values.firstOrNull()

    /** Adds files; one with a line break in its name cannot be written down and is left out. */
    @Synchronized fun add(l: List<Entry>): Int {
        val m = read()
        val new = l.filter { m[it.path]?.copy != it.copy && '\n' !in it.path && '\t' !in it.kind && '\n' !in it.kind }.distinctBy { it.path }
        if (new.isNotEmpty()) file.appendText(new.joinToString("", transform = ::line))
        for (e in new) m[e.path] = e
        return new.size
    }

    /** Not when it was added again meanwhile, to be moved instead of copied. */
    @Synchronized fun done(e: Entry) {
        val m = read()
        if (m[e.path]?.copy != e.copy) return
        m.remove(e.path)
        if (m.isEmpty()) file.delete() else file.appendText("-\t\t${e.path}\n")
    }

    @Synchronized fun clear() { read().clear(); file.delete() }
}

/**
 * Which files on the phone are in the cloud too, so the lists can show it. Only a hint: nothing is
 * deleted because of it. Kept in a file like the queue ("+" size path, "-" path).
 */
class CloudSaved(private val file: File) {
    private var list: HashMap<String, Long>? = null

    private fun read(): HashMap<String, Long> = list ?: HashMap<String, Long>().also { m ->
        val text = try { file.readText() } catch (_: IOException) { "" }
        val lines = text.substringBeforeLast('\n', "").split('\n')
        for (l in lines) {
            val p = l.split('\t', limit = 3)
            if (p.size != 3) continue
            val size = p[1].toLongOrNull()
            if (p[0] == "+" && size != null) m[p[2]] = size else m.remove(p[2])
        }
        if (text.isNotEmpty() && (!text.endsWith('\n') || lines.size > 2 * m.size + 100)) file.writeText(m.entries.joinToString("") { "+\t${it.value}\t${it.key}\n" })
        list = m
    }

    /** The size is part of it: a file that was changed is another one. */
    @Synchronized fun has(path: String, size: Long) = read()[path] == size

    @Synchronized fun add(path: String, size: Long) {
        if ('\n' in path || read()[path] == size) return
        file.appendText("+\t$size\t$path\n")
        read()[path] = size
    }

    @Synchronized fun remove(path: String) { if (read().remove(path) != null) file.appendText("-\t\t$path\n") }

    /** What is really there, once the whole list of the cloud has been read. */
    @Synchronized fun replace(now: Map<String, Long>) {
        val m = read()
        if (m == now) return
        m.clear()
        m.putAll(now.filterKeys { '\n' !in it })
        if (m.isEmpty()) file.delete() else file.writeText(m.entries.joinToString("") { "+\t${it.value}\t${it.key}\n" })
    }

    @Synchronized fun clear() { read().clear(); file.delete() }
}

/** A file in the cloud. [path]: where it was, inside the phone's storage; on a memory card the whole path. */
class CloudStored(val id: String, val sha256: String, val size: Long, val name: String, val path: String, val kind: String, val taken: Long, val savedAt: Long, val thumb: Boolean) {
    val time: Long get() = if (taken > 0) taken else savedAt
    /** Android's own list of files counts in seconds. With the same time a file keeps its place in the lists. */
    val second: Long get() = time / 1000 * 1000

    /** Its place on this phone; null when the cloud does not know it. */
    fun home(root: String): String? = if (path.isEmpty()) null else if (path.startsWith("/")) path else "$root/$path"
}

/**
 * What is in the cloud, as this phone knows it, so files that left the phone can still be shown in the
 * lists, without a network too. The cloud keeps the same content only once, but on the phone it may have
 * been in several places, and each of them is remembered here. Kept in a file like the queue ("+" and
 * all about a place, "-" an id, or an id and one place).
 */
class CloudShelf(private val file: File) {
    private var list: LinkedHashMap<String, CloudStored>? = null

    /** Goes up with every change: a list that was read from the server meanwhile is out of date. */
    @Volatile var changes = 0
        private set

    private fun hide(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")
    private fun show(s: String) = Regex("\\\\(.)").replace(s) { when (it.groupValues[1]) { "t" -> "\t"; "n" -> "\n"; "r" -> "\r"; else -> it.groupValues[1] } }
    private fun line(s: CloudStored) = "+\t${s.id}\t${s.sha256}\t${s.size}\t${s.taken}\t${s.savedAt}\t${if (s.thumb) 1 else 0}\t${hide(s.kind)}\t${hide(s.path)}\t${hide(s.name)}\n"

    private fun at(id: String, path: String) = "$id\t$path"

    private fun read(): LinkedHashMap<String, CloudStored> = list ?: LinkedHashMap<String, CloudStored>().also { m ->
        val text = try { file.readText() } catch (_: IOException) { "" }
        val lines = text.substringBeforeLast('\n', "").split('\n')
        for (l in lines) {
            val p = l.split('\t')
            if (p[0] == "-" && p.size == 2) m.values.removeAll { it.id == p[1] }
            if (p[0] == "-" && p.size == 3) m.remove(at(p[1], show(p[2])))
            if (p[0] != "+" || p.size != 10) continue
            val s = CloudStored(p[1], p[2], p[3].toLongOrNull() ?: continue, show(p[9]), show(p[8]), show(p[7]), p[4].toLongOrNull() ?: 0, p[5].toLongOrNull() ?: 0, p[6] == "1")
            m[at(s.id, s.path)] = s
        }
        if (text.isNotEmpty() && (!text.endsWith('\n') || lines.size > 2 * m.size + 100)) file.writeText(m.values.joinToString("", transform = ::line))
        list = m
    }

    @Synchronized fun all(): List<CloudStored> = read().values.toList()
    @Synchronized fun has(s: CloudStored) = at(s.id, s.path) in read()
    /** The other places of the same content. */
    @Synchronized fun others(s: CloudStored): List<CloudStored> = read().values.filter { it.id == s.id && it.path != s.path }
    /** What is stored: the same content counts once, like on the server. */
    @Synchronized fun bytes(): Long = read().values.distinctBy { it.id }.sumOf { it.size }
    @Synchronized fun count(): Int = read().values.distinctBy { it.id }.size

    @Synchronized fun put(s: CloudStored) {
        val m = read()
        changes++
        file.appendText(line(s))
        m[at(s.id, s.path)] = s
    }

    /** One place is not needed any more, because the file is on the phone there. */
    @Synchronized fun leave(s: CloudStored) {
        val m = read()
        changes++
        if (m.remove(at(s.id, s.path)) != null) file.appendText("-\t${s.id}\t${hide(s.path)}\n")
    }

    /** The cloud does not have it any more. */
    @Synchronized fun remove(id: String) {
        val m = read()
        changes++
        if (m.values.removeAll { it.id == id }) file.appendText("-\t$id\n")
    }

    /** The whole list from the server. [since]: [changes] when the reading began; false when something changed after that. */
    @Synchronized fun replace(now: List<CloudStored>, since: Int): Boolean {
        if (since != changes) return false
        val m = read()
        val ids = now.associateBy { it.id }
        val more = m.values.filter { it.id in ids } // the server knows one place, this phone maybe more
        m.clear()
        for (s in now) m[at(s.id, s.path)] = s
        for (s in more) m.putIfAbsent(at(s.id, s.path), s)
        if (m.isEmpty()) file.delete() else file.writeText(m.values.joinToString("", transform = ::line))
        return true
    }

    @Synchronized fun clear() { read().clear(); changes++; file.delete() }
}

/**
 * Files opened straight from the cloud, kept for a while in the app's own folder so the next look is
 * quick. Each has a folder named by its id. The oldest go first when it gets more than [most] bytes.
 */
class CloudCache(private val dir: File, private val most: Long) {
    fun place(id: String, name: String) = File(File(dir, id), CloudMove.clean(name))

    /** The whole file, if it is here. */
    fun have(id: String, name: String, size: Long): File? = place(id, name).takeIf { it.isFile && it.length() == size }

    /** Where it is written until it is whole. */
    fun part(id: String) = File(dir, "$id.part")

    /** Makes room for [size] bytes; [id] is the file they are for. False when the phone is too full. */
    @Synchronized fun room(id: String, size: Long): Boolean {
        fun bytes(f: File) = f.walk().filter { it.isFile }.sumOf { it.length() }
        val now = System.currentTimeMillis()
        // Not one that is being written right now.
        val old = dir.listFiles().orEmpty().filter { it.name != id && it.name != "$id.part" && !(it.isFile && now - it.lastModified() < 60_000) }.sortedBy { d -> d.listFiles()?.maxOfOrNull { it.lastModified() } ?: d.lastModified() }
        var sum = old.sumOf(::bytes)
        for (f in old) {
            if (sum + size <= most && dir.usableSpace > size + SPARE) break
            sum -= bytes(f)
            f.deleteRecursively()
        }
        dir.mkdirs()
        return dir.usableSpace > size + SPARE
    }

    fun remove(id: String) { File(dir, id).deleteRecursively(); part(id).delete() }
    fun clear() { dir.deleteRecursively() }

    private companion object { const val SPARE = 50_000_000L }
}
