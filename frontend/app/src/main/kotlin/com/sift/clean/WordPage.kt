package com.sift.clean

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.InputStream
import java.io.StringReader
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/** One tag of an XML file with everything in it. Tags of formulas keep their "m:". */
internal class Node(val name: String, private val at: Map<String, String>) {
    val kids = ArrayList<Node>(2)
    var text = ""
    operator fun get(n: String): Node? = kids.firstOrNull { it.name == n }
    fun a(k: String): String? = at[k]
    /** Most settings of Word are one tag with one value. */
    val v: String? get() = at["val"]
    /** "<b/>" is yes, "<b val=0/>" is no. */
    val yes: Boolean get() = at["val"].let { it == null || it == "1" || it == "true" || it == "on" }
    fun deep(n: String): Node? { for (k in kids) { if (k.name == n) return k; k.deep(n)?.let { return it } }; return null }

    companion object {
        /** Reads a file; with [each], the parts of the tag [of] are handed over one by one and not kept. */
        fun read(s: InputStream, of: String = "", each: ((Node) -> Unit)? = null): Node {
            val top = Node("", emptyMap())
            val open = ArrayList<Node>().apply { add(top) }
            val text = StringBuilder()
            val h = object : DefaultHandler() {
                private fun name(l: String?, q: String?) = (if (q.isNullOrEmpty()) l.orEmpty() else q).let { if (it.startsWith("m:")) it else it.substringAfter(':') }
                override fun startElement(uri: String?, l: String?, q: String?, a: Attributes) {
                    val m = HashMap<String, String>(a.length * 2)
                    for (i in 0 until a.length) { val k = a.getQName(i).ifEmpty { a.getLocalName(i) }; m[if (k.startsWith("r:") || k.startsWith("xml:") || k.startsWith("o:")) k else k.substringAfter(':')] = a.getValue(i) }
                    val n = Node(name(l, q), m)
                    if (open.size > 400) throw SheetText.Enough()
                    open.last().kids.add(n)
                    open.add(n)
                    text.setLength(0)
                }
                override fun endElement(uri: String?, l: String?, q: String?) {
                    val n = open.removeAt(open.size - 1)
                    if (n.kids.isEmpty() && text.isNotEmpty()) n.text = text.toString()
                    text.setLength(0)
                    if (each != null && open.last().name == of) { open.last().kids.clear(); each(n) }
                }
                override fun characters(c: CharArray, start: Int, length: Int) { text.append(c, start, length) }
                /** Nothing outside the file is ever loaded. */
                override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
            }
            try { SAXParserFactory.newInstance().newSAXParser().parse(s, h) } catch (_: SheetText.Enough) {}
            return top.kids.firstOrNull() ?: top
        }
    }
}

/** What a document looks like, as a page for Android's own web view. Nothing in it is a script. */
class Paper(private val body: String, private val css: String, /** In CSS pixels. */ val width: Int) {
    /** [top] and [bottom]: room for the bars of the viewer, in the same pixels. */
    fun page(top: Int, bottom: Int): String =
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=$width,maximum-scale=10\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src $HOME data:; style-src 'unsafe-inline'\"><style>$BASE$css</style></head>" +
            "<body style=\"padding:${top}px 0 ${bottom}px\">$body</body></html>"

    companion object {
        /** No such place exists; the pictures of the document are handed over by this name. */
        const val HOME = "https://document.invalid/"
        private const val BASE = "html{-webkit-text-size-adjust:none}body{margin:0;background:#000;color:#000;overflow-wrap:break-word}" +
            ".page{position:relative;z-index:0;background:#fff;margin:0 auto 10px;display:flex;flex-direction:column;box-sizing:border-box}" +
            ".bd{flex:1 0 auto}.ft{display:flex;flex-direction:column;justify-content:flex-end}" +
            ".p{white-space:pre-wrap}.n,.x{display:inline-block;text-indent:0;white-space:pre-wrap}.fl{display:flex;text-indent:0;align-items:baseline;text-align:left}.fl>span{min-width:0}.g{flex:1 1 0;min-width:4pt!important;align-self:stretch}" +
            "table{border-collapse:collapse;border-spacing:0}td{vertical-align:top;box-sizing:border-box}img{vertical-align:baseline}" +
            ".at{position:relative;display:inline-block;width:0;height:0;text-indent:0}.no{display:inline-flex;align-items:center;justify-content:center;background:#f1f3f6;color:#5b6470;font:10pt sans-serif;text-indent:0;box-sizing:border-box;border:1px solid #d5dae1;white-space:normal}" +
            ".fr{display:inline-flex;flex-direction:column;vertical-align:middle;text-align:center;text-indent:0}.fr>span:first-child{border-bottom:1px solid}a{color:inherit;text-decoration:none}" +
            ".more{padding:12pt;text-align:center;color:#5b6470;font:12pt sans-serif}"

        fun esc(s: String): String {
            if (s.none { it == '<' || it == '>' || it == '&' || it == '"' || it < ' ' }) return s
            val o = StringBuilder(s.length + 16)
            for (c in s) when (c) { '<' -> o.append("&lt;"); '>' -> o.append("&gt;"); '&' -> o.append("&amp;"); '"' -> o.append("&quot;"); else -> if (c >= ' ' || c == '\n' || c == '\t') o.append(c) }
            return o.toString()
        }

        /** 12.345 to "12.35", 3.0 to "3". */
        fun n(x: Float): String {
            if (x.isNaN() || x.isInfinite()) return "0"
            val h = Math.round(x.coerceIn(-1e6f, 1e6f) * 100)
            val s = StringBuilder()
            if (h < 0) s.append('-')
            val a = Math.abs(h)
            s.append(a / 100)
            if (a % 100 != 0) s.append('.').append((a % 100).toString().padStart(2, '0').trimEnd('0'))
            return s.toString()
        }

        fun px(pt: Float) = Math.round(pt * 96 / 72)

        /** The fonts of Word are not on a phone; the nearest kind is taken. */
        fun font(name: String): String {
            val f = name.lowercase(Locale.ROOT)
            return when {
                listOf("courier", "consolas", "mono", "typewriter", "lucida console").any { it in f } -> "monospace"
                listOf("comic", "script", "handwriting", "chancery").any { it in f } -> "cursive"
                "sans" in f -> "sans-serif"
                listOf("times", "roman", "cambria", "georgia", "garamond", "book", "palatino", "serif", "century", "baskerville", "caslon", "constantia", "mangal", "kokila", "utsaah").any { it in f } -> "serif"
                "narrow" in f || "condensed" in f || "impact" in f -> "sans-serif-condensed,sans-serif"
                else -> "sans-serif"
            }
        }

        /** The signs of the fonts Symbol and Wingdings, as letters every font has. */
        fun sign(font: String, c: Char): String {
            val f = font.lowercase(Locale.ROOT)
            val k = c.code.let { if (it in 0xF000..0xF0FF) it - 0xF000 else it }
            if ("wingdings 2" in f) return mapOf(0x50 to "✓", 0x4F to "✗", 0x52 to "☑", 0x51 to "☒", 0x54 to "☒", 0xA3 to "☐", 0x97 to "●")[k] ?: "•"
            if ("wingding" in f) return WING[k] ?: "•"
            if ("webdings" in f) return mapOf(0x61 to "✓", 0x72 to "✗", 0x63 to "☐", 0x67 to "■", 0x6E to "●")[k] ?: "•"
            if (k in 'a'.code..'z'.code) return "αβχδεφγηιϕκλμνοπθρστυϖωξψζ"[k - 'a'.code].toString()
            if (k in 'A'.code..'Z'.code) return "ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ"[k - 'A'.code].toString()
            return SYMBOL[k] ?: if (k in 0x20..0x7E) k.toChar().toString() else "•"
        }

        fun signs(font: String): Boolean = font.lowercase(Locale.ROOT).let { it == "symbol" || "wingding" in it || "webdings" in it }

        private val WING = mapOf(
            0x20 to " ", 0x21 to "✏", 0x22 to "✂", 0x28 to "☎", 0x29 to "✆", 0x2A to "✉", 0x2B to "✉", 0x45 to "☜", 0x46 to "☞", 0x47 to "☝", 0x48 to "☟", 0x4A to "☺", 0x4C to "☹", 0x6C to "●", 0x6D to "❍",
            0x6E to "■", 0x6F to "☐", 0x70 to "❐", 0x71 to "❑", 0x72 to "❒", 0x73 to "⬧", 0x74 to "⧫", 0x75 to "◆", 0x76 to "❖", 0x77 to "⬥", 0x9F to "•", 0xA1 to "○", 0xA4 to "◉", 0xA7 to "▪", 0xA8 to "☐", 0xAB to "★",
            0xD8 to "➢", 0xDC to "➲", 0xDF to "←", 0xE0 to "→", 0xE1 to "↑", 0xE2 to "↓", 0xE8 to "➔", 0xF0 to "⇨", 0xFB to "✗", 0xFC to "✓", 0xFD to "☒", 0xFE to "☑",
        )
        private val SYMBOL = mapOf(
            0xA3 to "≤", 0xA5 to "∞", 0xAB to "↔", 0xAC to "←", 0xAD to "↑", 0xAE to "→", 0xAF to "↓", 0xB0 to "°", 0xB1 to "±", 0xB3 to "≥", 0xB4 to "×", 0xB5 to "∝", 0xB6 to "∂", 0xB7 to "•", 0xB8 to "÷",
            0xB9 to "≠", 0xBA to "≡", 0xBB to "≈", 0xBC to "…", 0xC7 to "∩", 0xC8 to "∪", 0xCE to "∈", 0xD0 to "∠", 0xD1 to "∇", 0xD2 to "®", 0xD3 to "©", 0xD4 to "™", 0xD5 to "∏", 0xD6 to "√", 0xD7 to "⋅", 0xDE to "⇒", 0xE5 to "∑", 0xF2 to "∫",
        )
    }
}

/**
 * Word files (.docx) as they look in Word: fonts, headings, lists, tables, pictures, headers and page breaks.
 * Plain Kotlin so it can be tested on a PC.
 */
object WordPage {
    /** The file has no text of Word in it. */
    class NotWord : Exception("not a Word file")

    fun read(f: File): Paper = ZipFile(f).use { WordFile(it).paper() }

