package com.sift.clean

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater

/**
 * Reads the words out of a PDF with nothing but Java's built-in zip inflater: unpacks the
 * page streams (FlateDecode), reads the text operators (Tj, TJ, ' and ") and maps font codes
 * to letters with the fonts' ToUnicode tables. Good enough to tell what a document is; PDFs
 * it cannot read (scans, unusual fonts) fall back to a picture of the first page.
 */
object PdfText {

    private const val MAX_FILE = 40L * 1024 * 1024
    private const val MAX_STREAM_OUT = 4 * 1024 * 1024

    /** The text of the PDF, at most [maxChars] characters; "" when it cannot be read. */
    fun extract(f: File, maxChars: Int): String {
        if (f.length() > MAX_FILE) return ""
        val pdf = f.readBytes()
        val streams = streams(pdf)
        // Font code -> text tables from every ToUnicode map in the file, by code length.
        val cmap1 = HashMap<Int, String>()
        val cmap2 = HashMap<Int, String>()
        for (s in streams) if (indexOf(s, "begincmap".toByteArray(), 0) >= 0) readCmap(s, cmap1, cmap2)
        val out = StringBuilder()
        for (s in streams) {
            if (out.length >= maxChars) break
            if (!looksLikeContent(s)) continue
            readContent(s, cmap1, cmap2, out, maxChars)
        }
        return out.toString()
    }

    // ------------------------------------------------------------------ streams

    /** Every stream in the file, unpacked when it is FlateDecode; images and fonts are skipped. */
    private fun streams(pdf: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        val kw = "stream".toByteArray()
        val end = "endstream".toByteArray()
        var i = 0
        while (true) {
            val at = indexOf(pdf, kw, i)
            if (at < 0) break
            // Skip the "stream" inside "endstream".
            if (at >= 3 && pdf[at - 3] == 'e'.code.toByte() && pdf[at - 2] == 'n'.code.toByte() && pdf[at - 1] == 'd'.code.toByte()) {
                i = at + kw.size
                continue
            }
            var start = at + kw.size
            if (start < pdf.size && pdf[start] == '\r'.code.toByte()) start++
            if (start < pdf.size && pdf[start] == '\n'.code.toByte()) start++
            val stop = indexOf(pdf, end, start)
            if (stop < 0) break
            val dict = dictBefore(pdf, at)
            i = stop + end.size
            if (dict.contains("/Image") || dict.contains("/DCTDecode") || dict.contains("/JPXDecode") ||
                dict.contains("/FontFile") || dict.contains("/Length1") || dict.contains("/XRef") || dict.contains("/ObjStm")
            ) continue
            val raw = pdf.copyOfRange(start, stop)
            val data = when {
                dict.contains("/FlateDecode") -> inflate(raw) ?: continue
                dict.contains("/Filter") -> continue // other packings (LZW, ASCII85...) are rare in text
                else -> raw
            }
            out.add(data)
        }
        return out
    }

    /** The dictionary text in front of a stream (from its "obj" keyword). */
    private fun dictBefore(pdf: ByteArray, at: Int): String {
        val from = maxOf(0, at - 2000)
        val s = String(pdf, from, at - from, Charsets.ISO_8859_1)
        val obj = s.lastIndexOf(" obj")
        return if (obj >= 0) s.substring(obj) else s
    }

