package com.sift.clean

internal fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
internal fun i32(b: ByteArray, i: Int) = u16(b, i) or (u16(b, i + 2) shl 16)

/**
 * The small file system inside the old Office files (.doc, .xls, .ppt) and inside new ones that have a
 * password: sectors that are chained by a table. Plain Kotlin so it can be tested on a PC.
 */
internal class OleDisk(private val b: ByteArray) {
    private val size = 1 shl u16(b, 30).coerceIn(7, 16)
    private val small = 1 shl u16(b, 32).coerceIn(2, 12)
    private val cutoff = i32(b, 56)
    private val next: IntArray
    private val nextSmall: IntArray
    private class Entry(val name: String, val type: Int, val start: Int, val length: Int)
    private val entries = ArrayList<Entry>()
    private var smallStream = ByteArray(0)

    init {
        val tables = ArrayList<Int>()
        for (i in 0 until 109) i32(b, 76 + i * 4).let { if (it >= 0) tables.add(it) }
        var more = i32(b, 68)
        var guard = 0
        while (more >= 0 && guard++ < 10_000) {
            val at = (more + 1) * size
            for (i in 0 until size / 4 - 1) i32(b, at + i * 4).let { if (it >= 0) tables.add(it) }
            more = i32(b, at + size - 4)
        }
        next = IntArray(tables.size * (size / 4)) { i -> i32(b, (tables[i / (size / 4)] + 1) * size + i % (size / 4) * 4) }
        val dir = chain(i32(b, 48), Int.MAX_VALUE)
        for (i in 0 until dir.size / 128) {
            val at = i * 128
            val n = u16(dir, at + 64)
            if (n in 2..64) entries.add(Entry(String(dir, at, n - 2, Charsets.UTF_16LE), dir[at + 66].toInt(), i32(dir, at + 116), i32(dir, at + 120)))
        }
        nextSmall = chain(i32(b, 60), Int.MAX_VALUE).let { t -> IntArray(t.size / 4) { i32(t, it * 4) } }
        entries.firstOrNull { it.type == 5 }?.let { smallStream = chain(it.start, it.length) }
    }

    private fun chain(start: Int, length: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var s = start
        var guard = 0
        while (s >= 0 && out.size() < length && guard++ <= b.size / size) {
            val at = (s + 1) * size
            if (at >= b.size) break
            out.write(b, at, minOf(size, length - out.size(), b.size - at))
            s = next.getOrElse(s) { -1 }
        }
        return out.toByteArray()
    }

    fun has(name: String) = entries.any { it.name.equals(name, ignoreCase = true) }

    fun stream(name: String): ByteArray? {
        val e = entries.firstOrNull { it.type == 2 && it.name.equals(name, ignoreCase = true) } ?: return null
        if (e.length < 0) return null
        if (e.length >= cutoff) return chain(e.start, e.length)
        val out = java.io.ByteArrayOutputStream()
        var s = e.start
        var guard = 0
        while (s >= 0 && out.size() < e.length && guard++ <= smallStream.size / small) {
            val at = s * small
            if (at >= smallStream.size) break
            out.write(smallStream, at, minOf(small, e.length - out.size(), smallStream.size - at))
            s = nextSmall.getOrElse(s) { -1 }
        }
        return out.toByteArray()
    }
}
