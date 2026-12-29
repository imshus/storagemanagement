package com.sift.clean

import java.io.File

/**
 * The old Word files (.doc, Word 97 to 2003): styles, lists, tables and pictures between the words.
 * Headers, drawings and notes are not read; those are seen in another app. Plain Kotlin so it can be
 * tested on a PC.
 */
object OldWord {
    private const val MOST = 80_000_000L
    private const val LETTERS = 1_500_000

    fun read(f: File): Paper {
        val streams = OfficeLock.Bare.read(f) ?: run {
            if (f.length() > MOST) throw WordPage.NotWord()
            val d = OleDisk(f.readBytes())
            listOf("WordDocument", "0Table", "1Table", "Data").mapNotNull { k -> d.stream(k)?.let { k to it } }.toMap()
        }
        val w = streams["WordDocument"] ?: throw WordPage.NotWord()
        if (w.size < 900 || u16(w, 0) != 0xA5EC) throw WordPage.NotWord()
        val t = streams[if (u16(w, 10) and 0x200 != 0) "1Table" else "0Table"] ?: throw WordPage.NotWord()
        return Doc(w, t, streams["Data"]).paper()
    }

    /** A piece of the text: where it stands in the file, and with how many bytes for a letter. */
    private class Piece(val from: Int, val to: Int, val at: Int, val wide: Boolean)
    /** The same look from [from] to [to], counted in bytes of the file. */
    private class Run(val from: Int, val to: Int, val style: Int, val sprms: ByteArray)

    private class Doc(private val w: ByteArray, private val t: ByteArray, private val data: ByteArray?) {
        /** The parts of the file have fixed places in a list at its beginning. */
        private fun place(i: Int) = i32(w, 154 + i * 8) to i32(w, 154 + i * 8 + 4)

        private val pieces = ArrayList<Piece>()
        private val css = LinkedHashMap<String, String>()
        private fun cls(s: String) = css.getOrPut(s) { "c${css.size}" }

        init {
            val (at, n) = place(33)
            var i = at
            while (i < at + n) {
                if (t[i].toInt() == 1) { i += 3 + u16(t, i + 1); continue }
                if (t[i].toInt() != 2) break
                val size = i32(t, i + 1)
                val count = (size - 4) / 12
                val b = i + 5
                for (k in 0 until count) {
                    val fc = i32(t, b + (count + 1) * 4 + k * 8 + 2)
                    val narrow = fc and 0x40000000 != 0
                    val from = i32(t, b + k * 4)
                    val to = i32(t, b + k * 4 + 4)
                    if (to > from) pieces.add(Piece(from, to, if (narrow) (fc and 0x3FFFFFFF) / 2 else fc and 0x3FFFFFFF, !narrow))
                }
                break
            }
            if (pieces.isEmpty()) throw WordPage.NotWord()
        }

        private fun <T> safe(none: T, work: () -> T): T = try { work() } catch (_: IndexOutOfBoundsException) { none } catch (_: NegativeArraySizeException) { none } catch (_: IllegalArgumentException) { none }

        // ------------------------------------------------- styles, fonts, lists

        private class Style(val on: Int, val par: ByteArray, val chr: ByteArray)

        private val styles: List<Style?> = safe(emptyList()) {
            val (at, n) = place(1)
            val base = u16(t, at + 4)
            var i = at + 2 + u16(t, at)
            val out = ArrayList<Style?>()
            while (i + 2 <= at + n && out.size < 4096) {
                val size = u16(t, i)
                i += 2
                out.add(if (size == 0) null else safe(null) {
                    val kind = u16(t, i + 2) and 15
                    var k = i + base
                    k += 2 + u16(t, k) * 2 + 2 // its name
                    fun part(): ByteArray { val l = u16(t, k); return t.copyOfRange(k + 2, k + 2 + l).also { k += 2 + l + (l and 1) } }
                    val par = if (kind == 1) part().let { if (it.size > 2) it.copyOfRange(2, it.size) else NONE } else NONE
                    Style(u16(t, i + 2) shr 4, par, if (kind == 1 || kind == 2) part() else NONE)
                })
                i += size + (size and 1)
            }
            out
        }
        /** The style with those it is based on, the most general first. */
        private fun chain(i: Int): List<Style> {
            val l = ArrayList<Style>()
            var s = styles.getOrNull(i)
            while (s != null && l.size < 12) { l.add(s); s = if (s.on == 0xFFF) null else styles.getOrNull(s.on) }
            return l.asReversed()
        }

