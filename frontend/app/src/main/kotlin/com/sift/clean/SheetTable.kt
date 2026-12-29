package com.sift.clean

import org.xml.sax.Attributes
import java.io.File
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.zip.ZipFile

/** One row of a table: its number in the file, the words of its cells, and which of them stand on the right (numbers). */
class SheetRow(val number: Int, val cells: Array<String?>, val right: BooleanArray)

/** [more]: the file has more rows than are shown. */
class Sheet(val rows: List<SheetRow>, val columns: Int, val more: Boolean)

/** A file with tables that is open for reading. */
abstract class Book(val names: List<String>) {
    /** Reads one sheet; takes a moment for a large one. */
    abstract fun read(i: Int): Sheet
}

/** The file cannot be shown; the message says why, for the person who opened it. */
class SheetProblem(message: String) : Exception(message)

/**
 * Reads the tables of Excel files (.xlsx and the old .xls), OpenDocument, CSV, and the web pages and XML
 * files many banks save as ".xls". What a file is, is told by what is in it, not by its name. Plain Kotlin
 * so it can be tested on a PC.
 */
object SheetTable {
    private const val MAX_ROWS = 5000
    private const val MAX_CELLS = 200_000
    private const val MAX_COLUMNS = 256
    private const val MAX_TEXT = 8_000_000
    private const val MAX_OLD = 60_000_000L

    /** [lakh]: numbers are grouped as in India (1,00,000), as Excel does it there. */
    fun open(f: File, lakh: Boolean = false): Book {
        val head = ByteArray(8)
        val n = RandomAccessFile(f, "r").use { it.read(head) }
        if (n <= 0) throw SheetProblem("This file is empty.")
        OfficeLock.Bare.read(f)?.let { return OldExcel.of(it["Workbook"] ?: throw SheetProblem("There is no table in this file."), lakh) }
        return when {
            head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> zipped(f, lakh)
            head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte() -> OldExcel.open(f, lakh, MAX_OLD)
            else -> words(f)
        }
    }

    /** Collects rows, and says when there are enough. */
    internal class Rows {
        val rows = ArrayList<SheetRow>()
        var columns = 0
        var more = false
        private var total = 0
        private val now = ArrayList<String?>()
        private val right = ArrayList<Boolean>()
        private var last = 0

        fun put(column: Int, text: String, number: Boolean) {
            if (column !in 0 until MAX_COLUMNS || text.isBlank()) return
            while (now.size <= column) { now.add(null); right.add(false) }
            now[column] = text.trim()
            right[column] = number
        }

        /** The row is complete; [number] counts from 1. False when no more are wanted. */
        fun end(number: Int = last + 1): Boolean {
            last = number
            if (now.isEmpty()) return true
            if (rows.size >= MAX_ROWS || total >= MAX_CELLS) { more = true; return false }
            rows.add(SheetRow(number, now.toTypedArray(), right.toBooleanArray()))
            columns = maxOf(columns, now.size)
            total += now.size
            now.clear()
            right.clear()
            return true
        }

        fun sheet() = Sheet(rows, columns, more)
    }

    /** "BC12" to 54. */
    internal fun column(ref: String): Int = ref.takeWhile { it in 'A'..'Z' }.fold(0) { n, c -> n * 26 + (c - 'A' + 1) } - 1

    /** 0 to "A", 27 to "AB". */
    fun letters(column: Int): String {
        val s = StringBuilder()
        var n = column + 1
        while (n > 0) { s.insert(0, 'A' + (n - 1) % 26); n = (n - 1) / 26 }
        return s.toString()
    }

    // ------------------------------------------------------------ .xlsx, .ods

    private fun zipped(f: File, lakh: Boolean): Book = ZipFile(f).use { z ->
        if (z.getEntry("xl/workbook.xml") != null) newExcel(f, z, lakh)
        else if (z.getEntry("content.xml") != null) openDocument(f)
        else if (z.getEntry("xl/workbook.bin") != null) throw SheetProblem("This is a binary Excel file (.xlsb), which Swift cannot read.")
        else throw SheetProblem("This is not an Excel file.")
    }

