package com.sift.clean

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Finds files that are the same, byte for byte, whatever they are called and wherever they lie. Everything
 * happens on the phone. Plain Kotlin so it can be tested on a PC.
 */
object Twins {
    class One(val path: String, val size: Long, val modified: Long, /** Taken with the camera: never ticked by itself. */ val camera: Boolean, /** In a folder of WhatsApp. */ val chat: Boolean)

    /** The same file more than once; the first one is the one that stays. */
    class Group(val files: List<One>) {
        val size: Long get() = files[0].size
        /** Those that can go: all but the first, and never one from the camera. */
        val copies: List<One> = files.drop(1).filter { !it.camera }
        val free: Long get() = size * copies.size
    }

    /** Smaller files free nothing worth a look. */
    const val LEAST = 10_000L
    private const val PART = 64 * 1024

    /** What was read before, so only new files are read again: path, size and date, then the two prints. */
    class Memory(private val file: File?) {
        private class Print(val size: Long, val modified: Long, val quick: String, val full: String)
        private val all = HashMap<String, Print>()

        init {
            try { file?.takeIf { it.isFile }?.forEachLine { l -> l.split('\t').takeIf { it.size == 5 }?.let { (p, s, m, q, f) -> all[p] = Print(s.toLong(), m.toLong(), q, f) } } } catch (_: Exception) { all.clear() }
        }

        private fun of(f: File) = all[f.path]?.takeIf { it.size == f.length() && it.modified == f.lastModified() }
        fun quick(f: File): String = of(f)?.quick ?: print(f, whole = false).also { all[f.path] = Print(f.length(), f.lastModified(), it, "") }
        fun full(f: File): String = of(f)?.full?.ifEmpty { null } ?: print(f, whole = true).also { all[f.path] = Print(f.length(), f.lastModified(), of(f)?.quick ?: "", it) }

        /** Keeps only what is still of use. */
        fun save(paths: Set<String>) {
            all.keys.retainAll(paths)
            val to = file ?: return
            val new = File(to.path + ".new")
            try {
                new.bufferedWriter().use { w -> for ((p, x) in all) if ('\t' !in p && '\n' !in p) w.write("$p\t${x.size}\t${x.modified}\t${x.quick}\t${x.full}\n") }
                if (!new.renameTo(to)) { to.delete(); new.renameTo(to) }
            } catch (_: java.io.IOException) { new.delete() }
        }
    }

    /** The first, middle and last part of a file, or all of it. */
    private fun print(f: File, whole: Boolean): String {
        val d = MessageDigest.getInstance("SHA-256")
        if (whole || f.length() <= 3L * PART) f.inputStream().use { s -> val b = ByteArray(1 shl 18); while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } }
        else RandomAccessFile(f, "r").use { r ->
            val b = ByteArray(PART)
            for (at in longArrayOf(0, r.length() / 2, r.length() - PART)) { r.seek(at); r.readFully(b); d.update(b) }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /** The one that stays comes first: from the camera, then outside WhatsApp, then the oldest. */
    fun order(l: List<One>): List<One> = l.sortedWith(compareByDescending<One> { it.camera }.thenBy { it.chat }.thenBy { it.modified }.thenBy { it.path.length }.thenBy { it.path })

    /** The groups, the one that frees the most first. [tell]: how far it is, 0 to 100. Null when [stop] said so. */
    fun find(files: List<One>, memory: Memory, tell: (Int) -> Unit = {}, stop: () -> Boolean = { false }): List<Group>? {
        val sizes = files.filter { it.size >= LEAST }.distinctBy { it.path }.groupBy { it.size }.values.filter { it.size > 1 }
        val some = sizes.sumOf { it.size }
        var seen = 0
        /** Splits [l] by what [of] says; files that cannot be read drop out. */
        fun split(l: List<One>, step: (One) -> Unit, of: (File) -> String): List<List<One>>? {
            val by = HashMap<String, ArrayList<One>>()
            for (x in l) {
                if (stop()) return null
                val f = File(x.path)
                try { if (f.isFile && f.length() == x.size) by.getOrPut(of(f)) { ArrayList() }.add(x) } catch (_: java.io.IOException) {}
                step(x)
            }
            return by.values.filter { it.size > 1 }
        }
        val alike = ArrayList<List<One>>()
        for (l in sizes) alike += split(l, { seen++; tell(20 * seen / some) }, memory::quick) ?: return null
        val bytes = alike.sumOf { l -> l.sumOf { it.size } }.coerceAtLeast(1)
        var read = 0L
        val out = ArrayList<Group>()
        for (l in alike.sortedByDescending { it[0].size }) {
            // A small file was read as a whole already.
            val same = if (l[0].size <= 3L * PART) { read += l.sumOf { it.size }; listOf(l) } else split(l, { read += it.size; tell(20 + (80 * read / bytes).toInt()) }, memory::full) ?: return null
            // The same file under two names (a link) must not be taken for a copy.
            for (g in same) order(g.distinctBy { try { File(it.path).canonicalPath } catch (_: java.io.IOException) { it.path } }).let { if (it.size > 1) out.add(Group(it)) }
        }
        tell(100)
        return out.filter { it.copies.isNotEmpty() || it.files.size > 1 }.sortedByDescending { it.free }
    }
}