        /** The font of letters whose style names none. */
        private val plain = safe(0) { u16(t, place(1).first + 14) }
        private val fonts: List<String> = safe(emptyList()) {
            var i = place(15).first
            val n = u16(t, i)
            i += 4
            (0 until n).map { val size = t[i].toInt() and 0xff; val name = StringBuilder(); var k = i + 40; while (k < i + size) { val c = u16(t, k); if (c == 0) break; name.append(c.toChar()); k += 2 }; i += size + 1; name.toString() }
        }

        private class Level(val start: Int, val kind: Int, val text: String, val par: ByteArray, val chr: ByteArray, val then: Int)
        /** For every list of the file its levels, by the number paragraphs call it. */
        private val lists: List<Pair<Int, List<Level>>> = safe(emptyList()) {
            val at = place(73).first
            val n = u16(t, at)
            if (place(73).second == 0) return@safe emptyList()
            var i = at + 2 + n * 28
            val byId = HashMap<Int, List<Level>>()
            for (k in 0 until n) {
                val head = at + 2 + k * 28
                byId[i32(t, head)] = (0 until if (t[head + 26].toInt() and 1 != 0) 1 else 9).map {
                    val chr = t[i + 24].toInt() and 0xff
                    val par = t[i + 25].toInt() and 0xff
                    val b = i + 28
                    val len = u16(t, b + par + chr)
                    val text = String(CharArray(len) { c -> u16(t, b + par + chr + 2 + c * 2).toChar() })
                    Level(i32(t, i), t[i + 4].toInt() and 0xff, text, t.copyOfRange(b, b + par), t.copyOfRange(b + par, b + par + chr), t[i + 15].toInt()).also { i = b + par + chr + 2 + len * 2 }
                }
            }
            val lfo = place(74).first
            (0 until i32(t, lfo)).map { k -> i32(t, lfo + 4 + k * 16).let { id -> id to byId[id].orEmpty() } }
        }
        private val counts = HashMap<Int, IntArray>()

        /** "2.", "a)", "•": the number of the next paragraph of a list. */
        private fun number(l: Lies, mark: Letters): String? {
            val (id, levels) = lists.getOrNull(l.list - 1) ?: return null
            val lv = levels.getOrNull(l.level) ?: return null
            val c = counts.getOrPut(id) { IntArray(9) { Int.MIN_VALUE } }
            c[l.level] = if (c[l.level] == Int.MIN_VALUE) lv.start else c[l.level] + 1
            for (k in l.level + 1..8) c[k] = Int.MIN_VALUE
            put(mark, lv.chr)
            val font = fonts.getOrNull(mark.font).orEmpty()
            val s = if (lv.kind == 23) lv.text.map { if (Paper.signs(font) || it.code in 0xF000..0xF0FF) Paper.sign(font.ifEmpty { "Symbol" }, it) else it.toString() }.joinToString("")
                else lv.text.map { x -> if (x.code < 9) levels.getOrNull(x.code)?.let { of -> WordFile.written(if (c[x.code] == Int.MIN_VALUE) of.start else c[x.code], KINDS[of.kind] ?: "decimal") }.orEmpty() else x.toString() }.joinToString("")
            if (s.isEmpty()) return null
            if (Paper.signs(font)) mark.font = -1
            val wide = if (lv.then == 0) maxOf(-l.first, 0f).let { if (it > 0) it else s.length * 6f + 9f } else 0f
            return "<span class=\"n ${cls(css(mark))}\" style=\"min-width:${Paper.n(wide)}pt\">${Paper.esc(s)}${if (lv.then == 1) " " else ""}</span>"
        }