    private class Heard(private val heard: (String, Attributes) -> Unit) : SheetText.Base() {
        override fun start(name: String, a: Attributes) = heard(name, a)
        override fun end(name: String) {}
    }

    private fun newExcel(f: File, z: ZipFile, lakh: Boolean): Book {
        fun hear(entry: String, on: (String, Attributes) -> Unit) { z.getEntry(entry)?.let { e -> z.getInputStream(e).use { SheetText.parse(it, Heard(on)) } } }
        val found = ArrayList<Pair<String, String>>()
        var old = false
        hear("xl/workbook.xml") { name, a ->
            if (name == "workbookPr") old = a.getValue("date1904").let { it == "1" || it == "true" }
            if (name == "sheet" && (a.getValue("state") ?: "visible") == "visible") found.add((a.getValue("name") ?: "Sheet") to (a.getValue("r:id") ?: a.getValue("relationships:id") ?: ""))
        }
        val at = HashMap<String, String>()
        hear("xl/_rels/workbook.xml.rels") { name, a ->
            if (name == "Relationship") at[a.getValue("Id") ?: ""] = (a.getValue("Target") ?: "").let { if (it.startsWith("/")) it.drop(1) else "xl/$it" }
        }
        val sheets = found.map { (name, id) -> name to (at[id] ?: "") }.filter { it.second.contains("sheet", ignoreCase = true) && z.getEntry(it.second) != null }
        if (sheets.isEmpty()) throw SheetProblem("There is no table in this file.")
        // How numbers are written: 45123 can be a day.
        val codes = HashMap<Int, String>()
        val styles = ArrayList<Int>()
        var cells = false
        hear("xl/styles.xml") { name, a ->
            when (name) {
                "numFmt" -> codes[a.getValue("numFmtId")?.toIntOrNull() ?: -1] = a.getValue("formatCode") ?: ""
                "cellXfs" -> cells = true
                "cellStyles", "dxfs" -> cells = false
                "xf" -> if (cells) styles.add(a.getValue("numFmtId")?.toIntOrNull() ?: 0)
            }
        }
        val formats = styles.map { NumberLook.of(it, codes[it], old, lakh) }
        return object : Book(sheets.map { it.first }) {
            private val words by lazy {
                ArrayList<String>().also { l -> ZipFile(f).use { x -> x.getEntry("xl/sharedStrings.xml")?.let { e -> x.getInputStream(e).use { SheetText.parse(it, SheetText.Words(l)) } } } }
            }
            override fun read(i: Int): Sheet = ZipFile(f).use { x ->
                val out = Rows()
                x.getInputStream(x.getEntry(sheets[i].second)).use { SheetText.parse(it, Cells(words, formats, out)) }
                out.sheet()
            }
        }
    }

    private class Cells(private val words: List<String>, private val formats: List<NumberLook>, private val out: Rows) : SheetText.Base() {
        private var row = 0
        private var column = -1
        private var type = ""
        private var style = 0
        private var hint = false
        override fun start(name: String, a: Attributes) {
            when (name) {
                "row" -> { row = a.getValue("r")?.toIntOrNull() ?: (row + 1); column = -1 }
                "c" -> {
                    column = a.getValue("r")?.let { column(it) } ?: (column + 1)
                    type = a.getValue("t") ?: "n"
                    style = a.getValue("s")?.toIntOrNull() ?: 0
                    text.setLength(0)
                }
                "rPh" -> hint = true
                "v", "t" -> on = !hint
            }
        }
        override fun end(name: String) {
            when (name) {
                "v", "t" -> on = false
                "rPh" -> hint = false
                "c" -> {
                    val v = text.toString()
                    when (type) {
                        "s" -> out.put(column, v.trim().toIntOrNull()?.let { words.getOrNull(it) }.orEmpty(), false)
                        "b" -> out.put(column, if (v.trim() == "1") "TRUE" else "FALSE", false)
                        "n" -> v.trim().toDoubleOrNull()?.let { out.put(column, (formats.getOrNull(style) ?: NumberLook.PLAIN).show(it, v.trim()), true) }
                        else -> out.put(column, v, false)
                    }
                }
                "row" -> if (!out.end(row)) throw SheetText.Enough()
            }
        }
    }