    /** A picture of the file by its name in the page; null when there is none. */
    fun picture(f: File, path: String): ByteArray? = try {
        ZipFile(f).use { z -> z.entries().asSequence().firstOrNull { norm(it.name) == path && it.size < 80_000_000 }?.let { e -> z.getInputStream(e).use { it.readBytes() } } }
    } catch (_: java.io.IOException) { null }

    internal fun norm(s: String): String {
        val out = ArrayList<String>()
        for (p in s.replace('\\', '/').split('/')) if (p == "..") { if (out.isNotEmpty()) out.removeAt(out.size - 1) } else if (p.isNotEmpty() && p != ".") out.add(p)
        return out.joinToString("/").lowercase(Locale.ROOT)
    }
}

private typealias Look = Map<String, String>

/** Reads one .docx. All lengths are in points. */
internal class WordFile(private val z: ZipFile) {
    private class Rel(val to: String, val outside: Boolean, val type: String)
    private class Style(val type: String, val on: String?, val p: Look, val r: Look, val node: Node)
    private class Level(val node: Node) {
        val start = node["start"]?.v?.toIntOrNull() ?: 1
        val format = node["numFmt"]?.v ?: "decimal"
        val text = node["lvlText"]?.v ?: ""
        val then = node["suff"]?.v ?: "tab"
        val style = node["pStyle"]?.v
        val legal = node["isLgl"]?.yes == true
    }
    private class Num(val kind: String, val starts: Map<Int, Int>, val own: Map<Int, Level>)
    private class Section(
        val w: Float, val h: Float, val l: Float, val r: Float, val t: Float, val b: Float, val head: Float, val foot: Float, val columns: Int, val gap: Float,
        val follows: Boolean, val refs: Map<String, String>, val first: Boolean,
    ) { val wide: Float get() = maxOf(20f, w - l - r) }

    private val parts = HashMap<String, ZipEntry>()
    private val main: String
    private val rels: Map<String, Rel>
    private val styles = HashMap<String, Style>()
    private var normal: String? = null
    private var plainTable: String? = null
    private var base: Look = emptyMap()
    private var baseP: Look = emptyMap()
    private val fonts = HashMap<String, String>()
    private val colors = HashMap<String, String>()
    private val levels = HashMap<String, Map<Int, Level>>()
    private val linked = HashMap<String, String>()
    private val nums = HashMap<String, Num>()
    private var tabStop = 36f
    private var evenHeads = false

    private val sections = ArrayList<Section>()
    private var section = 0
    private val now: Section get() = sections[minOf(section, sections.size - 1)]

    init {
        for (e in z.entries()) parts[WordPage.norm(e.name)] = e
        main = links("").values.firstOrNull { it.type.endsWith("/officeDocument") && it.to in parts }?.to ?: parts.keys.firstOrNull { it.startsWith("word/document") && it.endsWith(".xml") } ?: throw WordPage.NotWord()
        rels = links(main)
        fun part(type: String) = rels.values.firstOrNull { it.type.endsWith("/$type") }?.to?.let(::node)
        part("theme")?.let(::theme)
        part("styles")?.let(::styles)
        part("numbering")?.let(::numbers)
        part("settings")?.let { s -> tabStop = len(s["defaultTabStop"]?.v)?.takeIf { it > 1 } ?: 36f; evenHeads = s["evenAndOddHeaders"]?.yes == true }
    }

    private fun node(name: String): Node? = parts[name]?.let { e -> z.getInputStream(e).use { Node.read(it) } }

    private fun links(of: String): Map<String, Rel> {
        val dir = if (of.isEmpty()) "" else of.substringBeforeLast('/', "")
        val n = node(WordPage.norm("$dir/_rels/${of.substringAfterLast('/')}.rels")) ?: return emptyMap()
        return n.kids.filter { it.name == "Relationship" }.associate { r ->
            val to = r.a("Target") ?: ""
            val out = r.a("TargetMode") == "External"
            (r.a("Id") ?: "") to Rel(if (out) to else WordPage.norm(if (to.startsWith("/")) to else "$dir/$to"), out, r.a("Type") ?: "")
        }
    }

    /** "240" are twentieths of a point; newer files may write "12pt". */
    private fun len(s: String?, per: Float = 20f): Float? {
        if (s.isNullOrEmpty()) return null
        fun cut(n: Int) = s.dropLast(n).toFloatOrNull()
        return when { s.endsWith("pt") -> cut(2); s.endsWith("in") -> cut(2)?.times(72); s.endsWith("cm") -> cut(2)?.times(28.3465f); s.endsWith("mm") -> cut(2)?.times(2.83465f); s.endsWith("pc") -> cut(2)?.times(12); else -> s.toFloatOrNull()?.div(per) }
    }

    private fun emu(s: String?): Float = (s?.toDoubleOrNull() ?: 0.0).let { (it / 12700).toFloat() }

    // --------------------------------------------------------------- styles

    private fun theme(t: Node) {
        val e = t["themeElements"] ?: return
        for (c in e["clrScheme"]?.kids.orEmpty()) c.kids.firstOrNull()?.let { x -> (x.a("lastClr") ?: x.v)?.let { colors[c.name] = it } }
        for ((k, n) in listOf("major" to "majorFont", "minor" to "minorFont")) e["fontScheme"]?.get(n)?.get("latin")?.a("typeface")?.takeIf { it.isNotEmpty() }?.let { fonts[k] = it }
    }

    private fun styles(s: Node) {
        s["docDefaults"]?.let { d ->
            d["rPrDefault"]?.get("rPr")?.let { base = letters(it) }
            d["pPrDefault"]?.get("pPr")?.let { baseP = paragraph(it) }
        }
        for (x in s.kids) if (x.name == "style") {
            val id = x.a("styleId") ?: continue
            val type = x.a("type") ?: "paragraph"
            styles[id] = Style(type, x["basedOn"]?.v, x["pPr"]?.let(::paragraph).orEmpty(), x["rPr"]?.let(::letters).orEmpty(), x)
            if (x.a("default").let { it == "1" || it == "true" }) { if (type == "paragraph") normal = id; if (type == "table") plainTable = id }
        }
    }

    private val chains = HashMap<String, List<Style>>()
    /** The style with those it is based on, the most general first. */
    private fun chain(id: String?): List<Style> = if (id == null) emptyList() else chains.getOrPut(id) {
        val l = ArrayList<Style>()
        var s = styles[id]
        while (s != null && l.size < 30 && s !in l) { l.add(s); s = s.on?.let { styles[it] } }
        l.reversed()
    }

    private operator fun Look.plus(o: Look): Look {
        if (o.isEmpty()) return this
        if (isEmpty()) return o
        val m = HashMap(this)
        m.putAll(o)
        val a = this["tabs"]
        val b = o["tabs"]
        if (a != null && b != null) m["tabs"] = "$a $b"
        // Of the indent at the first line only one of the two counts.
        return m
    }

    private val lettersOf = HashMap<String, Look>()
    private fun lettersOf(id: String?): Look = if (id == null) emptyMap() else lettersOf.getOrPut(id) { chain(id).fold(emptyMap()) { m, s -> m.plus(s.r) } }

    private fun letters(r: Node): Look {
        if (r.kids.isEmpty()) return emptyMap()
        val m = HashMap<String, String>()
        for (k in r.kids) when (k.name) {
            "b", "i", "strike", "dstrike", "caps", "smallCaps", "vanish" -> m[k.name] = if (k.yes) "1" else ""
            "u" -> m["u"] = (k.v ?: "single").let { if (it == "none") "" else it }
            "color" -> m["color"] = color(k.v) ?: ""
            "sz" -> len(k.v, 2f)?.let { m["sz"] = it.toString() }
            "highlight" -> m["hl"] = MARKS[k.v] ?: ""
            "shd" -> m["shd"] = fill(k) ?: ""
            "vertAlign" -> m["va"] = k.v ?: ""
            "position" -> len(k.v, 2f)?.let { m["pos"] = it.toString() }
            "spacing" -> len(k.v)?.let { m["sp"] = it.toString() }
            "rtl" -> m["rtl"] = if (k.yes) "1" else ""
            "rFonts" -> {
                val theme = k.a("asciiTheme") ?: k.a("hAnsiTheme")
                (theme?.let { fonts[if (it.startsWith("major")) "major" else "minor"] } ?: k.a("ascii") ?: k.a("hAnsi") ?: k.a("cs"))?.let { m["font"] = it }
            }
            "rStyle" -> m["style"] = k.v ?: ""
        }
        return m
    }

    private fun color(s: String?): String? = when { s == null -> null; s == "auto" -> ""; s.length == 6 && s.all { Character.digit(it, 16) >= 0 } -> "#$s"; else -> null }
    /** The colour behind something; patterns of black are shown as a grey. */
    private fun fill(k: Node): String? {
        val back = color(k.a("fill"))
        val dots = k.v?.takeIf { it.startsWith("pct") }?.drop(3)?.toIntOrNull()
        if (k.v == "solid") return color(k.a("color"))?.ifEmpty { "#000000" }
        return if (back.isNullOrEmpty() && dots != null) (255 - dots * 255 / 100).coerceIn(0, 255).let { String.format(Locale.ROOT, "#%02x%02x%02x", it, it, it) } else back
    }
    private fun dark(c: String?): Boolean = c != null && c.length == 7 && (1..5 step 2).map { c.substring(it, it + 2).toInt(16) }.let { (r, g, b) -> r * 299 + g * 587 + b * 114 < 110_000 }