        /** How letters (12) or paragraphs (13) look, from the pages of 512 bytes the file keeps them on. */
        private fun looks(i: Int): List<Run> {
            val (at, n) = place(i)
            val out = ArrayList<Run>()
            val count = (n - 4) / 8
            for (k in 0 until count) try {
                val p = i32(t, at + (count + 1) * 4 + k * 4) * 512
                val runs = w[p + 511].toInt() and 0xff
                for (r in 0 until runs) {
                    val from = i32(w, p + r * 4)
                    val to = i32(w, p + r * 4 + 4)
                    if (i == 12) {
                        val o = (w[p + (runs + 1) * 4 + r].toInt() and 0xff) * 2
                        out.add(Run(from, to, 0, if (o == 0) NONE else (w[p + o].toInt() and 0xff).let { w.copyOfRange(p + o + 1, p + o + 1 + it) }))
                    } else {
                        var o = (w[p + (runs + 1) * 4 + r * 13].toInt() and 0xff) * 2
                        if (o == 0) { out.add(Run(from, to, 0, NONE)); continue }
                        o += p
                        var size = (w[o].toInt() and 0xff) * 2 - 1
                        if (size < 0) { o++; size = (w[o].toInt() and 0xff) * 2 }
                        out.add(Run(from, to, u16(w, o + 1), if (size > 2) w.copyOfRange(o + 3, minOf(w.size, o + 1 + size)) else NONE))
                    }
                }
            } catch (_: IndexOutOfBoundsException) {}
            return out.sortedBy { it.from }
        }

        private fun find(l: List<Run>, at: Int): Run? {
            var a = 0
            var b = l.size - 1
            while (a <= b) { val m = (a + b) / 2; val r = l[m]; if (at < r.from) b = m - 1 else if (at >= r.to) a = m + 1 else return r }
            return null
        }

        /** Goes through a list of settings: number, and where its value begins. */
        private fun each(b: ByteArray, heard: (Int, Int) -> Unit) {
            var i = 0
            try {
                while (i + 2 <= b.size) {
                    val s = u16(b, i)
                    i += 2
                    heard(s, i)
                    i += when (s shr 13) { 0, 1 -> 1; 2, 4, 5 -> 2; 3 -> 4; 7 -> 3; else -> if (s == 0xD608) u16(b, i) + 1 else (b[i].toInt() and 0xff) + 1 }
                }
            } catch (_: IndexOutOfBoundsException) {}
        }

        private class Letters { var bold = false; var italic = false; var line = false; var cut = false; var size = 10f; var color = ""; var up = 0; var hidden = false; var caps = false; var small = false; var back = ""; var font = -1; var picture = -1 }

        private fun rgb(b: ByteArray, i: Int) = if (b[i + 3].toInt() != 0) "" else String.format(java.util.Locale.ROOT, "#%02x%02x%02x", b[i].toInt() and 0xff, b[i + 1].toInt() and 0xff, b[i + 2].toInt() and 0xff)

        private fun put(l: Letters, b: ByteArray, deep: Int = 0): Unit = l.run {
            each(b) { s, i ->
                val v = b[i].toInt() and 0xff
                fun on(was: Boolean) = when (v) { 0 -> false; 1 -> true; 0x81 -> !was; else -> was }
                when (s) {
                    0x0835 -> bold = on(bold)
                    0x0836 -> italic = on(italic)
                    0x0837 -> cut = on(cut)
                    0x083A -> small = on(small)
                    0x083B -> caps = on(caps)
                    0x083C -> hidden = on(hidden)
                    0x2A3E -> line = v != 0
                    0x4A43 -> size = u16(b, i) / 2f
                    0x4A4F -> font = u16(b, i)
                    0x2A48 -> up = v
                    0x2A42 -> color = COLORS.getOrElse(v) { "" }
                    0x2A0C -> back = COLORS.getOrElse(v) { "" }
                    0x6870 -> color = rgb(b, i)
                    0x6A03 -> picture = i32(b, i)
                    0x4A30 -> if (deep == 0) for (x in chain(u16(b, i))) put(l, x.chr, 1)
                }
            }
        }