    private fun openDocument(f: File): Book {
        val names = ArrayList<String>()
        fun run(h: SheetText.Base) = ZipFile(f).use { z -> z.getInputStream(z.getEntry("content.xml")).use { SheetText.parse(it, h) } }
        run(Heard { name, a -> if (name == "table") names.add(a.getValue("table:name") ?: "Sheet") })
        if (names.isEmpty()) throw SheetProblem("There is no table in this file.")
        return object : Book(names) {
            override fun read(i: Int): Sheet = Rows().also { run(OpenCells(i, it)) }.sheet()
        }
    }

    private class OpenCells(private val want: Int, private val out: Rows) : SheetText.Base() {
        private var table = -1
        private var row = 0
        private var column = 0
        private var times = 1
        private var rowTimes = 1
        private var number = false
        private var cell = false
        private var line = ArrayList<Triple<Int, String, Boolean>>()
        override fun start(name: String, a: Attributes) {
            if (name == "table") { table++; row = 0 }
            if (table != want) return
            when (name) {
                "table-row" -> { rowTimes = a.getValue("table:number-rows-repeated")?.toIntOrNull() ?: 1; column = 0; line = ArrayList() }
                "table-cell", "covered-table-cell" -> {
                    times = a.getValue("table:number-columns-repeated")?.toIntOrNull() ?: 1
                    number = (a.getValue("office:value-type") ?: "string") != "string"
                    text.setLength(0)
                    cell = true
                }
                "p" -> if (cell) { if (text.isNotEmpty()) text.append(' '); on = true }
                "s" -> if (on) text.append(" ".repeat((a.getValue("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 50)))
                "annotation" -> cell = false // a note on the cell, not its words
            }
        }
        override fun end(name: String) {
            if (table != want) return
            when (name) {
                "p" -> on = false
                "annotation" -> cell = true
                "table-cell", "covered-table-cell" -> {
                    if (text.isNotBlank()) for (k in 0 until minOf(times, MAX_COLUMNS)) line.add(Triple(column + k, text.toString(), number))
                    column += times
                    cell = false
                }
                "table-row" -> {
                    if (line.isNotEmpty()) for (k in 0 until rowTimes) {
                        line.forEach { (c, t, n) -> out.put(c, t, n) }
                        if (!out.end(row + k + 1)) throw SheetText.Enough()
                    }
                    row += rowTimes
                }
                "table" -> throw SheetText.Enough()
            }
        }
    }

    // ------------------------------------------------- text, web pages, XML

    private fun words(f: File): Book {
        val bytes = RandomAccessFile(f, "r").use { r -> ByteArray(minOf(r.length(), MAX_TEXT.toLong()).toInt()).also { r.readFully(it) } }
        val cut = f.length() > MAX_TEXT
        val s = decode(bytes)
        val start = s.take(4000).trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        if (start.startsWith("<")) {
            if ("schemas-microsoft-com:office:spreadsheet" in start) return excelXml(f)
            if (s.contains("<table", ignoreCase = true) || s.contains("<tr", ignoreCase = true)) return page(s, cut)
        }
        val out = Rows()
        val by = separator(s)
        var at = 0
        var column = 0
        val cell = StringBuilder()
        var open = false
        fun close() { val t = cell.toString(); out.put(column++, t, isNumber(t)); cell.setLength(0) }
        while (at < s.length) {
            val c = s[at++]
            when {
                open -> if (c != '"') cell.append(if (c == '\n' || c == '\r') ' ' else c) else if (at < s.length && s[at] == '"') { cell.append('"'); at++ } else open = false
                c == '"' && cell.isBlank() -> { cell.setLength(0); open = true }
                c == by -> close()
                c == '\n' -> { close(); column = 0; if (!out.end()) break }
                c == '\r' -> if (at >= s.length || s[at] != '\n') { close(); column = 0; if (!out.end()) break }
                c != '\uFEFF' && c != '\u0000' -> cell.append(c)
            }
        }
        if (!out.more) { close(); out.end() }
        out.more = out.more || cut
        if (out.rows.isEmpty()) throw SheetProblem("There is nothing in this file.")
        return Single(out.sheet())
    }

    private class Single(private val s: Sheet) : Book(listOf("")) { override fun read(i: Int) = s }

    private fun decode(b: ByteArray): String {
        if (b.size > 1 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, Charsets.UTF_16LE)
        if (b.size > 1 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, Charsets.UTF_16BE)
        val utf = String(b, Charsets.UTF_8)
        val bad = utf.count { it == '\uFFFD' }
        return if (bad > 1) String(b, charset("windows-1252")) else utf // one can be the cut at the end
    }

    /** What stands between the cells: the sign that is there equally often in the first lines. */
    private fun separator(s: String): Char {
        val lines = s.lineSequence().filter { it.isNotBlank() }.take(20).toList()
        return listOf(',', ';', '\t', '|').maxByOrNull { c ->
            val n = lines.map { l -> var q = false; l.count { x -> if (x == '"') q = !q; x == c && !q } }
            val most = n.groupingBy { it }.eachCount().filterKeys { it > 0 }.maxByOrNull { it.value }
            if (most == null) 0 else most.value * 1000 + minOf(most.key, 99)
        } ?: ','
    }

    private val NUMBER = Regex("""[-+(]?\s*[₹\$€£]?\s*[-+]?\d[\d,]*(\.\d+)?\s*[%)]?""")
    private fun isNumber(t: String) = t.length < 24 && NUMBER.matches(t.trim())

    private val TAG = Regex("""<[^>]*>""")
    private val PART = Regex("""<\s*(/?)\s*(tr|td|th|table|br|script|style)\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val SPAN = Regex("""colspan\s*=\s*["']?(\d+)""", RegexOption.IGNORE_CASE)
    private val ENTITY = Regex("""&(#x[0-9a-fA-F]{1,6}|#\d{1,7}|[a-zA-Z]{2,8});""")
    private val NAMED = mapOf("nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "rsquo" to "’", "ndash" to "–")

    private fun plainText(s: String): String = ENTITY.replace(TAG.replace(s, " ")) { m ->
        val e = m.groupValues[1]
        try {
            when {
                e.startsWith("#x") -> String(Character.toChars(e.drop(2).toInt(16)))
                e.startsWith("#") -> String(Character.toChars(e.drop(1).toInt()))
                else -> NAMED[e.lowercase(Locale.ROOT)] ?: m.value
            }
        } catch (_: IllegalArgumentException) { m.value }
    }.replace(Regex("""[\s\u00A0]+"""), " ").trim()

    /** The rows of all tables of a web page, below each other. */
    private fun page(s: String, cut: Boolean): Book {
        val out = Rows()
        var column = 0
        var from = -1
        var span = 1
        fun close(to: Int) { if (from >= 0) { val t = plainText(s.substring(from, to)); out.put(column, t, isNumber(t)); column += span; from = -1 } }
        for (m in PART.findAll(s)) {
            val end = m.groupValues[1].isNotEmpty()
            val name = m.groupValues[2].lowercase(Locale.ROOT)
            if (name == "tr" || name == "table") { close(m.range.first); if (column > 0) { column = 0; if (!out.end()) break } }
            if (name == "td" || name == "th") {
                close(m.range.first)
                if (!end) { from = m.range.last + 1; span = SPAN.find(m.groupValues[3])?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 100) ?: 1 }
            }
        }
        out.end()
        out.more = out.more || cut
        if (out.rows.isEmpty()) throw SheetProblem("There is no table in this file.")
        return Single(out.sheet())
    }

    /** Excel's own XML of 2003. */
    private fun excelXml(f: File): Book {
        val names = ArrayList<String>()
        f.inputStream().buffered().use { SheetText.parse(it, Heard { name, a -> if (name == "Worksheet") names.add(a.getValue("ss:Name") ?: "Sheet") }) }
        if (names.isEmpty()) throw SheetProblem("There is no table in this file.")
        return object : Book(names) {
            override fun read(i: Int): Sheet {
                val out = Rows()
                f.inputStream().buffered().use { SheetText.parse(it, XmlCells(i, out)) }
                return out.sheet()
            }
        }
    }

    private class XmlCells(private val want: Int, private val out: Rows) : SheetText.Base() {
        private var sheet = -1
        private var row = 0
        private var column = -1
        private var number = false
        override fun start(name: String, a: Attributes) {
            if (name == "Worksheet") sheet++
            if (sheet != want) return
            when (name) {
                "Row" -> { row = a.getValue("ss:Index")?.toIntOrNull() ?: (row + 1); column = -1 }
                "Cell" -> column = a.getValue("ss:Index")?.toIntOrNull()?.minus(1) ?: (column + 1)
                "Data" -> { number = a.getValue("ss:Type") == "Number"; text.setLength(0); on = true }
            }
        }
        override fun end(name: String) {
            if (sheet != want) return
            when (name) {
                "Data" -> { on = false; text.toString().let { out.put(column, if (number) SheetText.plain(it.trim()) else it.replace("T00:00:00.000", ""), number) } }
                "Row" -> if (!out.end(row)) throw SheetText.Enough()
                "Worksheet" -> throw SheetText.Enough()
            }
        }
    }
}

/** How a number is written in its cell, from Excel's format code: a day, a time, rupees, percent, decimals. */
class NumberLook private constructor(private val code: String?, private val old: Boolean, private val lakh: Boolean) {
    private val parts: List<String> = code?.let(::split).orEmpty()

    /** [raw]: the number as the file has it. */
    fun show(v: Double, raw: String = v.toString()): String {
        if (parts.isEmpty()) return general(v, raw)
        val part = pick(v)
        val bare = bare(part)
        if (bare.isEmpty() || bare.equals("general", ignoreCase = true) || bare == "@") return literal(part, general(if (parts.size > 1) Math.abs(v) else v, raw))
        if (isTime(part)) return try { moment(v, part) } catch (_: Exception) { general(v, raw) }
        if ('/' in bare || 'E' in bare || 'e' in bare) return general(v, raw)
        return number(v, part)
    }

    private fun general(v: Double, raw: String) = if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else SheetText.plain(raw)

    /** Positive; negative; zero. */
    private fun pick(v: Double): String = when {
        parts.any { CONDITION.containsMatchIn(it) } -> parts.firstOrNull { p -> CONDITION.find(p)?.let { holds(it, v) } ?: true } ?: parts.last()
        v < 0 && parts.size > 1 -> parts[1]
        v == 0.0 && parts.size > 2 -> parts[2]
        else -> parts[0]
    }

    private fun holds(m: MatchResult, v: Double): Boolean {
        val x = m.groupValues[2].toDoubleOrNull() ?: return true
        return when (m.groupValues[1]) { ">" -> v > x; ">=" -> v >= x; "<" -> v < x; "<=" -> v <= x; "=" -> v == x; else -> v != x }
    }

    private fun number(v: Double, part: String): String {
        val bare = bare(part)
        val percent = '%' in bare
        val own = parts.size > 1 && v < 0 && part !== parts[0] // that part has its own minus sign or brackets
        var x = BigDecimal.valueOf(if (percent) v * 100 else v)
        // A comma at the end divides by a thousand.
        val end = bare.dropLastWhile { it !in "0#?," }.let { b -> b.length - b.trimEnd(',').length }
        repeat(end) { x = x.divide(BigDecimal(1000)) }
        val tail = bare.substringAfter('.', "").takeWhile { it in "0#?," }.replace(",", "")
        x = x.setScale(tail.length, RoundingMode.HALF_UP)
        var s = x.abs().toPlainString()
        var i = tail.length
        while (i > 0 && tail[i - 1] != '0' && s.endsWith("0")) { s = s.dropLast(1); i-- }
        s = s.trimEnd('.')
        // Without a "0" in the format, a nought in front is not written: "-" stands alone for zero.
        val whole = s.substringBefore('.').let { if (it == "0" && '0' !in bare.substringBefore('.')) "" else it }
        val rest = s.substringAfter('.', "")
        val india = lakh || "\\,##" in part || "\",\"##" in part
        val commas = ',' in bare.substringBefore('.').trimEnd(',') || "\\," in part
        val out = (if (commas) group(whole, india) else whole.padStart(bare.substringBefore('.').count { it == '0' }, '0')) + if (rest.isEmpty()) "" else ".$rest"
        return (if (x.signum() < 0 && !own) "-" else "") + literal(part, out)
    }

    private fun group(s: String, india: Boolean): String {
        if (s.length <= 3) return s
        val first = s.dropLast(3)
        val step = if (india) 2 else 3
        return first.reversed().chunked(step).joinToString(",").reversed() + "," + s.takeLast(3)
    }

    /** The words of the format around the number: "₹", " kg", brackets. */
    private fun literal(part: String, number: String): String {
        val out = StringBuilder()
        var put = false
        var i = 0
        while (i < part.length) {
            val c = part[i++]
            when (c) {
                '"' -> { val e = part.indexOf('"', i).let { if (it < 0) part.length else it }; if (part.substring(i, e) != ",") out.append(part, i, e); i = e + 1 }
                '\\' -> if (i < part.length) { if (part[i] != ',') out.append(part[i]); i++ }
                '_', '*' -> i++
                '[' -> { val e = part.indexOf(']', i).let { if (it < 0) part.length else it }; if (part.startsWith("$", i)) out.append(part.substring(i + 1, e).substringBefore('-')); i = e + 1 }
                '0', '#', '?', '.', ',', '@' -> if (!put) { out.append(number); put = true }
                'G', 'g' -> if (part.regionMatches(i - 1, "General", 0, 7, ignoreCase = true)) { out.append(number); put = true; i += 6 } else out.append(c)
                else -> out.append(c)
            }
        }
        if (!put && bare(part).isNotEmpty()) out.append(number)
        return out.toString().trim()
    }

    // --------------------------------------------------------------- days

    private fun moment(v: Double, part: String): String {
        val elapsed = Regex("""\[(h+|m+|s+)\]""", RegexOption.IGNORE_CASE).find(part)
        val seconds = Math.round(v * 86400)
        // Excel thinks 1900 was a leap year.
        val t = (if (old) LocalDateTime.of(1904, 1, 1, 0, 0) else if (v < 60) LocalDateTime.of(1899, 12, 31, 0, 0) else LocalDateTime.of(1899, 12, 30, 0, 0)).plus(seconds, ChronoUnit.SECONDS)
        if (v < 0 || t.year > 9999) return SheetText.plain(v.toString())
        val half = Regex("""AM/PM|A/P""", RegexOption.IGNORE_CASE).containsMatchIn(part)
        val out = StringBuilder()
        var i = 0
        var last = ' '
        while (i < part.length) {
            val c = part[i]
            val low = c.lowercaseChar()
            if (c == '"') { val e = part.indexOf('"', i + 1).let { if (it < 0) part.length else it }; out.append(part, i + 1, e); i = e + 1; continue }
            if (c == '\\') { if (i + 1 < part.length) out.append(part[i + 1]); i += 2; continue }
            if (c == '_' || c == '*') { i += 2; continue }
            if (c == '[') {
                val e = part.indexOf(']', i).let { if (it < 0) part.length else it }
                if (elapsed != null && i == elapsed.range.first) {
                    out.append(when (elapsed.groupValues[1][0].lowercaseChar()) { 'h' -> seconds / 3600; 'm' -> seconds / 60; else -> seconds })
                    last = elapsed.groupValues[1][0].lowercaseChar()
                }
                i = e + 1
                continue
            }
            if (part.startsWith("AM/PM", i, ignoreCase = true)) { out.append(if (t.hour < 12) "AM" else "PM"); i += 5; continue }
            if (part.startsWith("A/P", i, ignoreCase = true)) { out.append(if (t.hour < 12) "A" else "P"); i += 3; continue }
            if (low !in "ymdhs") { if (c == '0' && last == 's') { i++; continue }; if (c == '.' && part.startsWith("0", i + 1) && last == 's') { i++; continue }; out.append(c); i++; continue }
            var n = 1
            while (i + n < part.length && part[i + n].lowercaseChar() == low) n++
            val two = { x: Int -> if (n >= 2) x.toString().padStart(2, '0') else x.toString() }
            out.append(when (low) {
                'y' -> if (n > 2) t.year.toString().padStart(4, '0') else (t.year % 100).toString().padStart(2, '0')
                'd' -> when { n > 3 -> DAYS[t.dayOfWeek.value - 1]; n == 3 -> DAYS[t.dayOfWeek.value - 1].take(3); else -> two(t.dayOfMonth) }
                'h' -> two(if (half) (t.hour + 11) % 12 + 1 else t.hour)
                's' -> two(t.second)
                // "m" is minutes after hours or before seconds, and else the month.
                else -> if (last == 'h' || Regex("""^[^a-z]*s""", RegexOption.IGNORE_CASE).containsMatchIn(part.substring(i + n))) two(t.minute)
                else when { n == 5 -> MONTHS[t.monthValue - 1].take(1); n == 4 -> MONTHS[t.monthValue - 1]; n == 3 -> MONTHS[t.monthValue - 1].take(3); else -> two(t.monthValue) }
            })
            last = low
            i += n
        }
        return out.toString().trim()
    }

    companion object {
        private val CONDITION = Regex("""\[(>=|<=|<>|>|<|=)\s*(-?[\d.]+)\]""")
        private val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        val PLAIN = NumberLook(null, old = false, lakh = false)

        /** The formats Excel has a number for instead of a code. */
        private val KNOWN = mapOf(
            1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 5 to "#,##0", 6 to "#,##0", 7 to "#,##0.00", 8 to "#,##0.00", 9 to "0%", 10 to "0.00%",
            14 to "dd-mm-yyyy", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss", 22 to "dd-mm-yyyy h:mm",
            37 to "#,##0;(#,##0)", 38 to "#,##0;(#,##0)", 39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;(#,##0.00)", 41 to "#,##0", 42 to "#,##0", 43 to "#,##0.00", 44 to "#,##0.00",
            45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss",
        )

        fun of(id: Int, code: String?, old: Boolean, lakh: Boolean): NumberLook {
            val c = code ?: KNOWN[id]
            return if (c == null || c.equals("General", ignoreCase = true)) PLAIN else NumberLook(c, old, lakh)
        }

        /** The parts of a code, which stand between semicolons. */
        private fun split(code: String): List<String> {
            val out = ArrayList<String>()
            val now = StringBuilder()
            var quoted = false
            var i = 0
            while (i < code.length) {
                val c = code[i++]
                if (c == '\\' && !quoted && i < code.length) { now.append(c).append(code[i++]); continue }
                if (c == '"') quoted = !quoted
                if (c == ';' && !quoted) { out.add(now.toString()); now.setLength(0) } else now.append(c)
            }
            out.add(now.toString())
            return out
        }

        private val NOT_BARE = Regex(""""[^"]*"|\\.|_.|\*.|\[[^\]]*\]""")
        /** A part without its literal words. */
        private fun bare(part: String) = NOT_BARE.replace(part, "").trim()

        private fun isTime(part: String): Boolean {
            if (Regex("""\[(h+|m+|s+)\]""", RegexOption.IGNORE_CASE).containsMatchIn(part)) return true
            val b = bare(part).replace(Regex("general", RegexOption.IGNORE_CASE), "")
            return b.any { it.lowercaseChar() in "ymdhs" }
        }
    }
}