    private fun paragraph(p: Node): Look {
        if (p.kids.isEmpty()) return emptyMap()
        val m = HashMap<String, String>()
        for (k in p.kids) when (k.name) {
            "jc" -> m["jc"] = k.v ?: ""
            "ind" -> {
                len(k.a("left") ?: k.a("start"))?.let { m["left"] = it.toString() }
                len(k.a("right") ?: k.a("end"))?.let { m["right"] = it.toString() }
                (len(k.a("hanging"))?.let { -it } ?: len(k.a("firstLine")))?.let { m["first"] = it.toString() }
            }
            "spacing" -> {
                fun auto(x: String) = k.a(x).let { it == "1" || it == "true" || it == "on" }
                (if (auto("beforeAutospacing")) 14f else len(k.a("before")))?.let { m["before"] = it.toString() }
                (if (auto("afterAutospacing")) 14f else len(k.a("after")))?.let { m["after"] = it.toString() }
                k.a("line")?.let { l -> m["line"] = when (k.a("lineRule") ?: "auto") { "exact" -> "=" + len(l); "atLeast" -> ">" + len(l); else -> "*" + (l.toFloatOrNull() ?: 240f) / 240 } }
            }
            "shd" -> m["shd"] = fill(k) ?: ""
            "pBdr" -> for (s in k.kids) if (s.name in SIDES) m["bd-" + s.name] = line(s) + " " + Paper.n(s.a("space")?.toFloatOrNull() ?: 0f)
            "tabs" -> m["tabs"] = k.kids.filter { it.name == "tab" }.joinToString(" ") { "${len(it.a("pos")) ?: 0f}:${it.v ?: "left"}:${it.a("leader") ?: "none"}" }
            "numPr" -> { k["numId"]?.v?.let { m["num"] = it }; k["ilvl"]?.v?.let { m["lvl"] = it } }
            "pageBreakBefore" -> m["new"] = if (k.yes) "1" else ""
            "contextualSpacing" -> m["near"] = if (k.yes) "1" else ""
            "bidi" -> m["bidi"] = if (k.yes) "1" else ""
        }
        return m
    }

    /** A line around something, as CSS. */
    private fun line(s: Node): String {
        val kind = when (s.v ?: "none") { "nil", "none" -> return "none"; "double", "triple", "thinThickSmallGap", "thickThinSmallGap" -> "double"; "dotted" -> "dotted"; "dashed", "dashSmallGap", "dotDash", "dotDotDash" -> "dashed"; else -> "solid" }
        val w = ((s.a("sz")?.toFloatOrNull() ?: 4f) / 8).coerceIn(0.75f, 6f).let { if (kind == "double") maxOf(2.25f, it * 3) else it }
        return "${Paper.n(w)}pt $kind ${color(s.a("color"))?.ifEmpty { "#000" } ?: "#000"}"
    }

    // --------------------------------------------------------------- numbers

    private fun numbers(n: Node) {
        for (k in n.kids) when (k.name) {
            "abstractNum" -> {
                val id = k.a("abstractNumId") ?: continue
                levels[id] = k.kids.filter { it.name == "lvl" }.associate { (it.a("ilvl")?.toIntOrNull() ?: 0) to Level(it) }
                k["numStyleLink"]?.v?.let { linked[id] = it }
            }
            "num" -> nums[k.a("numId") ?: continue] = Num(
                k["abstractNumId"]?.v ?: "",
                k.kids.filter { it.name == "lvlOverride" }.mapNotNull { o -> o["startOverride"]?.v?.toIntOrNull()?.let { (o.a("ilvl")?.toIntOrNull() ?: 0) to it } }.toMap(),
                k.kids.filter { it.name == "lvlOverride" }.mapNotNull { o -> o["lvl"]?.let { (o.a("ilvl")?.toIntOrNull() ?: 0) to Level(it) } }.toMap(),
            )
        }
    }

    /** Lists that take their look from a style are described there. */
    private fun kind(n: Num): String = linked[n.kind]?.let { s -> chain(s).lastOrNull()?.p?.get("num")?.let { nums[it]?.kind } } ?: n.kind
    private fun level(n: Num, l: Int): Level? = n.own[l] ?: levels[kind(n)]?.get(l)

    private val counts = HashMap<String, IntArray>()
    private val begun = HashSet<String>()

    /** The number of the next paragraph of a list: "1.", "a)", "•". */
    private fun count(id: String, n: Num, l: Int, lv: Level): String {
        val c = counts.getOrPut(kind(n)) { IntArray(10) { Int.MIN_VALUE } }
        if (begun.add(id)) for ((k, s) in n.starts) if (k in 0..8) { c[k] = s - 1; for (j in k + 1..8) c[j] = Int.MIN_VALUE }
        c[l] = if (c[l] == Int.MIN_VALUE) lv.start else c[l] + 1
        for (j in l + 1..8) c[j] = Int.MIN_VALUE
        if (lv.format == "none" && '%' in lv.text) return ""
        if (lv.format == "bullet") return lv.text
        return Regex("%(\\d)").replace(lv.text) { m ->
            val k = m.groupValues[1].toInt() - 1
            val of = level(n, k)
            val v = if (k !in 0..8) 0 else if (c[k] == Int.MIN_VALUE) of?.start ?: 1 else c[k]
            Regex.escapeReplacement(written(v, if (lv.legal) "decimal" else of?.format ?: "decimal")).replace("\\", "")
        }
    }

    // ----------------------------------------------------------- the document

    private val out = ArrayList<Pair<Section, StringBuilder>>()
    /** Which page of its section a page is, for the first page's own header. */
    private val places = ArrayList<Int>()
    private val css = LinkedHashMap<String, String>()
    private val notes = ArrayList<String>()
    private var letters = 0
    private var cut = false

    private fun cls(s: String): String = css.getOrPut(s) { "c${css.size}" }

    fun paper(): Paper {
        val e = parts[main] ?: throw WordPage.NotWord()
        // How large the pages are stands behind them, so it is read first.
        var any = false
        var last: Node? = null
        z.getInputStream(e).use { s ->
            Node.read(s, "body") { n ->
                any = true
                if (n.name == "sectPr") last = n else n["pPr"]?.get("sectPr")?.let { sections.add(section(it)) }
            }
        }
        if (!any) throw WordPage.NotWord()
        sections.add(section(last))
        var pages = ArrayList<StringBuilder>().apply { add(StringBuilder()) }
        lateinit var flow: Flow
        fun end() {
            val s = now
            pages[pages.size - 1] = flow.out
            for ((i, p) in pages.withIndex()) {
                val body = if (s.columns > 1) StringBuilder("<div style=\"column-count:${s.columns};column-gap:${Paper.n(s.gap)}pt\">").append(p).append("</div>") else p
                if (i == 0 && s.follows && out.isNotEmpty() && out.last().first.w == s.w) out.last().second.append(body) else { out.add(s to body); places.add(i) }
            }
        }
        flow = Flow(rels, emptyMap(), emptyMap(), 0) { pages[pages.size - 1] = flow.out; flow.out = StringBuilder(); pages.add(flow.out) }
        z.getInputStream(e).use { s ->
            Node.read(s, "body") { n ->
                if (cut || n.name == "sectPr") return@read
                flow.block(n)
                if (n["pPr"]?.get("sectPr") != null) {
                    end()
                    section++
                    pages = ArrayList<StringBuilder>().apply { add(StringBuilder()) }
                    flow.out = StringBuilder()
                    flow.after = 0f
                }
                if (letters > MOST) cut = true
            }
        }
        end()
        while (out.size > 1 && out.last().second.isEmpty()) { out.removeAt(out.size - 1); places.removeAt(places.size - 1) }
        if (notes.isNotEmpty()) out.last().second.append("<div style=\"width:140pt;border-top:.75pt solid #000;margin-top:14pt\"></div>").append(notes.joinToString(""))
        if (cut) out.last().second.append("<div class=more>This is only the first part. Tap Open for the rest.</div>")
        val html = StringBuilder()
        for ((i, p) in out.withIndex()) {
            val (s, body) = p
            fun part(what: String): String {
                val kind = if (s.first && places[i] == 0) "first" else if (evenHeads && i % 2 == 1) "even" else "default"
                // A section without its own has the one of the section before.
                val from = sections.subList(0, sections.indexOf(s) + 1).asReversed()
                val id = from.firstNotNullOfOrNull { it.refs["$what-$kind"] } ?: return ""
                return edge(id, s).replace(PAGE, "${i + 1}").replace(PAGES, "${out.size}")
            }
            html.append("<div class=page style=\"width:${Paper.n(s.w)}pt;min-height:${Paper.n(s.h)}pt\">")
                .append("<div style=\"box-sizing:border-box;min-height:${Paper.n(s.t)}pt;padding:${Paper.n(s.head)}pt ${Paper.n(s.r)}pt 0 ${Paper.n(s.l)}pt\">").append(part("header")).append("</div>")
                .append("<div class=bd style=\"padding:0 ${Paper.n(s.r)}pt 0 ${Paper.n(s.l)}pt\">").append(body.toString().replace(PAGE, "${i + 1}").replace(PAGES, "${out.size}")).append("</div>")
                .append("<div class=ft style=\"box-sizing:border-box;min-height:${Paper.n(s.b)}pt;padding:0 ${Paper.n(s.r)}pt ${Paper.n(s.foot)}pt ${Paper.n(s.l)}pt\">").append(part("footer")).append("</div></div>")
        }
        return Paper(html.toString(), css.entries.joinToString("") { ".${it.value}{${it.key}}" }, Paper.px(out.maxOf { it.first.w }))
    }

    private val edges = HashMap<String, String>()
    /** A header or footer. */
    private fun edge(id: String, s: Section): String = edges.getOrPut("$id ${s.w} ${s.l}") {
        val name = rels[id]?.to ?: return@getOrPut ""
        val n = node(name) ?: return@getOrPut ""
        val was = section
        section = sections.indexOf(s)
        val f = Flow(links(name), emptyMap(), emptyMap(), 1, null)
        n.kids.forEach(f::block)
        section = was
        f.out.toString()
    }

    private fun section(n: Node?): Section {
        val size = n?.get("pgSz")
        val m = n?.get("pgMar")
        fun mar(k: String, or: Float) = len(m?.a(k))?.let { Math.abs(it) } ?: or
        val w = (len(size?.a("w")) ?: 595.3f).coerceIn(72f, 2400f)
        val h = (len(size?.a("h")) ?: 841.9f).coerceIn(72f, 2400f)
        val c = n?.get("cols")
        return Section(
            w, h, mar("left", 72f).coerceAtMost(w / 2.2f), mar("right", 72f).coerceAtMost(w / 2.2f), mar("top", 72f).coerceAtMost(h / 2), mar("bottom", 72f).coerceAtMost(h / 2), mar("header", 36f).coerceAtMost(h / 3), mar("footer", 36f).coerceAtMost(h / 3),
            c?.a("num")?.toIntOrNull()?.coerceIn(1, 6) ?: 1, len(c?.a("space")) ?: 36f, n?.get("type")?.v == "continuous",
            n?.kids.orEmpty().filter { it.name == "headerReference" || it.name == "footerReference" }.associate { "${it.name.dropLast(9)}-${it.a("type") ?: "default"}" to (it.a("r:id") ?: "") }, n?.get("titlePg")?.yes == true,
        )
    }