        private fun letters(b: ByteArray, style: Int): Letters = Letters().apply { font = plain; for (s in chain(style)) put(this, s.chr); put(this, b) }

        private fun css(l: Letters): String = StringBuilder().apply {
            append("font:").append(if (l.italic) "italic " else "").append(if (l.bold) "700 " else "400 ").append(Paper.n(if (l.up != 0) l.size * .65f else l.size)).append("pt ").append(Paper.font(fonts.getOrNull(l.font).orEmpty())).append(";line-height:inherit;")
            if (l.line || l.cut) append("text-decoration:").append(listOfNotNull("underline".takeIf { l.line }, "line-through".takeIf { l.cut }).joinToString(" ")).append(';')
            // White words without the colour behind them would not be seen; the colour of a cell is added there.
            if (l.color == "#ffffff" && l.back.isEmpty()) append("color:var(--w,#000);") else if (l.color.isNotEmpty()) append("color:").append(l.color).append(';')
            if (l.back.isNotEmpty()) append("background:").append(l.back).append(';')
            if (l.up == 1) append("vertical-align:super;") else if (l.up == 2) append("vertical-align:sub;")
            if (l.caps) append("text-transform:uppercase;") else if (l.small) append("font-variant:small-caps;")
        }.toString()

        private var shown = 0
        /** A picture between the words, when it is of a kind the phone can show. */
        private fun picture(at: Int): String = safe("") {
            val d = data ?: return@safe ""
            val size = i32(d, at)
            val head = u16(d, at + 4)
            if (at < 0 || size <= head || at + size > d.size) return@safe ""
            fun begins(i: Int, vararg x: Int) = x.indices.all { d[i + it] == x[it].toByte() }
            val from = (at + head until at + size - 8).firstOrNull { begins(it, 0x89, 0x50, 0x4E, 0x47, 0x0D) || begins(it, 0xFF, 0xD8, 0xFF) } ?: return@safe ""
            val bytes = at + size - from
            if (shown + bytes > PICTURES) return@safe ""
            shown += bytes
            val w = u16(d, at + 28) / 20f * u16(d, at + 32) / 1000
            val h = u16(d, at + 30) / 20f * u16(d, at + 34) / 1000
            "<img alt=\"\" style=\"max-width:100%;width:${Paper.n(w)}pt;${if (w <= 451f) "height:${Paper.n(h)}pt" else ""}\" src=\"data:image/${if (d[from] == 0x89.toByte()) "png" else "jpeg"};base64,${java.util.Base64.getEncoder().encodeToString(d.copyOfRange(from, from + bytes))}\">"
        }

        private class Lies {
            var side = 0; var left = 0f; var right = 0f; var first = 0f; var before = 0f; var after = 0f; var line = 1.2f; var table = false; var rowEnd = false; var fresh = false; var near = false
            var list = 0; var level = 0
            /** Where tabs go (in twentieths of a point), and of what kind they are. */
            val tabs = java.util.TreeMap<Int, Int>()
            /** Of a row: where its cells begin and end, what is behind them, whether they go on downwards, and its lines. */
            var edges: List<Float> = emptyList(); var backs: List<String> = emptyList(); var down: List<Int> = emptyList(); var lines: Boolean? = null
        }

