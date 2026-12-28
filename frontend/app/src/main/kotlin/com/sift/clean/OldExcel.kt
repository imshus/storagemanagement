package com.sift.clean

import java.io.File
import java.io.RandomAccessFile

/**
 * Reads the old Excel files (.xls, Excel 95 to 2003): a small file system in which one stream holds the
 * workbook as a row of records. Plain Kotlin so it can be tested on a PC.
 */
internal object OldExcel {
    fun open(f: File, lakh: Boolean, max: Long): Book {
        if (f.length() > max) throw SheetProblem("This file is too large to show here.")
        val b = RandomAccessFile(f, "r").use { r -> ByteArray(r.length().toInt()).also { r.readFully(it) } }
        val book = try {
            val disk = Disk(b)
            if (disk.stream("EncryptedPackage") != null) throw SheetProblem("This file has a password. Open it in Excel.")
            disk.stream("Workbook") ?: disk.stream("Book") ?: throw SheetProblem("There is no table in this file.")
        } catch (e: IndexOutOfBoundsException) { throw SheetProblem("This file is damaged or not complete.") }
        return Records(book, lakh).book()
    }

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
    private fun i32(b: ByteArray, i: Int) = u16(b, i) or (u16(b, i + 2) shl 16)
    private fun real(b: ByteArray, i: Int) = Double.fromBits((i32(b, i).toLong() and 0xffffffffL) or (i32(b, i + 4).toLong() shl 32))

    /** The file system: sectors that are chained by a table. */
    private class Disk(private val b: ByteArray) {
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

    private class Records(private val b: ByteArray, private val lakh: Boolean) {
        private var new = true
        private var y1904 = false
        private val words = ArrayList<String>()
        private val codes = HashMap<Int, String>()
        private val styles = ArrayList<Int>()
        private val sheets = ArrayList<Pair<String, Int>>()
        private lateinit var looks: List<NumberLook>

        fun book(): Book {
            try { head() } catch (_: IndexOutOfBoundsException) { if (sheets.isEmpty()) throw SheetProblem("This file is damaged or not complete.") }
            if (sheets.isEmpty()) throw SheetProblem("There is no table in this file.")
            looks = styles.map { NumberLook.of(it, codes[it], y1904, lakh) }
            return object : Book(sheets.map { it.first }) { override fun read(i: Int) = rows(sheets[i].second) }
        }

        /** Letters of 1 or 2 bytes. */
        private fun chars(at: Int, n: Int, wide: Boolean) = if (wide) String(b, at, n * 2, Charsets.UTF_16LE) else String(b, at, n, if (new) Charsets.ISO_8859_1 else charset("windows-1252"))

        /** A text with a length of 2 bytes in front. */
        private fun text(at: Int): String = u16(b, at).let { n -> if (new) chars(at + 3, n, b[at + 2].toInt() and 1 != 0) else chars(at + 2, n, false) }

        private fun head() {
            var at = 0
            while (at + 4 <= b.size) {
                val type = u16(b, at)
                val n = u16(b, at + 2)
                val d = at + 4
                when (type) {
                    0x0809 -> new = u16(b, d) >= 0x0600
                    0x002F -> throw SheetProblem("This file has a password. Open it in Excel.")
                    0x0022 -> y1904 = u16(b, d) == 1
                    0x0085 -> if (b[d + 4].toInt() and 3 == 0 && b[d + 5].toInt() == 0) { // seen, and a table
                        val l = b[d + 6].toInt() and 0xff
                        sheets.add((if (new) chars(d + 8, l, b[d + 7].toInt() and 1 != 0) else chars(d + 7, l, false)) to i32(b, d))
                    }
                    0x041E -> codes[u16(b, d)] = if (new) text(d + 2) else chars(d + 3, b[d + 2].toInt() and 0xff, false)
                    0x00E0 -> styles.add(u16(b, d + 2))
                    0x00FC -> words(d, n)
                    0x000A -> return
                }
                at = d + n
            }
        }