    private fun Node.pick(): Node? = kids.filter { it.name == "Choice" }.firstOrNull { it.deep("wsp") != null || it.deep("wgp") != null || it.deep("pic") != null } ?: this["Fallback"] ?: this["Choice"]

    // --------------------------------------------------------------- blocks

    /** Paragraphs and tables one below the other: the document, a cell, a text box, a header. */
    private inner class Flow(private val rels: Map<String, Rel>, private val r: Look, private val p: Look, private val depth: Int, private val onPage: (() -> Unit)?) {
        var out = StringBuilder()
        /** The room below the last paragraph, not written yet: of two rooms that meet, the larger one counts. */
        var after = 0f
        private var style: String? = null
        private var near = false

        fun block(n: Node) {
            when (n.name) {
                "p" -> par(n)
                "tbl" -> if (depth < 12) table(n)
                "sdt" -> n["sdtContent"]?.kids?.forEach(::block)
                "ins", "moveTo", "smartTag", "customXml" -> n.kids.forEach(::block)
                "AlternateContent" -> n.pick()?.kids?.forEach(::block)
            }
        }

        private fun page() { if (out.isNotEmpty()) { onPage?.invoke(); after = 0f; style = null } }

        private fun par(n: Node) {
            val pr = n["pPr"]
            val id = pr?.get("pStyle")?.v?.takeIf { it in styles } ?: normal
            val direct = pr?.let(::paragraph).orEmpty()
            val styled = chain(id).fold<Style, Look>(emptyMap()) { m, s -> m.plus(s.p) }
            val num = (direct["num"] ?: styled["num"])?.takeIf { it != "0" }?.let { nums[it] }
            var lv: Level? = null
            var at = 0
            if (num != null) {
                at = (direct["lvl"] ?: styled["lvl"])?.toIntOrNull() ?: 0
                if (direct["num"] == null && styled["lvl"] == null) (0..8).firstOrNull { l -> level(num, l)?.style.let { it != null && it == id } }?.let { at = it }
                at = at.coerceIn(0, 8)
                lv = level(num, at)
            }
            val list = lv?.node?.get("pPr")?.let(::paragraph)?.filterKeys { it in INDENT }.orEmpty()
            // A list named here moves the paragraph; one that belongs to the style is overruled by it.
            val look = if (direct["num"] != null) baseP.plus(p).plus(styled).plus(list).plus(direct) else baseP.plus(p).plus(list).plus(styled).plus(direct)
            val letters = base.plus(r).plus(lettersOf(id))
            val mark = letters.plus(pr?.get("rPr")?.let { letters(it) }.orEmpty())
            if (look["new"] == "1") page()
            val line = Line(letters, rels, look["shd"]?.ifEmpty { null } ?: r["ground"], depth)
            n.kids.forEach { line.walk(it, null) }
            if (mark["vanish"] == "1" && line.bits.isEmpty()) return // hidden
            val number = if (lv != null && num != null) mark(lv, count((direct["num"] ?: styled["num"])!!, num, at, lv), mark.minus("u").minus("strike"), look) else null

            fun f(k: String) = look[k]?.toFloatOrNull() ?: 0f
            val same = look["near"] == "1" && style == id
            val room = maxOf(if (near && style == id) 0f else after, if (same) 0f else f("before"))
            val part = ArrayList<MutableList<Bit>>().apply { add(ArrayList()) }
            for (b in line.bits) if (b.kind == Kind.PAGE || b.kind == Kind.SOFT) {
                if (onPage == null) { if (b.kind == Kind.PAGE) part.last().add(Bit(Kind.LINE)) } else part.add(ArrayList())
            } else part.last().add(b)
            for ((i, bits) in part.withIndex()) {
                if (i > 0) page()
                // "Page break" is a paragraph of its own in most files: nothing is left of it on either page.
                if (part.size > 1 && bits.isEmpty() && (i > 0 || number == null)) continue
                out.append("<div class=\"p ").append(cls(face(look, mark, i > 0))).append('"')
                val m = if (i > 0) 0f else room
                if (m > 0) out.append(" style=\"margin-top:").append(Paper.n(m)).append("pt\"")
                out.append('>')
                if (i == 0 && number != null) out.append(number)
                set(bits, look, if (i == 0) f("left") + f("first") else f("left"), number != null && i == 0)
                if (bits.isEmpty()) out.append("<br>")
                out.append("</div>")
            }
            after = f("after")
            style = id
            near = look["near"] == "1"
        }

        private fun mark(lv: Level, t: String, mark: Look, look: Look): String? {
            if (t.isEmpty()) return null
            val l = mark.plus(lv.node["rPr"]?.let(::letters).orEmpty())
            val font = l["font"] ?: ""
            val s = t.map { if (Paper.signs(font) || it.code in 0xF000..0xF0FF) Paper.sign(font.ifEmpty { "Symbol" }, it) else it.toString() }.joinToString("")
            val hang = -(look["first"]?.toFloatOrNull() ?: 0f)
            val size = l["sz"]?.toFloatOrNull() ?: 10f
            val wide = if (lv.then != "tab") 0f else if (hang > 0) hang else guess(s, size) + 9f
            val end = if (lv.then == "space") " " else ""
            return "<span class=\"n ${cls(face(if (Paper.signs(font)) l.minus("font") else l))}\"${if (wide > 0) " style=\"min-width:${Paper.n(wide)}pt\"" else ""}>${Paper.esc(s)}$end</span>"
        }

        // ---------------------------------------------------- tabs in a line

        /** Writes the parts of a paragraph; what stands behind a tab begins at its place. */
        private fun set(bits: List<Bit>, look: Look, from: Float, numbered: Boolean) {
            if (bits.none { it.kind == Kind.TAB }) { for (b in bits) out.append(if (b.kind == Kind.LINE) "<br>" else b.html); return }
            val left = look["left"]?.toFloatOrNull() ?: 0f
            val stops = TreeStops(look["tabs"], if (from < left) left else null, tabStop)
            var x = if (numbered) maxOf(left, from) else from
            val lines = ArrayList<MutableList<Bit>>().apply { add(ArrayList()) }
            for (b in bits) if (b.kind == Kind.LINE) lines.add(ArrayList()) else lines.last().add(b)
            for ((i, l) in lines.withIndex()) {
                if (i > 0) { out.append("<br>"); x = left }
                val seg = ArrayList<MutableList<Bit>>().apply { add(ArrayList()) }
                val tabs = ArrayList<Bit>()
                for (b in l) if (b.kind == Kind.TAB) { tabs.add(b); seg.add(ArrayList()) } else seg.last().add(b)
                if (tabs.isEmpty()) { l.forEach { out.append(it.html) }; continue }
                val to = ArrayList<Stop>()
                val begins = ArrayList<Float>()
                for (k in seg.indices) {
                    begins.add(x)
                    x += seg[k].sumOf { it.wide.toDouble() }.toFloat()
                    if (k < tabs.size) {
                        val s = tabs[k].stop ?: stops.after(x)
                        to.add(s)
                        // Words before a stop on the right end there.
                        x = if (s.kind == "left") s.at else maxOf(x, s.at - (if (s.kind == "center") .5f else 1f) * seg[k + 1].sumOf { it.wide.toDouble() }.toFloat())
                    }
                }
                val flex = to.any { it.kind != "left" }
                fun text(k: Int) { seg[k].forEach { out.append(it.html) } }
                if (flex) out.append("<span class=fl style=\"margin-left:").append(Paper.n(if (i == 0 && !numbered) from - left else 0f)).append("pt\">")
                if (flex && to.size == 2 && to[0].kind == "center" && to[1].kind == "right") {
                    out.append("<span style=\"flex:1 1 0\">"); text(0); out.append("</span><span style=\"text-align:center\">"); text(1); out.append("</span><span style=\"flex:1 1 0;text-align:right\">"); text(2); out.append("</span>")
                } else for (k in seg.indices) {
                    val s = to.getOrNull(k)
                    if (s == null) { if (flex) out.append("<span>"); text(k); if (flex) out.append("</span>"); continue }
                    val need = s.at - begins[k]
                    val lead = when (s.leader) { "dot", "middleDot" -> "dotted"; "hyphen" -> "dashed"; "underscore", "heavy" -> "solid"; else -> null }
                    if (s.kind != "left") { out.append("<span>"); text(k); out.append("</span><span class=g").append(if (lead != null) " style=\"border-bottom:1px $lead #000;margin:0 2pt .25em\"" else "").append("></span>") }
                    else if (lead != null) { val w = seg[k].sumOf { it.wide.toDouble() }.toFloat(); text(k); out.append("<span class=x style=\"width:").append(Paper.n(maxOf(4f, need - w))).append("pt;border-bottom:1px $lead #000\">&nbsp;</span>") }
                    else { out.append("<span class=x style=\"min-width:").append(Paper.n(maxOf(4f, need))).append("pt\">"); text(k); out.append("</span>") }
                }
                if (flex) out.append("</span>")
            }
        }

        // ------------------------------------------------------------- tables