        private fun put(l: Lies, b: ByteArray): Unit = l.run {
            each(b) { s, i ->
                fun pt() = u16(b, i).toShort() / 20f
                when (s) {
                    0x2403, 0x2461 -> side = b[i].toInt()
                    0x840F, 0x845E -> left = pt()
                    0x840E, 0x845D -> right = pt()
                    0x8411, 0x8460 -> first = pt()
                    0xA413 -> before = pt()
                    0xA414 -> after = pt()
                    0x6412 -> line = if (u16(b, i + 2) == 1) u16(b, i).toShort() / 200f else 1.2f
                    0x246D -> near = b[i].toInt() != 0
                    0x2416 -> table = b[i].toInt() != 0
                    0x2417 -> rowEnd = b[i].toInt() != 0
                    0x2407 -> fresh = b[i].toInt() != 0
                    0x460B -> list = u16(b, i).let { if (it > 2046) 0 else it }
                    0xC60D, 0xC615 -> {
                        val gone = b[i + 1].toInt() and 0xff
                        for (k in 0 until gone) tabs.remove(u16(b, i + 2 + k * 2).toShort().toInt())
                        val at = i + 2 + gone * if (s == 0xC615) 4 else 2
                        val n = b[at].toInt() and 0xff
                        for (k in 0 until n) tabs[u16(b, at + 1 + k * 2).toShort().toInt()] = b[at + 1 + n * 2 + k].toInt() and 63
                    }
                    0x260A -> level = (b[i].toInt() and 15).coerceAtMost(8)
                    0xD608 -> {
                        val n = b[i + 2].toInt() and 0xff
                        edges = (0..n).map { k -> u16(b, i + 3 + k * 2).toShort() / 20f }
                        val c = i + 3 + (n + 1) * 2
                        val has = (0 until n).filter { c + it * 20 + 20 <= b.size }
                        down = has.map { k -> (u16(b, c + k * 20) shr 5) and 3 }
                        if (has.any { k -> (0..3).any { x -> b[c + k * 20 + 5 + x * 4].toInt().let { it != 0 && it != -1 } } }) lines = true
                    }
                    0xD605 -> lines = lines == true || (0..5).any { b[i + 2 + it * 4].toInt().let { x -> x != 0 && x != -1 } }
                    0xD613 -> lines = lines == true || (0..5).any { b[i + 6 + it * 8].toInt().let { x -> x != 0 && x != -1 } }
                    0xD612 -> backs = (0 until (b[i].toInt() and 0xff) / 10).map { k -> rgb(b, i + 1 + k * 10 + 4) }
                }
            }
        }

        private fun lies(r: Run?): Lies {
            fun all(level: Level?) = Lies().apply { for (s in chain(r?.style ?: 0)) put(this, s.par); level?.let { put(this, it.par) }; r?.let { put(this, it.sprms) } }
            val l = all(null)
            // A list moves the paragraph too, unless the paragraph says it itself.
            return if (l.list == 0) l else all(lists.getOrNull(l.list - 1)?.second?.getOrNull(l.level))
        }