        /** The list of all words. It is longer than a record may be, so it goes on in the next ones. */
        private fun words(from: Int, length: Int) {
            var at = from
            var end = from + length
            /** Goes to the next record when this one is used up. */
            fun more(): Boolean {
                if (at < end) return true
                if (end + 4 > b.size || u16(b, end) != 0x003C) return false
                val n = u16(b, end + 2)
                at = end + 4
                end = at + n
                return n > 0
            }
            fun skip(n: Int) {
                var left = n
                while (left > 0 && more()) { val k = minOf(left, end - at); at += k; left -= k }
            }
            val count = i32(b, at + 4)
            at += 8
            for (i in 0 until count) {
                if (!more()) return
                val n = u16(b, at)
                var flags = b[at + 2].toInt()
                at += 3
                val runs = if (flags and 8 != 0) u16(b, at).also { at += 2 } else 0
                val extra = if (flags and 4 != 0) i32(b, at).also { at += 4 } else 0
                val s = StringBuilder(n)
                while (s.length < n) {
                    if (at >= end) { if (!more()) return; flags = b[at++].toInt() } // the letters go on, perhaps in the other width
                    val wide = flags and 1 != 0
                    val k = minOf(n - s.length, (end - at) / (if (wide) 2 else 1))
                    if (k <= 0) { at = end; continue }
                    s.append(chars(at, k, wide))
                    at += if (wide) k * 2 else k
                }
                skip(runs * 4 + extra)
                words.add(s.toString())
            }
        }

        private fun rk(v: Int): Double {
            val x = if (v and 2 != 0) (v shr 2).toDouble() else Double.fromBits((v and 3.inv()).toLong() shl 32)
            return if (v and 1 != 0) x / 100 else x
        }

        private fun rows(start: Int): Sheet {
            val out = SheetTable.Rows()
            // The records come row by row, but not always in order.
            val all = java.util.TreeMap<Int, ArrayList<Triple<Int, String, Boolean>>>()
            var cells = 0
            fun put(row: Int, column: Int, s: String, number: Boolean) { all.getOrPut(row) { ArrayList() }.add(Triple(column, s, number)); cells++ }
            fun number(row: Int, column: Int, style: Int, v: Double) = put(row, column, (looks.getOrNull(style) ?: NumberLook.PLAIN).show(v), true)
            var at = start
            var depth = 0
            var waits: Pair<Int, Int>? = null
            try {
                while (at + 4 <= b.size && cells < 400_000) {
                    val type = u16(b, at)
                    val n = u16(b, at + 2)
                    val d = at + 4
                    if (type == 0x0809) depth++ // a chart inside the sheet has its own beginning and end
                    if (type == 0x000A && --depth <= 0) break
                    if (depth == 1) when (type) {
                        0x00FD -> put(u16(b, d), u16(b, d + 2), words.getOrNull(i32(b, d + 6)).orEmpty(), false)
                        0x0203 -> number(u16(b, d), u16(b, d + 2), u16(b, d + 4), real(b, d + 6))
                        0x027E -> number(u16(b, d), u16(b, d + 2), u16(b, d + 4), rk(i32(b, d + 6)))
                        0x00BD -> for (i in 0 until (n - 6) / 6) number(u16(b, d), u16(b, d + 2) + i, u16(b, d + 4 + i * 6), rk(i32(b, d + 6 + i * 6)))
                        0x0204, 0x00D6 -> put(u16(b, d), u16(b, d + 2), text(d + 6), false)
                        0x0205 -> put(u16(b, d), u16(b, d + 2), if (b[d + 7].toInt() != 0) ERRORS[b[d + 6].toInt() and 0xff] ?: "#ERROR" else if (b[d + 6].toInt() != 0) "TRUE" else "FALSE", false)
                        0x0006 -> if (u16(b, d + 12) != 0xFFFF) number(u16(b, d), u16(b, d + 2), u16(b, d + 4), real(b, d + 6)) else when (b[d + 6].toInt()) {
                            0 -> waits = u16(b, d) to u16(b, d + 2)
                            1 -> put(u16(b, d), u16(b, d + 2), if (b[d + 8].toInt() != 0) "TRUE" else "FALSE", false)
                            2 -> put(u16(b, d), u16(b, d + 2), ERRORS[b[d + 8].toInt() and 0xff] ?: "#ERROR", false)
                        }
                        0x0207 -> waits?.let { (r, c) -> put(r, c, text(d), false); waits = null }
                    }
                    at = d + n
                }
            } catch (_: IndexOutOfBoundsException) {} // cut off: what was read so far is shown
            for ((r, l) in all) { l.forEach { (c, s, num) -> out.put(c, s, num) }; if (!out.end(r + 1)) break }
            return out.sheet()
        }

        private val ERRORS = mapOf(0x00 to "#NULL!", 0x07 to "#DIV/0!", 0x0F to "#VALUE!", 0x17 to "#REF!", 0x1D to "#NAME?", 0x24 to "#NUM!", 0x2A to "#N/A")
    }
}