        private fun table(t: Node) {
            val pr = t["tblPr"]
            val chain = chain(pr?.get("tblStyle")?.v ?: plainTable)
            val rows = t.kids.flatMap(::rows)
            if (rows.isEmpty()) return
            var grid = t["tblGrid"]?.kids.orEmpty().filter { it.name == "gridCol" }.map { len(it.a("w")) ?: 0f }
            class Cell(val n: Node, val at: Int, val span: Int, val merge: String?)
            val cells = rows.map { row ->
                var c = row["trPr"]?.get("gridBefore")?.v?.toIntOrNull() ?: 0
                row.kids.flatMap { if (it.name == "sdt") it["sdtContent"]?.kids.orEmpty() else listOf(it) }.filter { it.name == "tc" }.map { tc ->
                    val p = tc["tcPr"]
                    val s = (p?.get("gridSpan")?.v?.toIntOrNull() ?: 1).coerceIn(1, 100)
                    Cell(tc, c, s, p?.get("vMerge")?.let { it.v ?: "continue" }).also { c += s }
                }
            }
            val columns = maxOf(1, cells.maxOf { r -> r.lastOrNull()?.let { it.at + it.span } ?: 0 })
            // Files of other programs often have no widths there, only at the cells.
            if (grid.size < columns || grid.any { it <= 0.5f }) {
                val w = FloatArray(columns)
                for (r in cells) for (c in r) if (c.span == 1) c.n["tcPr"]?.get("tcW")?.let { x -> if (x.a("type") != "pct" && x.a("type") != "auto") w[c.at] = maxOf(w[c.at], len(x.a("w")) ?: 0f) }
                grid = if (w.all { it > 0.5f }) w.toList() else emptyList()
            }
            fun lines(of: Node?): Look = of?.kids.orEmpty().associate { (when (it.name) { "start" -> "left"; "end" -> "right"; else -> it.name }) to line(it) }
            val around = chain.fold<Style, Look>(emptyMap()) { m, s -> m + lines(s.node["tblPr"]?.get("tblBorders")) } + lines(pr?.get("tblBorders"))
            fun room(of: Node?): Look = of?.kids.orEmpty().associate { (when (it.name) { "start" -> "left"; "end" -> "right"; else -> it.name }) to (len(it.a("w")) ?: 0f).toString() }
            val inside = mapOf("left" to "5.4", "right" to "5.4", "top" to "0", "bottom" to "0") + chain.fold<Style, Look>(emptyMap()) { m, s -> m + room(s.node["tblPr"]?.get("tblCellMar")) } + room(pr?.get("tblCellMar"))
            val all = chain.fold<Style, Look>(emptyMap()) { m, s -> m.plus(s.r) }
            val allP = chain.fold<Style, Look>(emptyMap()) { m, s -> m.plus(s.p) }
            val ground = chain.mapNotNull { it.node["tcPr"]?.get("shd")?.let(::fill) }.lastOrNull()
            // The first row, every other row...: parts of a table can have a look of their own.
            val special = HashMap<String, ArrayList<Node>>()
            for (s in chain) for (k in s.node.kids) if (k.name == "tblStylePr") special.getOrPut(k.a("type") ?: "") { ArrayList() }.add(k)
            val tl = pr?.get("tblLook")
            val bits = tl?.v?.toIntOrNull(16) ?: 0x04A0
            fun on(k: String, bit: Int) = tl?.a(k)?.let { it == "1" || it == "true" } ?: (bits and bit != 0)
            val firstRow = on("firstRow", 0x20); val lastRow = on("lastRow", 0x40); val firstCol = on("firstColumn", 0x80); val lastCol = on("lastColumn", 0x100)
            val bandsH = !on("noHBand", 0x200); val bandsV = !on("noVBand", 0x400)

            val s = StringBuilder()
            val tw = pr?.get("tblW")
            val sum = grid.sum()
            val pct = if (tw?.a("type") == "pct") (tw.a("w") ?: "").let { if (it.endsWith("%")) it.dropLast(1).toFloatOrNull() else it.toFloatOrNull()?.div(50) } else null
            if (grid.isNotEmpty()) s.append("table-layout:fixed;")
            if (pct != null && pct > 0) s.append("width:${Paper.n(pct)}%;") else if (sum > 0) s.append("width:${Paper.n(sum)}pt;") else len(tw?.a("w"))?.takeIf { it > 1 && tw?.a("type") == "dxa" }?.let { s.append("width:${Paper.n(it)}pt;") }
            when (pr?.get("jc")?.v) { "center" -> s.append("margin-left:auto;margin-right:auto;"); "right", "end" -> s.append("margin-left:auto;"); else -> len(pr?.get("tblInd")?.a("w"))?.let { s.append("margin-left:${Paper.n(it)}pt;") } }
            out.append("<table class=").append(cls(s.toString())).append(if (after > 0) " style=\"margin-top:${Paper.n(after)}pt\"" else "").append('>')
            if (grid.isNotEmpty()) { out.append("<colgroup>"); for (g in grid.take(columns)) out.append("<col style=\"width:").append(if (pct != null) "${Paper.n(g * 100 / sum)}%" else "${Paper.n(g)}pt").append("\">"); out.append("</colgroup>") }
            for ((ri, row) in rows.withIndex()) {
                val rp = row["trPr"]
                if (rp?.get("del") != null) continue
                out.append("<tr")
                len(rp?.get("trHeight")?.v)?.takeIf { it > 1 }?.let { out.append(" style=\"height:${Paper.n(it)}pt\"") }
                out.append('>')
                var at = 0
                for (c in cells[ri]) {
                    if (c.at > at) out.append("<td colspan=${c.at - at}></td>")
                    at = c.at + c.span
                    if (c.merge == "continue") { if (ri > 0 && cells[ri - 1].any { it.at == c.at && it.merge != null }) continue }
                    var down = 1
                    if (c.merge != null) while (ri + down < rows.size && cells[ri + down].any { it.at == c.at && it.merge == "continue" }) down++
                    val cp = c.n["tcPr"]
                    val lastR = ri + down - 1 == rows.size - 1
                    val lastC = c.at + c.span >= columns
                    val kinds = ArrayList<String>()
                    val rowBand = ri - (if (firstRow) 1 else 0)
                    val colBand = c.at - (if (firstCol) 1 else 0)
                    if (bandsV && colBand >= 0) kinds.add(if (colBand % 2 == 0) "band1Vert" else "band2Vert")
                    if (bandsH && rowBand >= 0) kinds.add(if (rowBand % 2 == 0) "band1Horz" else "band2Horz")
                    if (firstCol && c.at == 0) kinds.add("firstCol")
                    if (lastCol && lastC) kinds.add("lastCol")
                    if (firstRow && ri == 0) kinds.add("firstRow")
                    if (lastRow && ri == rows.size - 1) kinds.add("lastRow")
                    var cr = all
                    var pp = allP
                    var back = ground
                    val edge = HashMap<String, String>()
                    edge["top"] = around[if (ri == 0) "top" else "insideH"] ?: "none"
                    edge["bottom"] = around[if (lastR) "bottom" else "insideH"] ?: "none"
                    edge["left"] = around[if (c.at == 0) "left" else "insideV"] ?: "none"
                    edge["right"] = around[if (lastC) "right" else "insideV"] ?: "none"
                    for (k in kinds) for (x in special[k].orEmpty()) {
                        x["rPr"]?.let { cr = cr.plus(letters(it)) }
                        x["pPr"]?.let { pp = pp.plus(paragraph(it)) }
                        x["tcPr"]?.get("shd")?.let { back = fill(it) }
                        for ((side, l) in lines(x["tcPr"]?.get("tcBorders"))) when (side) {
                            "insideH" -> if (!k.endsWith("Row")) { if (ri > 0) edge["top"] = l; if (!lastR) edge["bottom"] = l }
                            "insideV" -> { if (c.at > 0) edge["left"] = l; if (!lastC) edge["right"] = l }
                            else -> edge[side] = l
                        }
                    }
                    for ((side, l) in lines(cp?.get("tcBorders"))) if (side in edge) edge[side] = l
                    cp?.get("shd")?.let { x -> back = fill(x) }
                    val pad = inside + room(cp?.get("tcMar"))
                    val f = Flow(rels, cr + mapOf("ground" to (back?.ifEmpty { null } ?: r["ground"] ?: "")), pp, depth + 1, null)
                    c.n.kids.forEach(f::block)
                    val q = StringBuilder()
                    for (side in listOf("top", "right", "bottom", "left")) q.append("border-$side:${edge[side]};")
                    fun m(k: String) = pad[k]?.toFloatOrNull() ?: 0f
                    q.append("padding:${Paper.n(m("top"))}pt ${Paper.n(m("right"))}pt ${Paper.n(m("bottom") + f.after)}pt ${Paper.n(m("left"))}pt;")
                    if (!back.isNullOrEmpty()) q.append("background:$back;")
                    when (cp?.get("vAlign")?.v) { "center" -> q.append("vertical-align:middle;"); "bottom" -> q.append("vertical-align:bottom;") }
                    val turn = cp?.get("textDirection")?.v
                    out.append("<td class=").append(cls(q.toString()))
                    if (c.span > 1) out.append(" colspan=").append(c.span)
                    if (down > 1) out.append(" rowspan=").append(down)
                    out.append('>')
                    if (turn == "btLr" || turn == "tbRl" || turn == "tbRlV") out.append("<div style=\"writing-mode:vertical-rl;margin:auto${if (turn == "btLr") ";transform:rotate(180deg)" else ""}\">").append(f.out).append("</div>") else out.append(f.out)
                    out.append("</td>")
                }
                out.append("</tr>")
            }
            out.append("</table>")
            after = 0f
            style = null
            near = false
        }