    private fun inflate(raw: ByteArray): ByteArray? {
        val inf = Inflater()
        return try {
            inf.setInput(raw)
            val out = ByteArrayOutputStream(raw.size * 3)
            val buf = ByteArray(16384)
            while (!inf.finished() && out.size() < MAX_STREAM_OUT) {
                val n = inf.inflate(buf)
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break
                }
                out.write(buf, 0, n)
            }
            if (out.size() == 0) null else out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            inf.end()
        }
    }

    private fun looksLikeContent(s: ByteArray): Boolean {
        val head = String(s, 0, minOf(s.size, 200_000), Charsets.ISO_8859_1)
        return head.contains("BT") && (head.contains("Tj") || head.contains("TJ") || head.contains("'"))
    }

    // ------------------------------------------------------------------- cmaps

    private fun readCmap(s: ByteArray, cmap1: HashMap<Int, String>, cmap2: HashMap<Int, String>) {
        val t = String(s, Charsets.ISO_8859_1)
        val hex = Regex("<([0-9A-Fa-f]+)>")
        // beginbfchar: <code> <unicode>
        Regex("beginbfchar(.*?)endbfchar", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { block ->
            val parts = hex.findAll(block.groupValues[1]).map { it.groupValues[1] }.toList()
            var k = 0
            while (k + 1 < parts.size) {
                put(parts[k], utf16(parts[k + 1]), cmap1, cmap2)
                k += 2
            }
        }
        // beginbfrange: <lo> <hi> <unicode start>  or  <lo> <hi> [<u1> <u2> ...]
        Regex("beginbfrange(.*?)endbfrange", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { block ->
            Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*(<[0-9A-Fa-f]+>|\\[[^\\]]*\\])").findAll(block.groupValues[1]).forEach { m ->
                val loHex = m.groupValues[1]
                val lo = loHex.toIntOrNull(16) ?: return@forEach
                val hi = m.groupValues[2].toIntOrNull(16) ?: return@forEach
                if (hi < lo || hi - lo > 5000) return@forEach
                val third = m.groupValues[3]
                if (third.startsWith("[")) {
                    hex.findAll(third).forEachIndexed { idx, u ->
                        if (lo + idx <= hi) put(code(lo + idx, loHex.length), utf16(u.groupValues[1]), cmap1, cmap2)
                    }
                } else {
                    val startHex = third.trim('<', '>')
                    val base = utf16(startHex)
                    if (base.isEmpty()) return@forEach
                    for (c in lo..hi) {
                        val last = base.last() + (c - lo)
                        put(code(c, loHex.length), base.dropLast(1) + last, cmap1, cmap2)
                    }
                }
            }
        }
    }

    private fun code(v: Int, hexLen: Int) = v.toString(16).padStart(hexLen, '0')

    private fun put(codeHex: String, text: String, cmap1: HashMap<Int, String>, cmap2: HashMap<Int, String>) {
        val v = codeHex.toIntOrNull(16) ?: return
        if (codeHex.length <= 2) cmap1[v] = text else cmap2[v] = text
    }

    private fun utf16(h: String): String {
        if (h.length < 4) return h.toIntOrNull(16)?.toChar()?.toString() ?: ""
        val sb = StringBuilder()
        var i = 0
        while (i + 4 <= h.length) {
            sb.append((h.substring(i, i + 4).toIntOrNull(16) ?: 0x20).toChar())
            i += 4
        }
        return sb.toString()
    }

    // ----------------------------------------------------------------- content

    private fun readContent(s: ByteArray, cmap1: Map<Int, String>, cmap2: Map<Int, String>, out: StringBuilder, maxChars: Int) {
        val strings = ArrayList<Pair<ByteArray, Boolean>>() // (bytes, was hex)
        var inArray = false
        val arrayParts = ArrayList<Any>() // ByteArray pieces and gaps (Double)
        var lastNumbers = ArrayList<Double>()
        var i = 0
        val n = s.size
        while (i < n && out.length < maxChars) {
            val c = s[i].toInt() and 0xff
            when {
                c == '('.code -> {
                    val (bytes, next) = literal(s, i + 1)
                    if (inArray) arrayParts.add(bytes) else strings.add(bytes to false)
                    i = next
                }
                c == '<'.code && i + 1 < n && s[i + 1].toInt() != '<'.code -> {
                    val close = indexOfByte(s, '>'.code.toByte(), i + 1)
                    if (close < 0) break
                    val bytes = hexBytes(String(s, i + 1, close - i - 1, Charsets.ISO_8859_1))
                    if (inArray) arrayParts.add(bytes to true) else strings.add(bytes to true)
                    i = close + 1
                }
                c == '['.code -> { inArray = true; arrayParts.clear(); i++ }
                c == ']'.code -> { inArray = false; i++ }
                c == '%'.code -> { while (i < n && s[i].toInt() != '\n'.code && s[i].toInt() != '\r'.code) i++ }
                isNumberStart(c) -> {
                    var j = i + 1
                    while (j < n && (isDigit(s[j].toInt()) || s[j].toInt() == '.'.code)) j++
                    val v = String(s, i, j - i, Charsets.ISO_8859_1).toDoubleOrNull()
                    if (v != null) { if (inArray) arrayParts.add(v) else lastNumbers.add(v) }
                    i = j
                }
                isLetter(c) || c == '\''.code || c == '"'.code -> {
                    var j = i + 1
                    if (isLetter(c)) while (j < n && (isLetter(s[j].toInt()) || s[j].toInt() == '*'.code)) j++
                    val op = String(s, i, j - i, Charsets.ISO_8859_1)
                    when (op) {
                        "Tj" -> strings.lastOrNull()?.let { append(out, decode(it.first, it.second, cmap1, cmap2)) }
                        "'", "\"" -> { newline(out); strings.lastOrNull()?.let { append(out, decode(it.first, it.second, cmap1, cmap2)) } }
                        "TJ" -> {
                            for (p in arrayParts) {
                                when (p) {
                                    is ByteArray -> append(out, decode(p, false, cmap1, cmap2))
                                    is Pair<*, *> -> append(out, decode(p.first as ByteArray, true, cmap1, cmap2))
                                    is Double -> if (p < -180) space(out)
                                }
                            }
                            arrayParts.clear()
                        }
                        "Td", "TD" -> {
                            val ty = lastNumbers.getOrNull(lastNumbers.size - 1) ?: 0.0
                            val tx = lastNumbers.getOrNull(lastNumbers.size - 2) ?: 0.0
                            if (kotlin.math.abs(ty) > 0.5) newline(out) else if (tx > 1) space(out)
                        }
                        "T*", "ET" -> newline(out)
                        "Tm" -> space(out)
                    }
                    strings.clear()
                    lastNumbers = ArrayList()
                    i = j
                }
                else -> i++
            }
        }
        newline(out)
    }

    /** A literal (string) with escapes and nested brackets; returns the bytes and the index after it. */
    private fun literal(s: ByteArray, from: Int): Pair<ByteArray, Int> {
        val out = ByteArrayOutputStream()
        var depth = 1
        var i = from
        while (i < s.size) {
            val c = s[i].toInt() and 0xff
            if (c == '\\'.code && i + 1 < s.size) {
                val e = s[i + 1].toInt() and 0xff
                i += 2
                when (e) {
                    'n'.code -> out.write('\n'.code)
                    'r'.code -> out.write('\r'.code)
                    't'.code -> out.write('\t'.code)
                    'b'.code, 'f'.code -> {}
                    '\r'.code, '\n'.code -> {}
                    in '0'.code..'7'.code -> {
                        var v = e - '0'.code
                        var k = 0
                        while (k < 2 && i < s.size && (s[i].toInt() and 0xff) in '0'.code..'7'.code) {
                            v = v * 8 + ((s[i].toInt() and 0xff) - '0'.code)
                            i++; k++
                        }
                        out.write(v and 0xff)
                    }
                    else -> out.write(e)
                }
                continue
            }
            if (c == '('.code) depth++
            if (c == ')'.code) {
                depth--
                if (depth == 0) return out.toByteArray() to i + 1
            }
            out.write(c)
            i++
        }
        return out.toByteArray() to i
    }

    private fun hexBytes(h: String): ByteArray {
        val clean = h.filter { it.isLetterOrDigit() }.let { if (it.length % 2 == 1) it + "0" else it }
        return ByteArray(clean.length / 2) { k -> (clean.substring(k * 2, k * 2 + 2).toIntOrNull(16) ?: 0).toByte() }
    }

    private fun decode(b: ByteArray, hex: Boolean, cmap1: Map<Int, String>, cmap2: Map<Int, String>): String {
        val sb = StringBuilder()
        // Two-byte font codes (Identity-H fonts) when the file has two-byte maps.
        if (cmap2.isNotEmpty() && b.size % 2 == 0 && (hex || cmap1.isEmpty())) {
            var hits = 0
            var k = 0
            while (k + 1 < b.size) {
                val code = ((b[k].toInt() and 0xff) shl 8) or (b[k + 1].toInt() and 0xff)
                val t = cmap2[code]
                if (t != null) { sb.append(t); hits++ }
                k += 2
            }
            if (hits * 2 >= b.size / 2) return sb.toString()
            sb.setLength(0)
        }
        // UTF-16 text strings (BOM FE FF).
        if (b.size >= 2 && (b[0].toInt() and 0xff) == 0xfe && (b[1].toInt() and 0xff) == 0xff) {
            return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        }
        for (x in b) {
            val v = x.toInt() and 0xff
            val t = cmap1[v]
            when {
                t != null -> sb.append(t)
                v in 32..126 || v >= 160 -> sb.append(v.toChar())
                v == 9 || v == 10 -> sb.append(' ')
            }
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ helpers

    private fun append(out: StringBuilder, t: String) {
        for (ch in t) if (ch == '\u0000') continue else out.append(if (Character.isISOControl(ch)) ' ' else ch)
    }

    private fun space(out: StringBuilder) {
        if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\n') out.append(' ')
    }

    private fun newline(out: StringBuilder) {
        if (out.isNotEmpty() && out.last() != '\n') {
            while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
            out.append('\n')
        }
    }

    private fun isDigit(c: Int) = c in '0'.code..'9'.code
    private fun isNumberStart(c: Int) = isDigit(c) || c == '-'.code || c == '+'.code || c == '.'.code
    private fun isLetter(c: Int) = c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code

    private fun indexOfByte(a: ByteArray, b: Byte, from: Int): Int {
        for (i in from until a.size) if (a[i] == b) return i
        return -1
    }

    private fun indexOf(a: ByteArray, pat: ByteArray, from: Int): Int {
        val first = pat[0]
        val last = a.size - pat.size
        var i = from
        outer@ while (i <= last) {
            if (a[i] != first) { i++; continue }
            for (k in 1 until pat.size) if (a[i + k] != pat[k]) { i++; continue@outer }
            return i
        }
        return -1
    }
}