        /** Words between tabs begin where the paragraph says; how wide words are is only guessed. */
        private fun tabs(html: String, l: Lies, size: Float, numbered: Boolean): String {
            if (TAB !in html) return html
            val lines = html.split("<br>")
            val out = StringBuilder()
            for ((i, line) in lines.withIndex()) {
                val seg = line.split(TAB)
                val from = if (i == 0 && !numbered) l.left + l.first else l.left
                var x = from
                val here = StringBuilder()
                var wide = false
                for ((k, part) in seg.withIndex()) {
                    if (k == seg.size - 1) { here.append("<span>").append(part).append("</span>"); break }
                    val need = part.replace(TAGS, "").length * size * .5f
                    val at = (x + need + 1.5f) * 20
                    val hang = (l.left * 20).takeIf { l.first < 0 && it > at }
                    val stop = l.tabs.entries.firstOrNull { it.key > at }?.takeIf { hang == null || it.key < hang }
                    val to = (stop?.key?.toFloat() ?: hang ?: ((Math.floor((at / 720).toDouble()).toFloat() + 1) * 720)) / 20
                    val lead = when (stop?.value?.shr(3) ?: 0) { 0 -> null; 1, 5 -> "dotted"; 2 -> "dashed"; else -> "solid" }
                    if ((stop?.value ?: 0) and 7 in 1..3 && !numbered) {
                        wide = true
                        here.append("<span>").append(part).append("</span><span class=g").append(if (lead != null) " style=\"border-bottom:1px $lead #000;margin:0 2pt .25em\"" else "").append("></span>")
                    } else if (lead != null) here.append(part).append("<span class=x style=\"width:${Paper.n(maxOf(4f, to - x - need))}pt;border-bottom:1px $lead #000\">&nbsp;</span>")
                    else here.append("<span class=x style=\"min-width:${Paper.n(to - x)}pt\">").append(part).append("</span>")
                    x = to
                }
                if (wide) out.append("<span class=fl style=\"margin-left:${Paper.n(from - l.left)}pt\">").append(here).append("</span>")
                else { out.append(here); if (i < lines.size - 1) out.append("<br>") }
            }
            return out.toString()
        }

        /** Paper size and margins, for every part of the text that has its own. */
        private class Section(val end: Int) { var w = 612f; var h = 792f; var l = 90f; var r = 90f; var t = 72f; var b = 72f }
        private val sections: List<Section> = safe(emptyList()) {
            val (at, size) = place(6)
            val n = (size - 4) / 16
            (0 until n).map { k ->
                Section(i32(t, at + 4 + k * 4)).apply {
                    val fc = i32(this@Doc.t, at + (n + 1) * 4 + k * 12 + 2)
                    val own = if (fc > 0) this@Doc.w.copyOfRange(fc + 2, minOf(this@Doc.w.size, fc + 2 + u16(this@Doc.w, fc))) else NONE
                    each(own) { s, i ->
                        val v = if (i + 1 < own.size) u16(own, i).toShort() / 20f else 0f
                        when (s) { 0xB01F -> w = v.coerceIn(72f, 2400f); 0xB020 -> h = v.coerceIn(72f, 2400f); 0xB021 -> l = v.coerceIn(0f, 400f); 0xB022 -> r = v.coerceIn(0f, 400f); 0x9023 -> this.t = Math.abs(v).coerceAtMost(400f); 0x9024 -> b = Math.abs(v).coerceAtMost(400f) }
                    }
                }
            }
        }

        private class Row(val cells: List<String>, val lies: Lies)

        private fun table(rows: List<Row>): String {
            // Rows can be cut at different places: all their places together make the columns.
            val at = ArrayList<Float>()
            for (e in rows.flatMap { it.lies.edges }.sorted()) if (at.isEmpty() || e - at.last() > 2f) at.add(e)
            fun col(e: Float) = at.indices.minByOrNull { Math.abs(at[it] - e) } ?: 0
            val lines = rows.any { it.lies.lines == true } || rows.none { it.lies.lines == false }
            val out = StringBuilder("<table class=").append(cls("margin:0 0 0 ${Paper.n(maxOf(-20f, at.firstOrNull() ?: 0f))}pt;" + if (at.size > 1) "table-layout:fixed;width:${Paper.n(at.last() - at[0])}pt;" else "")).append('>')
            if (at.size > 1) { out.append("<colgroup>"); for (k in 1 until at.size) out.append("<col style=\"width:${Paper.n(at[k] - at[k - 1])}pt\">"); out.append("</colgroup>") }
            for ((r, row) in rows.withIndex()) {
                out.append("<tr>")
                val e = row.lies.edges
                for ((i, c) in row.cells.withIndex()) {
                    if (e.size > row.cells.size && row.lies.down.getOrNull(i) == 1 && r > 0) continue // belongs to the one above
                    val span = if (i + 1 < e.size) maxOf(1, col(e[i + 1]) - col(e[i])) else 1
                    if (i == 0 && e.isNotEmpty() && col(e[0]) > 0) out.append("<td colspan=${col(e[0])}></td>")
                    var down = 1
                    if (row.lies.down.getOrNull(i) == 3) while (r + down < rows.size && rows[r + down].lies.let { x -> x.edges.indexOfFirst { Math.abs(it - e[i]) < 2f }.let { k -> k >= 0 && x.down.getOrNull(k) == 1 } }) down++
                    val back = row.lies.backs.getOrNull(i).orEmpty()
                    out.append("<td class=").append(cls("padding:0 5.4pt;" + (if (lines) "border:.5pt solid #7f7f7f;" else "") + if (back.isEmpty()) "" else "background:$back;--w:#fff;"))
                    if (span > 1) out.append(" colspan=").append(span)
                    if (down > 1) out.append(" rowspan=").append(down)
                    out.append('>').append(c).append("</td>")
                }
                out.append("</tr>")
            }
            return out.append("</table>").toString()
        }