        private fun rows(n: Node): List<Node> = when (n.name) { "tr" -> listOf(n); "sdt" -> n["sdtContent"]?.kids.orEmpty().flatMap(::rows); "ins", "customXml" -> n.kids.flatMap(::rows); else -> emptyList() }
    }

    // ---------------------------------------------------------------- lines

    private enum class Kind { TEXT, TAB, LINE, PAGE, /** Where Word had begun a new page when it saved the file. */ SOFT }
    private class Stop(val at: Float, val kind: String, val leader: String)
    private class Bit(val kind: Kind, val html: String = "", val wide: Float = 0f, val stop: Stop? = null)

    /** Where the tabs of a paragraph go. */
    private class TreeStops(tabs: String?, hang: Float?, private val every: Float) {
        private val l = java.util.TreeMap<Float, Stop>()
        init {
            for (t in tabs?.split(' ').orEmpty()) {
                val p = t.split(':')
                val at = p[0].toFloatOrNull() ?: continue
                when (p.getOrNull(1)) { "clear" -> l.remove(at); "bar" -> {}; "center" -> l[at] = Stop(at, "center", p[2]); "right", "end", "decimal" -> l[at] = Stop(at, "right", p[2]); else -> l[at] = Stop(at, "left", p[2]) }
            }
            if (hang != null && hang !in l) l[hang] = Stop(hang, "left", "none")
        }
        fun after(x: Float): Stop = l.higherEntry(x + 1.5f)?.value ?: Stop((Math.floor(((x + 1.5f) / every).toDouble()).toFloat() + 1) * every, "left", "none")
    }

    /** About how wide a text is. */
    private fun guess(s: String, size: Float): Float {
        var w = 0f
        for (c in s) w += when {
            c in "ijl.,:;'|!()[]ftrI -/" -> .3f
            c in 'A'..'Z' -> .65f
            c in "mwMW@%" -> .85f
            c.code in 0x093A..0x094F || c.code in 0x0900..0x0903 -> .12f
            c.code > 0x2E80 -> 1f
            else -> .52f
        }
        return w * size
    }

    /** How letters look, as CSS. */
    private fun face(l: Look, ground: String? = null): String = StringBuilder().apply {
        val size = l["sz"]?.toFloatOrNull() ?: 10f
        val small = l["va"].let { it == "superscript" || it == "subscript" }
        append("font:")
        if (l["i"] == "1") append("italic ")
        append(if (l["b"] == "1") "700 " else "400 ").append(Paper.n(if (small) size * .65f else size)).append("pt ").append(Paper.font(l["font"] ?: "")).append(';')
        append("line-height:inherit;")
        val u = l["u"]
        val cut = l["strike"] == "1" || l["dstrike"] == "1"
        if (!u.isNullOrEmpty() || cut) {
            append("text-decoration:").append(listOfNotNull("underline".takeIf { !u.isNullOrEmpty() }, "line-through".takeIf { cut }).joinToString(" "))
            when { u == null -> {}; u.startsWith("double") -> append(" double"); u.startsWith("dot") -> append(" dotted"); u.startsWith("dash") -> append(" dashed"); "wav" in u -> append(" wavy") }
            append(';')
        }
        val back = l["hl"]?.ifEmpty { null } ?: l["shd"]?.ifEmpty { null }
        if (back != null) append("background:").append(back).append(';')
        val color = l["color"]
        if (!color.isNullOrEmpty()) append("color:").append(color).append(';') else if (dark(back ?: ground)) append("color:#fff;")
        if (small) append(if (l["va"] == "superscript") "vertical-align:super;" else "vertical-align:sub;") else l["pos"]?.toFloatOrNull()?.takeIf { it != 0f }?.let { append("vertical-align:").append(Paper.n(it)).append("pt;") }
        if (l["caps"] == "1") append("text-transform:uppercase;") else if (l["smallCaps"] == "1") append("font-variant:small-caps;")
        l["sp"]?.toFloatOrNull()?.takeIf { it != 0f }?.let { append("letter-spacing:").append(Paper.n(it)).append("pt;") }
    }.toString()

    /** How a paragraph lies, as CSS. */
    private fun face(p: Look, mark: Look, goesOn: Boolean): String = StringBuilder().apply {
        fun f(k: String) = p[k]?.toFloatOrNull() ?: 0f
        append("font:400 ").append(Paper.n(mark["sz"]?.toFloatOrNull() ?: 10f)).append("pt ").append(Paper.font(mark["font"] ?: "")).append(';')
        val line = p["line"] ?: "*1"
        val v = line.drop(1).toFloatOrNull() ?: 1f
        append("line-height:").append(when (line[0]) { '=' -> "${Paper.n(v)}pt"; '>' -> "max(1.2em,${Paper.n(v)}pt)"; else -> Paper.n(v * 1.2f) }).append(';')
        val rtl = p["bidi"] == "1"
        if (rtl) append("direction:rtl;")
        when (p["jc"]) { "center" -> append("text-align:center;"); "right" -> append(if (rtl) "text-align:left;" else "text-align:right;"); "end" -> append("text-align:end;"); "both", "distribute" -> append("text-align:justify;") }
        if (f("left") != 0f || f("right") != 0f) append("margin-left:${Paper.n(if (rtl) f("right") else f("left"))}pt;margin-right:${Paper.n(if (rtl) f("left") else f("right"))}pt;")
        if (f("first") != 0f && !goesOn) append("text-indent:").append(Paper.n(f("first"))).append("pt;")
        p["shd"]?.takeIf { it.isNotEmpty() }?.let { append("background:").append(it).append(';') }
        for (s in SIDES) p["bd-$s"]?.takeIf { !it.startsWith("none") }?.let { b -> append("border-$s:${b.substringBeforeLast(' ')};padding-$s:${b.substringAfterLast(' ')}pt;") }
    }.toString()

    private inner class Line(private val letters: Look, private val rels: Map<String, Rel>, private val ground: String?, private val depth: Int) {
        val bits = ArrayList<Bit>()
        /** A field: its order is not shown, only what came of it. */
        private inner class Field { val order = StringBuilder(); var shows = false; var link: String? = null; var token: String? = null }
        private val fields = ArrayList<Field>()
        private val hidden: Boolean get() = fields.any { !it.shows || it.token != null }

        fun walk(n: Node, link: String?) {
            when (n.name) {
                "r" -> run(n, link)
                "hyperlink" -> {
                    val to = n.a("r:id")?.let { rels[it] }?.takeIf { it.outside }?.to ?: n.a("anchor")?.let { "#$it" }
                    n.kids.forEach { walk(it, to ?: link) }
                }
                "fldSimple" -> {
                    val t = token(n.a("instr") ?: "")
                    if (t == null) n.kids.forEach { walk(it, link) } else n.kids.firstOrNull { it.name == "r" }.let { r -> put(t, look(r), link) }
                }
                "ins", "moveTo", "smartTag", "customXml", "dir", "bdo" -> n.kids.forEach { walk(it, link) }
                "sdt" -> n["sdtContent"]?.kids?.forEach { walk(it, link) }
                "AlternateContent" -> n.pick()?.kids?.forEach { walk(it, link) }
                "bookmarkStart" -> n.a("name")?.takeIf { !it.startsWith("_GoBack") }?.let { bits.add(Bit(Kind.TEXT, "<span id=\"${Paper.esc(it)}\"></span>")) }
                "m:oMath" -> formula(n)
                "m:oMathPara" -> n.kids.filter { it.name == "m:oMath" }.forEach(::formula)
            }
        }

        private fun formula(n: Node) { val h = math(n); bits.add(Bit(Kind.TEXT, "<span class=\"${cls(face(letters + mapOf("font" to "Cambria"), ground))}\">$h</span>", guess(h.replace(Regex("<[^>]*>"), ""), letters["sz"]?.toFloatOrNull() ?: 10f))) }

        private fun token(order: String): String? = when (order.trim().substringBefore(' ').uppercase(Locale.ROOT)) { "PAGE" -> PAGE; "NUMPAGES", "SECTIONPAGES" -> PAGES; else -> null }

        private fun look(r: Node?): Look {
            val d = r?.get("rPr")?.let { letters(it) } ?: return letters
            return letters.plus(d["style"]?.let { lettersOf(it) }.orEmpty()).plus(d)
        }

        private fun put(t: String, l: Look, link: String?) {
            if (t.isEmpty()) return
            this@WordFile.letters += t.length
            val font = l["font"] ?: ""
            val signs = Paper.signs(font)
            val s = if (signs || t.any { it.code in 0xF020..0xF0FF }) t.map { if (signs || it.code in 0xF020..0xF0FF) Paper.sign(font.ifEmpty { "Symbol" }, it) else it.toString() }.joinToString("") else t
            val to = fields.lastOrNull { it.link != null }?.link ?: link
            val span = "<span class=${cls(face(if (signs) l.minus("font") else l, ground))}>${Paper.esc(s)}</span>"
            bits.add(Bit(Kind.TEXT, if (to != null && (to.startsWith("#") || LINK.containsMatchIn(to))) "<a href=\"${Paper.esc(to)}\">$span</a>" else span, guess(s, l["sz"]?.toFloatOrNull() ?: 10f)))
        }

        private fun run(r: Node, link: String?) {
            val l = look(r)
            val out = StringBuilder()
            fun flush() { if (out.isNotEmpty()) { if (!hidden && l["vanish"] != "1") put(out.toString(), l, link); out.setLength(0) } }
            for (k in r.kids) when (k.name) {
                "t" -> out.append(if (k.a("xml:space") == "preserve") k.text else k.text.trim(' ', '\n', '\r', '\t'))
                "noBreakHyphen" -> out.append('\u2011')
                "softHyphen" -> out.append('\u00AD')
                "sym" -> k.a("char")?.toIntOrNull(16)?.let { flush(); if (!hidden) put(Paper.sign(k.a("font") ?: "Symbol", it.toChar()), l.minus("font"), link) }
                "tab" -> { flush(); if (!hidden) bits.add(Bit(Kind.TAB)) }
                "ptab" -> { flush(); if (!hidden) bits.add(Bit(Kind.TAB, stop = Stop(now.wide, if (k.a("alignment") == "center") "center" else if (k.a("alignment") == "left") "left" else "right", k.a("leader") ?: "none"))) }
                "br" -> { flush(); bits.add(Bit(if (k.a("type") == "page") Kind.PAGE else Kind.LINE)) }
                "cr" -> { flush(); bits.add(Bit(Kind.LINE)) }
                "lastRenderedPageBreak" -> { flush(); bits.add(Bit(Kind.SOFT)) }
                "pgNum" -> { flush(); put(PAGE, l, link) }
                "fldChar" -> {
                    flush()
                    when (k.a("fldCharType")) {
                        "begin" -> {
                            val f = Field()
                            k["ffData"]?.get("checkBox")?.let { c -> if (!hidden) put(if ((c["checked"] ?: c["default"])?.yes == true) "☑" else "☐", l.minus("font"), link) }
                            fields.add(f)
                        }
                        "separate" -> fields.lastOrNull()?.let { f ->
                            f.shows = true
                            f.token = token(f.order.toString())
                            LINKS.find(f.order)?.let { m -> f.link = if (m.groupValues[1].isNotEmpty()) "#" + m.groupValues[2] else m.groupValues[2] }
                            f.token?.let { t -> if (fields.dropLast(1).none { !it.shows || it.token != null }) put(t, l, link) }
                        }
                        "end" -> if (fields.isNotEmpty()) fields.removeAt(fields.size - 1).let { f -> if (!f.shows && !hidden) token(f.order.toString())?.let { put(it, l, link) } }
                    }
                }
                "instrText" -> fields.lastOrNull()?.order?.append(k.text)
                "footnoteReference", "endnoteReference" -> { flush(); note(k, l) }
                "drawing" -> { flush(); if (!hidden && l["vanish"] != "1") drawing(k) }
                "pict", "object" -> { flush(); if (!hidden && l["vanish"] != "1") k.kids.forEach { old(it) } }
                "AlternateContent" -> { flush(); if (!hidden) k.pick()?.kids?.forEach { if (it.name == "drawing") drawing(it) else if (it.name == "pict") it.kids.forEach { x -> old(x) } } }
                "delText" -> {}
            }
            flush()
        }

        private fun note(k: Node, l: Look) {
            val end = k.name == "endnoteReference"
            val body = texts(end)[k.a("id")] ?: return
            val at = notes.size + 1
            notes.add("")
            val f = Flow(links(rels0(end)), emptyMap(), emptyMap(), depth + 1, null)
            body.kids.forEach(f::block)
            val up = l + mapOf("va" to "superscript")
            notes[at - 1] = "<div style=\"display:flex;gap:4pt\"><span class=${cls(face(up))}>$at</span><div style=\"flex:1;min-width:0\">${f.out}</div></div>"
            bits.add(Bit(Kind.TEXT, "<span class=${cls(face(up, ground))}>$at</span>", 5f))
        }

        // --------------------------------------------------------- pictures

        private fun drawing(d: Node) {
            val box = d["inline"] ?: d["anchor"] ?: return
            if (box["docPr"]?.a("hidden") == "1") return
            val w = emu(box["extent"]?.a("cx"))
            val h = emu(box["extent"]?.a("cy"))
            val inside = box["graphic"]?.get("graphicData")?.kids?.firstNotNullOfOrNull { shape(it, w, h) } ?: return
            if (box.name == "inline") { bits.add(Bit(Kind.TEXT, inside, w)); return }
            fun place(n: Node?): Triple<String, String?, Float> = Triple(n?.a("relativeFrom") ?: "column", n?.get("align")?.text?.trim(), emu(n?.get("posOffset")?.text?.trim()))
            val (hf, ha, hx) = place(box["positionH"])
            val (vf, va, vy) = place(box["positionV"])
            val s = now
            val page = depth <= 1
            val wrap = box.kids.firstOrNull { it.name.startsWith("wrap") }?.name ?: "wrapNone"
            if (wrap == "wrapSquare" || wrap == "wrapTight" || wrap == "wrapThrough") {
                val x = if (hf == "page") hx - s.l else hx
                val right = ha == "right" || ha == "outside" || ha == null && x + w / 2 > s.wide / 2
                // A picture as wide as the text has nothing beside it.
                val css = if (w > s.wide * .85f) "display:block;margin:0 auto 6pt" else if (right) "float:right;margin:0 0 6pt 9pt" else "float:left;margin:0 9pt 6pt ${Paper.n(if (ha == null) x.coerceIn(0f, s.wide / 2) else 0f)}pt"
                bits.add(Bit(Kind.TEXT, "<span style=\"text-indent:0;$css\">$inside</span>"))
                return
            }
            if (wrap == "wrapTopAndBottom") {
                val css = when (ha) { "center" -> "text-align:center"; "right" -> "text-align:right"; else -> "padding-left:${Paper.n((if (hf == "page") hx - s.l else hx).coerceIn(0f, s.wide))}pt" }
                bits.add(Bit(Kind.TEXT, "<span style=\"display:block;text-indent:0;$css\">$inside</span>"))
                return
            }
            val z = if (box.a("behindDoc") == "1") -1 else 1
            val toPage = vf == "page" || vf == "margin" || vf == "topMargin" || vf == "bottomMargin"
            val (left0, wide) = when (hf) { "page" -> 0f to s.w; "rightMargin", "outsideMargin" -> s.w - s.r to s.r; "leftMargin", "insideMargin" -> 0f to s.l; else -> s.l to s.wide }
            val x = left0 + when (ha) { "center" -> (wide - w) / 2; "right", "outside" -> wide - w; null -> hx; else -> 0f }
            if (page && toPage) {
                val (top0, high) = when (vf) { "page" -> 0f to s.h; "topMargin" -> 0f to s.t; "bottomMargin" -> s.h - s.b to s.b; else -> s.t to s.h - s.t - s.b }
                val y = top0 + when (va) { "center" -> (high - h) / 2; "bottom", "outside" -> high - h; null -> vy; else -> 0f }
                bits.add(Bit(Kind.TEXT, "<span style=\"position:absolute;text-indent:0;z-index:$z;left:${Paper.n(x)}pt;top:${Paper.n(y)}pt\">$inside</span>"))
            } else bits.add(Bit(Kind.TEXT, "<span class=at><span style=\"position:absolute;z-index:$z;left:${Paper.n(if (page) x - s.l else hx)}pt;top:${Paper.n(if (va == null) vy else 0f)}pt\">$inside</span></span>"))
        }

        private fun size(w: Float, h: Float) = "width:${Paper.n(w)}pt;height:${Paper.n(h)}pt"
        private fun none(what: String, w: Float, h: Float) = "<span class=no style=\"${size(maxOf(w, 20f), maxOf(h, 14f))}\">$what</span>"

        private fun shape(n: Node, w: Float, h: Float): String? = when (n.name) {
            "pic" -> picture(n, w, h)
            "wsp" -> box(n, w, h)
            "wgp", "grpSp" -> group(n, w, h)
            "chart" -> none("Chart", w, h)
            "relIds" -> none("Diagram", w, h)
            "wpc" -> none("Drawing", w, h)
            else -> null
        }

        private fun image(id: String?, w: Float, h: Float, css: String = ""): String {
            val to = id?.let { rels[it] } ?: return none("Picture", w, h)
            val ext = to.to.substringAfterLast('.')
            if (to.outside || to.to !in parts || ext in setOf("emf", "wmf", "tif", "tiff", "emz", "wmz")) return none("Picture", w, h)
            return "<img alt=\"\" src=\"${Paper.HOME}${Paper.esc(java.net.URLEncoder.encode(to.to, "UTF-8").replace("%2F", "/").replace("+", "%20"))}\" style=\"${size(w, h)};$css\">"
        }

        private fun picture(n: Node, w: Float, h: Float): String {
            val f = n["blipFill"]
            val id = f?.get("blip")?.a("r:embed") ?: f?.get("blip")?.a("r:link")
            val x = n["spPr"]?.get("xfrm")
            val turn = (x?.a("rot")?.toFloatOrNull() ?: 0f) / 60000
            val css = StringBuilder()
            val flip = listOfNotNull("rotate(${Paper.n(turn)}deg)".takeIf { turn != 0f }, "scaleX(-1)".takeIf { x?.a("flipH") == "1" }, "scaleY(-1)".takeIf { x?.a("flipV") == "1" })
            if (flip.isNotEmpty()) css.append("transform:${flip.joinToString(" ")};")
            outline(n["spPr"])?.let { css.append("border:$it;box-sizing:border-box;") }
            if (n["spPr"]?.get("prstGeom")?.a("prst") == "ellipse") css.append("border-radius:50%;")
            val c = f?.get("srcRect")
            fun part(k: String) = (c?.a(k)?.toFloatOrNull() ?: 0f) / 100_000
            val (l, t, r, b) = listOf("l", "t", "r", "b").map(::part)
            if (l + r > .9f || t + b > .9f || l == 0f && t == 0f && r == 0f && b == 0f) return image(id, w, h, css.toString())
            // Only a part of the picture is shown.
            val fw = w / (1 - l - r)
            val fh = h / (1 - t - b)
            return "<span style=\"display:inline-block;overflow:hidden;position:relative;${size(w, h)};$css\">${image(id, fw, fh, "position:absolute;left:${Paper.n(-l * fw)}pt;top:${Paper.n(-t * fh)}pt")}</span>"
        }

        /** A colour of a drawing. */
        private fun paint(n: Node?): String? {
            val c = n?.kids?.firstOrNull { it.name.endsWith("Clr") } ?: return null
            val hex = when (c.name) {
                "srgbClr" -> c.v
                "sysClr" -> c.a("lastClr") ?: "000000"
                "schemeClr" -> colors[when (c.v) { "bg1" -> "lt1"; "tx1" -> "dk1"; "bg2" -> "lt2"; "tx2" -> "dk2"; else -> c.v ?: "" }]
                "prstClr" -> when (c.v) { "white" -> "FFFFFF"; "red" -> "FF0000"; else -> "000000" }
                else -> null
            }?.takeIf { it.length == 6 } ?: return null
            fun by(k: String) = c[k]?.v?.toFloatOrNull()?.div(100_000)
            val mod = by("lumMod") ?: by("shade") ?: 1f
            val off = by("lumOff") ?: by("tint")?.let { 1 - it } ?: 0f
            val rgb = (0..4 step 2).map { (hex.substring(it, it + 2).toIntOrNull(16) ?: 0) / 255f }.map { ((it * (if (off > 0 && by("lumMod") == null) 1 - off else mod) + off) * 255).toInt().coerceIn(0, 255) }
            val a = by("alpha") ?: 1f
            return if (a < .99f) "rgba(${rgb.joinToString(",")},${Paper.n(a)})" else "#" + rgb.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        }

        private fun outline(sp: Node?, or: Node? = null): String? {
            val l = sp?.get("ln")
            if (l?.get("noFill") != null) return null
            val c = paint(l?.get("solidFill")) ?: (if (or != null && or.a("idx") != "0") paint(or) else null) ?: return null
            return "${Paper.n((emu(l?.a("w")).takeIf { it > 0 } ?: .75f).coerceIn(.75f, 12f))}pt ${if (l?.get("prstDash")?.v.let { it != null && it != "solid" }) "dashed" else "solid"} $c"
        }

        /** A drawn shape, often with words in it. */
        private fun box(n: Node, w: Float, h: Float): String {
            val sp = n["spPr"]
            val kind = sp?.get("prstGeom")?.a("prst") ?: "rect"
            val line = outline(sp, n["style"]?.get("lnRef"))
            val turn = (sp?.get("xfrm")?.a("rot")?.toFloatOrNull() ?: 0f) / 60000
            val css = StringBuilder("display:inline-block;box-sizing:border-box;text-align:left;")
            if (turn != 0f) css.append("transform:rotate(${Paper.n(turn)}deg);")
            if (kind == "line" || kind.endsWith("Connector1")) return "<span style=\"$css${size(maxOf(w, 1f), maxOf(h, 1f))};${if (h <= w) "border-top" else "border-left"}:${line ?: ".75pt solid #000"}\"></span>"
            val back = when { sp?.get("noFill") != null -> null; sp?.get("solidFill") != null -> paint(sp["solidFill"]); sp?.get("gradFill") != null -> paint(sp["gradFill"]?.get("gsLst")?.kids?.firstOrNull()); n["style"]?.get("fillRef")?.let { it.a("idx") != "0" } == true -> paint(n["style"]?.get("fillRef")); else -> null }
            if (back != null) css.append("background:$back;")
            if (line != null) css.append("border:$line;")
            if (kind == "ellipse") css.append("border-radius:50%;") else if (kind.startsWith("round")) css.append("border-radius:${Paper.n(minOf(w, h) * .12f)}pt;")
            val words = n["txbx"]?.get("txbxContent") ?: return "<span style=\"$css${size(w, h)}\"></span>"
            val bp = n["bodyPr"]
            fun pad(k: String, or: Float) = Paper.n(bp?.a(k)?.let { emu(it) } ?: or) + "pt"
            css.append("padding:${pad("tIns", 3.6f)} ${pad("rIns", 7.2f)} ${pad("bIns", 3.6f)} ${pad("lIns", 7.2f)};")
            val white = n["style"]?.get("fontRef")?.let(::paint)
            if (white != null) css.append("color:$white;")
            val f = Flow(rels, if (back != null && back.startsWith("#")) mapOf("ground" to back) else emptyMap(), emptyMap(), depth + 2, null)
            if (depth < 8) words.kids.forEach(f::block)
            val mid = when (bp?.a("anchor")) { "ctr" -> "center"; "b" -> "flex-end"; else -> null }
            if (mid != null) css.append("display:inline-flex;flex-direction:column;justify-content:$mid;")
            return "<span style=\"$css" + "width:${Paper.n(w)}pt;min-height:${Paper.n(h)}pt;white-space:normal\">${f.out}</span>"
        }

        private fun group(n: Node, w: Float, h: Float): String {
            val x = n["grpSpPr"]?.get("xfrm")
            fun num(k: String, a: String) = emu(x?.get(k)?.a(a))
            val kx = num("chExt", "cx").let { if (it > 0) w / it else 1f }
            val ky = num("chExt", "cy").let { if (it > 0) h / it else 1f }
            val s = StringBuilder("<span style=\"display:inline-block;position:relative;text-indent:0;${size(w, h)}\">")
            for (k in n.kids) {
                val at = (k["spPr"] ?: k["grpSpPr"])?.get("xfrm") ?: continue
                val inside = shape(k, emu(at["ext"]?.a("cx")) * kx, emu(at["ext"]?.a("cy")) * ky) ?: continue
                s.append("<span style=\"position:absolute;left:${Paper.n((emu(at["off"]?.a("x")) - num("chOff", "x")) * kx)}pt;top:${Paper.n((emu(at["off"]?.a("y")) - num("chOff", "y")) * ky)}pt\">$inside</span>")
            }
            return s.append("</span>").toString()
        }

        /** The drawings of Word 2007 and before. */
        private fun old(n: Node) {
            if (n.name == "group") { n.kids.forEach(::old); return }
            val st = (n.a("style") ?: "").split(';').mapNotNull { val i = it.indexOf(':'); if (i < 0) null else it.take(i).trim().lowercase(Locale.ROOT) to it.drop(i + 1).trim() }.toMap()
            fun m(k: String): Float? = st[k]?.let { v -> if (v.endsWith("px")) v.dropLast(2).toFloatOrNull()?.times(.75f) else if (v.last().isDigit()) v.toFloatOrNull()?.let { if (it > 2000) it / 20 else it } else len(v) }
            val w = m("width") ?: 0f
            val h = m("height") ?: 0f
            val words = n["textbox"]?.get("txbxContent")
            val inside = when {
                n["imagedata"] != null -> image(n["imagedata"]?.let { it.a("r:id") ?: it.a("r:pict") }, w, h)
                words != null && depth < 8 -> {
                    val f = Flow(rels, emptyMap(), emptyMap(), depth + 2, null)
                    words.kids.forEach(f::block)
                    val c = n.a("fillcolor")?.substringBefore(' ')?.let { color(it.removePrefix("#")) }
                    "<span style=\"display:inline-block;box-sizing:border-box;padding:3.6pt 7.2pt;white-space:normal;${if (n.a("stroked").let { it == "f" || it == "false" }) "" else "border:.75pt solid #000;"}${if (!c.isNullOrEmpty() && n.a("filled") != "f") "background:$c;" else ""}width:${Paper.n(maxOf(w, 20f))}pt;min-height:${Paper.n(h)}pt\">${f.out}</span>"
                }
                n.name == "rect" && n.a("o:hr") != null -> "<span style=\"display:block;border-top:1px solid #a0a0a0;margin:4pt 0\"></span>"
                n.name == "line" -> return
                else -> return
            }
            if (st["position"] != "absolute") { bits.add(Bit(Kind.TEXT, inside, w)); return }
            val z = if ((st["z-index"]?.toLongOrNull() ?: 0) < 0) -1 else 1
            bits.add(Bit(Kind.TEXT, "<span class=at><span style=\"position:absolute;z-index:$z;left:${Paper.n(m("margin-left") ?: 0f)}pt;top:${Paper.n(m("margin-top") ?: 0f)}pt\">$inside</span></span>"))
        }

        // --------------------------------------------------------- formulas

        private fun math(n: Node): String {
            fun all(of: Node?) = of?.kids.orEmpty().joinToString("", transform = ::math)
            fun chr(p: String, k: String, or: String) = Paper.esc(n[p]?.get(k)?.let { it.a("m:val") ?: it.v } ?: or)
            return when (n.name) {
                "m:t" -> Paper.esc(n.text)
                "m:f" -> "<span class=fr><span>${all(n["m:num"])}</span><span>${all(n["m:den"])}</span></span>"
                "m:sSup" -> all(n["m:e"]) + "<sup>${all(n["m:sup"])}</sup>"
                "m:sSub" -> all(n["m:e"]) + "<sub>${all(n["m:sub"])}</sub>"
                "m:sSubSup" -> all(n["m:e"]) + "<sub>${all(n["m:sub"])}</sub><sup>${all(n["m:sup"])}</sup>"
                "m:rad" -> (n["m:deg"]?.let { d -> all(d).takeIf { it.isNotEmpty() }?.let { "<sup>$it</sup>" } } ?: "") + "√(${all(n["m:e"])})"
                "m:nary" -> chr("m:naryPr", "m:chr", "∫") + "<sub>${all(n["m:sub"])}</sub><sup>${all(n["m:sup"])}</sup>" + all(n["m:e"])
                "m:d" -> chr("m:dPr", "m:begChr", "(") + n.kids.filter { it.name == "m:e" }.joinToString(", ") { all(it) } + chr("m:dPr", "m:endChr", ")")
                "m:mr" -> n.kids.joinToString(" ") { all(it) } + "; "
                "rPr", "m:ctrlPr" -> ""
                else -> if (n.name.endsWith("Pr")) "" else all(n)
            }
        }
    }

    private fun rels0(end: Boolean) = rels.values.firstOrNull { it.type.endsWith(if (end) "/endnotes" else "/footnotes") }?.to ?: ""
    private val noteTexts = HashMap<Boolean, Map<String?, Node>>()
    private fun texts(end: Boolean): Map<String?, Node> = noteTexts.getOrPut(end) { node(rels0(end))?.kids.orEmpty().associateBy { it.a("id") } }

    companion object {
        /** So many letters are shown at most. */
        private const val MOST = 1_500_000
        private const val PAGE = "\uE000"
        private const val PAGES = "\uE001"
        private val SIDES = listOf("top", "left", "bottom", "right")
        private val INDENT = setOf("left", "right", "first", "tabs")
        private val LINK = Regex("^(?:https?|mailto|tel):", RegexOption.IGNORE_CASE)
        private val LINKS = Regex("HYPERLINK\\s+(\\\\l\\s+)?\"([^\"]+)\"")
        private val MARKS = mapOf(
            "yellow" to "#ffff00", "green" to "#00ff00", "cyan" to "#00ffff", "magenta" to "#ff00ff", "blue" to "#0000ff", "red" to "#ff0000", "darkBlue" to "#000080", "darkCyan" to "#008080", "darkGreen" to "#008000",
            "darkMagenta" to "#800080", "darkRed" to "#800000", "darkYellow" to "#808000", "darkGray" to "#808080", "lightGray" to "#c0c0c0", "black" to "#000000", "white" to "#ffffff",
        )

        /** 4 as "4", "d", "IV", "4th". */
        fun written(n: Int, format: String): String = when (format) {
            "lowerLetter", "upperLetter" -> if (n < 1) "$n" else ('a' + (n - 1) % 26).toString().repeat(minOf(20, (n - 1) / 26 + 1)).let { if (format == "upperLetter") it.uppercase(Locale.ROOT) else it }
            "lowerRoman", "upperRoman" -> if (n !in 1..4999) "$n" else {
                var v = n
                val s = StringBuilder()
                for ((k, r) in ROMAN) while (v >= k) { s.append(r); v -= k }
                if (format == "upperRoman") s.toString().uppercase(Locale.ROOT) else s.toString()
            }
            "decimalZero" -> n.toString().padStart(2, '0')
            "ordinal" -> "$n" + if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
            "none" -> ""
            "hindiNumbers" -> n.toString().map { if (it in '0'..'9') '\u0966' + (it - '0') else it }.joinToString("")
            "hindiVowels", "hindiConsonants" -> if (n in 1..33) ('\u0915' + n - 1).toString() else "$n"
            else -> "$n"
        }
        private val ROMAN = listOf(1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc", 50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i")
    }
}
