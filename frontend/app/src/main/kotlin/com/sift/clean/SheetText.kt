package com.sift.clean

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.InputStream
import java.io.StringReader
import java.math.BigDecimal
import java.math.MathContext
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/** Reads an Excel file (.xlsx) as rows of words. Plain Kotlin so it can be tested on a PC. */
object SheetText {
    private const val MAX_STRINGS = 4_000_000
    private val SHEET = Regex("""xl/worksheets/sheet\d+\.xml""")

    /** Read far enough. */
    internal class Enough : SAXException("enough")

    /** One line per row, cells apart with " | "; about [max] letters at most. */
    fun read(f: File, max: Int): String = ZipFile(f).use { z ->
        // A cell holds only the number of its word; the words are in a list of their own.
        val words = ArrayList<String>()
        z.getEntry("xl/sharedStrings.xml")?.let { e -> z.getInputStream(e).use { parse(it, Words(words)) } }
        val out = StringBuilder()
        for (name in z.entries().asSequence().map { it.name }.filter { SHEET.matches(it) }.sortedWith(compareBy({ it.length }, { it })).toList()) {
            if (out.length >= max) break
            if (out.isNotEmpty()) out.append('\n')
            z.getInputStream(z.getEntry(name)).use { parse(it, Rows(words, out, max)) }
        }
        out.toString()
    }

    internal fun parse(s: InputStream, h: Base) = try { SAXParserFactory.newInstance().newSAXParser().parse(s, h) } catch (_: Enough) {}

    internal abstract class Base : DefaultHandler() {
        protected val text = StringBuilder()
        protected var on = false
        abstract fun start(name: String, a: Attributes)
        abstract fun end(name: String)
        override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) = start(name(localName, qName), a)
        override fun endElement(uri: String?, localName: String?, qName: String?) = end(name(localName, qName))
        override fun characters(ch: CharArray, start: Int, length: Int) { if (on) text.append(ch, start, length) }
        /** Nothing outside the file is ever loaded. */
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
        private fun name(local: String?, q: String?) = (if (q.isNullOrEmpty()) local.orEmpty() else q).substringAfter(':')
    }

    internal class Words(private val out: MutableList<String>) : Base() {
        private var total = 0
        private var hint = false // how to read a Japanese word, not a part of it
        override fun start(name: String, a: Attributes) { when (name) { "si" -> text.setLength(0); "rPh" -> hint = true; "t" -> on = !hint } }
        override fun end(name: String) {
            when (name) {
                "t" -> on = false
                "rPh" -> hint = false
                "si" -> { out.add(text.toString()); total += text.length; if (total > MAX_STRINGS) throw Enough() }
            }
        }
    }

    private class Rows(private val words: List<String>, private val out: StringBuilder, private val max: Int) : Base() {
        private var type = ""
        private val row = ArrayList<String>()
        override fun start(name: String, a: Attributes) {
            when (name) {
                "row" -> row.clear()
                "c" -> { type = a.getValue("t") ?: ""; text.setLength(0) }
                "v", "t" -> on = true
            }
        }
        override fun end(name: String) {
            when (name) {
                "v", "t" -> on = false
                "c" -> value(text.toString().trim()).let { if (it.isNotBlank()) row.add(it) }
                "row" -> if (row.isNotEmpty()) { row.joinTo(out, " | ").append('\n'); if (out.length > max) throw Enough() }
            }
        }
        private fun value(v: String): String = when (type) {
            "s" -> v.toIntOrNull()?.let { words.getOrNull(it) }.orEmpty().trim()
            "b" -> if (v == "1") "TRUE" else "FALSE"
            // Excel saves 0.3 as 0.30000000000000004.
            "", "n" -> plain(v)
            else -> v
        }
    }

    internal fun plain(v: String): String = if (v.length < 14 && 'E' !in v) v else try { BigDecimal(v).round(MathContext(12)).stripTrailingZeros().toPlainString() } catch (_: NumberFormatException) { v }
}