        fun paper(): Paper {
            val size = i32(w, 76)
            val chars = looks(12)
            val pars = looks(13)
            val out = StringBuilder()
            val pages = ArrayList<Pair<String, Section>>()
            var now = 0
            var after = 0f
            var last = -1
            fun page() { if (out.isNotEmpty()) { pages.add(out.toString() to (sections.firstOrNull { it.end > now } ?: sections.lastOrNull() ?: Section(0))); out.setLength(0) }; after = 0f }
            // The table that is being read: rows of cells.
            val rows = ArrayList<Row>()
            val row = ArrayList<String>()
            val cell = StringBuilder()
            var under = 0f // the room below the last paragraph of a cell
            fun table() {
                if (rows.isEmpty()) return
                if (after > 0) out.append("<div style=\"height:${Paper.n(after)}pt\"></div>")
                out.append(table(rows))
                rows.clear()
                after = 0f
                last = -1
            }

            val par = StringBuilder()
            val run = StringBuilder()
            var look: Run? = null
            var letters = 0
            val orders = ArrayList<Boolean>() // for every open field: is its order being read?
            var styleNow = 0
            fun flush() {
                if (run.isEmpty()) return
                val l = letters(look?.sprms ?: NONE, styleNow)
                if (!l.hidden) run.toString().split('\t').forEachIndexed { i, x ->
                    if (i > 0) par.append(TAB)
                    if (x.isNotEmpty()) par.append("<span class=").append(cls(css(l))).append('>').append(Paper.esc(x)).append("</span>")
                }
                run.setLength(0)
            }
            fun end(p: Run?, inCell: Boolean) {
                flush()
                val l = lies(p)
                if (l.rowEnd) { rows.add(Row(row.toList(), l)); row.clear(); cell.setLength(0); par.setLength(0); under = 0f; return }
                val style = p?.style ?: 0
                val mine = l.table || inCell
                if (!mine) { table(); if (l.fresh) page() }
                val base = letters(NONE, style)
                val c = StringBuilder(css(base)).append("line-height:${Paper.n(l.line)};")
                when (l.side) { 1 -> c.append("text-align:center;"); 2 -> c.append("text-align:right;"); 3 -> c.append("text-align:justify;") }
                if (l.left != 0f) c.append("margin-left:${Paper.n(l.left)}pt;")
                if (l.right != 0f) c.append("margin-right:${Paper.n(l.right)}pt;")
                if (l.first != 0f) c.append("text-indent:${Paper.n(l.first)}pt;")
                val had = if (mine) under else after
                // Paragraphs of one style can stand close together, as in most lists.
                val top = if (l.near && last == style) 0f else maxOf(had, l.before)
                val to = if (mine) cell else out
                to.append("<div class=\"p ").append(cls(c.toString())).append('"').append(if (top > 0) " style=\"margin-top:${Paper.n(top)}pt\"" else "").append('>')
                if (l.list > 0) number(l, base)?.let { to.append(it) }
                to.append(if (par.isEmpty()) "<br>" else tabs(par.toString(), l, base.size, l.list > 0)).append("</div>")
                par.setLength(0)
                last = style
                if (mine) under = l.after else after = l.after
                if (inCell) { if (under > 0) cell.append("<div style=\"height:${Paper.n(under)}pt\"></div>"); row.add(cell.toString()); cell.setLength(0); under = 0f; last = -1 }
            }

            loop@ for (pc in pieces) {
                val step = if (pc.wide) 2 else 1
                for (k in 0 until pc.to - pc.from) {
                    if (pc.from + k >= size || letters > LETTERS) break@loop
                    now = pc.from + k
                    val at = pc.at + k * step
                    if (at + step > w.size) break@loop
                    val c = if (pc.wide) u16(w, at).toChar() else (w[at].toInt() and 0xff).let { if (it in 0x80..0x9F) WINDOWS[it - 0x80] else it.toChar() }
                    val r = look
                    if (r == null || at < r.from || at >= r.to) { flush(); look = find(chars, at); styleNow = find(pars, at)?.style ?: 0 }
                    when (c.code) {
                        0x13 -> { flush(); orders.add(true) }
                        0x14 -> { flush(); if (orders.isNotEmpty()) orders[orders.size - 1] = false }
                        0x15 -> { flush(); if (orders.isNotEmpty()) orders.removeAt(orders.size - 1) }
                        0x0D -> if (orders.none { it }) end(find(pars, at), inCell = false)
                        0x07 -> end(find(pars, at), inCell = true)
                        0x0C -> { flush(); if (par.isNotEmpty()) end(find(pars, at), inCell = false); table(); page() }
                        0x0B -> if (orders.none { it }) { flush(); par.append("<br>") }
                        0x1E -> run.append('\u2011')
                        0x1F -> run.append('\u00AD')
                        0x01 -> if (orders.none { it }) { flush(); letters(look?.sprms ?: NONE, styleNow).picture.let { if (it >= 0) par.append(picture(it)) } }
                        0x08, 0x02, 0x05 -> {} // drawings, notes
                        else -> if (orders.none { it } && (c >= ' ' || c == '\t')) { run.append(c); letters++ }
                    }
                }
            }
            flush()
            if (par.isNotEmpty()) end(null, inCell = false)
            table()
            page()
            if (pages.isEmpty()) throw WordPage.NotWord()
            val html = pages.joinToString("") { (x, s) -> "<div class=page style=\"width:${Paper.n(s.w)}pt;min-height:${Paper.n(s.h)}pt;padding:${Paper.n(s.t)}pt ${Paper.n(s.r)}pt ${Paper.n(s.b)}pt ${Paper.n(s.l)}pt;font:400 10pt/1.2 sans-serif\"><div>$x</div></div>" }
            val more = if (letters > LETTERS) "<div class=page><div class=more>This is only the first part. Tap Open for the rest.</div></div>" else ""
            return Paper(html + more, css.entries.joinToString("") { ".${it.value}{${it.key}}" }, Paper.px(pages.maxOf { it.second.w }))
        }
    }

    /** So many bytes of pictures are shown at most. */
    private const val PICTURES = 12_000_000
    private val KINDS = mapOf(0 to "decimal", 1 to "upperRoman", 2 to "lowerRoman", 3 to "upperLetter", 4 to "lowerLetter", 5 to "ordinal", 22 to "decimalZero", 255 to "none")
    private const val TAB = '\u0001'
    private val TAGS = Regex("<[^>]*>")
    private val NONE = ByteArray(0)
    private val COLORS = listOf("", "#000000", "#0000ff", "#00ffff", "#00ff00", "#ff00ff", "#ff0000", "#ffff00", "#ffffff", "#000080", "#008080", "#008000", "#800080", "#800000", "#808000", "#808080", "#c0c0c0")
    private const val WINDOWS = "\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178"
}
