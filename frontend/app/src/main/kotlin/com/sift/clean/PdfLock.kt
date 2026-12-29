package com.sift.clean

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Opens a PDF that has a password, for phones whose Android cannot: writes the same PDF without its lock.
 * Knows RC4 and AES, 40 to 256 bits (all that Acrobat, banks and Aadhaar use). The objects are found by
 * reading the file from the front, so a damaged table of contents does not matter. Plain Kotlin so it
 * can be tested on a PC.
 */
object PdfLock {
    /** The lock is of a kind that is not known here. */
    class Unknown : Exception("this lock is not known")

    private const val MOST = 120_000_000L

    /** Whether the file is locked in any way; many can be read without a password all the same. */
    fun locked(f: File): Boolean = f.length() <= MOST && try { Reader(f.readBytes()).trailer()["Encrypt"] != null } catch (_: Exception) { false }

    /** Writes the open PDF to [to]. */
    fun open(f: File, password: String, to: File) {
        if (f.length() > MOST) throw Unknown()
        val r = Reader(f.readBytes())
        BufferedOutputStream(to.outputStream(), 1 shl 16).use { r.write(password, it) }
    }

    // ------------------------------------------------------ what a PDF is made of

    /** A number, true, false, null, or an operator: written again as it is. */
    private class Raw(val s: String)
    private class Name(val s: String)
    private class Text(val b: ByteArray)
    private class Ref(val n: Int, val g: Int)
    private class Dict : LinkedHashMap<String, Any>()
    private class Obj(val n: Int, val g: Int, val v: Any, /** Where its stream begins and ends; -1 = it has none. */ val from: Int, val to: Int)

    private class Reader(private val b: ByteArray) {
        private val objects = LinkedHashMap<Int, Obj>()
        private val trailers = ArrayList<Dict>()
        private var at = 0

        init { scan() }

        private fun space(c: Int) = c == 32 || c == 10 || c == 13 || c == 9 || c == 12 || c == 0
        private fun cut(c: Int) = space(c) || c == '('.code || c == ')'.code || c == '<'.code || c == '>'.code || c == '['.code || c == ']'.code || c == '{'.code || c == '}'.code || c == '/'.code || c == '%'.code
        private fun c(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1

        private fun skip() {
            while (at < b.size) {
                val c = c(at)
                if (space(c)) at++ else if (c == '%'.code) { while (at < b.size && c(at) != 10 && c(at) != 13) at++ } else return
            }
        }

        private fun word(): String { val s = at; while (at < b.size && !cut(c(at))) at++; return String(b, s, at - s, Charsets.ISO_8859_1) }
        private fun here(s: String) = at + s.length <= b.size && s.indices.all { b[at + it] == s[it].code.toByte() }

        /** The next value; null at the end of a list. */
        private fun value(depth: Int = 0): Any? {
            if (depth > 200) throw Unknown()
            skip()
            return when (c(at)) {
                -1, ']'.code, '}'.code, ')'.code -> null
                '/'.code -> { at++; Name(word()) }
                '('.code -> Text(literal())
                '['.code -> {
                    at++
                    val l = ArrayList<Any>()
                    while (true) { val v = value(depth + 1) ?: break; if (v is Raw && v.s == "R" && l.size >= 2) ref(l) else l.add(v) }
                    if (c(at) == ']'.code) at++
                    l
                }
                '<'.code -> if (c(at + 1) == '<'.code) {
                    at += 2
                    val l = ArrayList<Any>()
                    while (true) {
                        skip()
                        if (c(at) == '>'.code) { at += if (c(at + 1) == '>'.code) 2 else 1; break }
                        val v = value(depth + 1) ?: break
                        if (v is Raw && v.s == "R" && l.size >= 2) ref(l) else l.add(v)
                    }
                    Dict().also { d -> var i = 0; while (i + 1 < l.size) { val k = l[i]; if (k is Name) { d[k.s] = l[i + 1]; i += 2 } else i++ } }
                } else {
                    at++
                    val o = ByteArrayOutputStream()
                    var high = -1
                    while (at < b.size && c(at) != '>'.code) {
                        val x = Character.digit(c(at++), 16)
                        if (x < 0) continue
                        if (high < 0) high = x else { o.write(high * 16 + x); high = -1 }
                    }
                    if (high >= 0) o.write(high * 16)
                    at++
                    Text(o.toByteArray())
                }
                '>'.code -> null
                else -> word().let { if (it.isEmpty()) { at++; Raw("null") } else Raw(it) }
            }
        }

        /** "12 0 R" is one thing. */
        private fun ref(l: ArrayList<Any>) {
            val g = (l.removeAt(l.size - 1) as? Raw)?.s?.toIntOrNull() ?: 0
            val n = (l.removeAt(l.size - 1) as? Raw)?.s?.toIntOrNull() ?: 0
            l.add(Ref(n, g))
        }

        private fun literal(): ByteArray {
            at++
            val o = ByteArrayOutputStream()
            var depth = 1
            while (at < b.size) {
                val c = c(at++)
                when (c) {
                    '('.code -> { depth++; o.write(c) }
                    ')'.code -> { if (--depth == 0) return o.toByteArray(); o.write(c) }
                    '\\'.code -> when (val e = c(at++)) {
                        'n'.code -> o.write(10)
                        'r'.code -> o.write(13)
                        't'.code -> o.write(9)
                        'b'.code -> o.write(8)
                        'f'.code -> o.write(12)
                        13 -> if (c(at) == 10) at++
                        10 -> {}
                        in '0'.code..'7'.code -> {
                            var v = e - '0'.code
                            var k = 0
                            while (k++ < 2 && c(at) in '0'.code..'7'.code) v = v * 8 + c(at++) - '0'.code
                            o.write(v and 0xff)
                        }
                        else -> if (e >= 0) o.write(e)
                    }
                    13 -> { if (c(at) == 10) at++; o.write(10) }
                    else -> o.write(c)
                }
            }
            return o.toByteArray()
        }

        /** Goes through the file and remembers every "12 0 obj"; a later one of the same number replaces it. */
        private fun scan() {
            while (at < b.size) {
                skip()
                val c = c(at)
                if (c in '0'.code..'9'.code) {
                    val start = at
                    val n = word().toIntOrNull()
                    skip()
                    val g = if (c(at) in '0'.code..'9'.code) word().toIntOrNull() else null
                    skip()
                    if (n != null && g != null && here("obj")) { at += 3; obj(n, g) } else if (at == start) at++
                } else if (here("trailer")) {
                    at += 7
                    (value() as? Dict)?.let { trailers.add(it) }
                } else if (at < b.size) { if (cut(c)) at++ else word() }
            }
        }

        private fun obj(n: Int, g: Int) {
            val v = value() ?: Raw("null")
            skip()
            if (v !is Dict || !here("stream")) { objects.remove(n); objects[n] = Obj(n, g, v, -1, -1); return }
            at += 6
            if (c(at) == 13) at++
            if (c(at) == 10) at++
            val from = at
            // The length may stand in an object that comes later in the file.
            val said = (v["Length"] as? Raw)?.s?.toIntOrNull() ?: (v["Length"] as? Ref)?.let { number(it.n) } ?: -1
            var to = from + said
            if (said < 0 || to > b.size || !endsAt(to)) {
                to = find("endstream", from).let { if (it < 0) b.size else it }
                if (to > from && c(to - 1) == 10) to--
                if (to > from && c(to - 1) == 13) to--
            }
            at = find("endstream", to).let { if (it < 0) b.size else it + 9 }
            objects.remove(n)
            objects[n] = Obj(n, g, v, from, to)
            if ((v["Type"] as? Name)?.s == "XRef") trailers.add(v)
        }

        private fun endsAt(i: Int): Boolean { var k = i; while (k < i + 4 && space(c(k))) k++; val was = at; at = k; return here("endstream").also { at = was } }

        /** A number that is an object of its own: "12 0 obj 345 endobj". */
        private fun number(n: Int): Int? {
            (objects[n]?.v as? Raw)?.let { return it.s.toIntOrNull() }
            val was = at
            var i = find("$n 0 obj", at)
            while (i > 0 && c(i - 1) in '0'.code..'9'.code) i = find("$n 0 obj", i + 1)
            if (i < 0) return null
            at = i + "$n 0 obj".length
            skip()
            return word().toIntOrNull().also { at = was }
        }

        private fun find(s: String, from: Int): Int {
            val first = s[0].code.toByte()
            var i = maxOf(0, from)
            outer@ while (i <= b.size - s.length) {
                if (b[i] != first) { i++; continue }
                for (k in 1 until s.length) if (b[i + k] != s[k].code.toByte()) { i++; continue@outer }
                return i
            }
            return -1
        }

        /** What stands at the end of the file: where the document begins, and its lock. */
        fun trailer(): Map<String, Any> {
            val all = LinkedHashMap<String, Any>()
            for (t in trailers) for (k in listOf("Root", "Info", "ID", "Encrypt")) t[k]?.let { all[k] = it }
            return all
        }

        private fun look(v: Any?): Any? = if (v is Ref) objects[v.n]?.v else v
        private fun Map<String, Any>.int(k: String, or: Int) = (look(this[k]) as? Raw)?.s?.toDoubleOrNull()?.toInt() ?: or
        private fun Map<String, Any>.name(k: String) = (look(this[k]) as? Name)?.s
        private fun Map<String, Any>.text(k: String) = (look(this[k]) as? Text)?.b ?: throw Unknown()

        // ------------------------------------------------------------- the key

        private enum class Way { NONE, RC4, AES, AES256 }
        private var key = ByteArray(0)
        private var strings = Way.RC4
        private var streams = Way.RC4
        private var meta = true

        private val PAD = intArrayOf(
            0x28, 0xBF, 0x4E, 0x5E, 0x4E, 0x75, 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF, 0xFA, 0x01, 0x08,
            0x2E, 0x2E, 0x00, 0xB6, 0xD0, 0x68, 0x3E, 0x80, 0x2F, 0x0C, 0xA9, 0xFE, 0x64, 0x53, 0x69, 0x7A,
        ).let { p -> ByteArray(32) { p[it].toByte() } }

        private fun unlock(password: String) {
            val t = trailer()
            val e = look(t["Encrypt"]) as? Dict ?: throw Unknown()
            if (e.name("Filter") != "Standard") throw Unknown()
            val v = e.int("V", 0)
            val r = e.int("R", 2)
            meta = (look(e["EncryptMetadata"]) as? Raw)?.s != "false"
            var bits = e.int("Length", 40).let { if (it < 40) it * 8 else it }
            if (v == 1) bits = 40
            if (v >= 4) {
                val kinds = look(e["CF"]) as? Dict ?: Dict()
                fun way(k: String): Way {
                    val n = e.name(k) ?: return Way.NONE
                    if (n == "Identity") return Way.NONE
                    return when ((look(kinds[n]) as? Dict)?.name("CFM")) { "V2" -> Way.RC4; "AESV2" -> Way.AES; "AESV3" -> Way.AES256; "None" -> Way.NONE; else -> throw Unknown() }
                }
                strings = way("StrF")
                streams = way("StmF")
                if (v == 4) bits = 128
            } else if (v !in 1..3) throw Unknown()
            val o = e.text("O")
            val u = e.text("U")
            if (v >= 5) return unlock256(password, r, o, u, e)
            val n = bits / 8
            val id = ((look(t["ID"]) as? List<*>)?.firstOrNull()?.let(::look) as? Text)?.b ?: ByteArray(0)
            val p = (look(e["P"]) as? Raw)?.s?.toLongOrNull()?.toInt() ?: 0
            val word = password.toByteArray(Charsets.ISO_8859_1)
            for (w in listOf(word, owner(word, o, r, n))) {
                val k = key(w, o, p, id, r, n)
                if (right(k, u, id, r)) { key = k; return }
            }
            throw WrongPassword()
        }

        private fun padded(w: ByteArray) = (w + PAD).copyOf(32)

        private fun key(word: ByteArray, o: ByteArray, p: Int, id: ByteArray, r: Int, n: Int): ByteArray {
            val m = MessageDigest.getInstance("MD5")
            m.update(padded(word))
            m.update(o, 0, 32)
            m.update(byteArrayOf(p.toByte(), (p shr 8).toByte(), (p shr 16).toByte(), (p shr 24).toByte()))
            m.update(id)
            if (r >= 4 && !meta) m.update(ByteArray(4) { -1 })
            var h = m.digest()
            if (r >= 3) repeat(50) { m.update(h, 0, n); h = m.digest() }
            return h.copyOf(n)
        }

        private fun right(k: ByteArray, u: ByteArray, id: ByteArray, r: Int): Boolean {
            if (r == 2) return Rc4(k).run(PAD).contentEquals(u.copyOf(32))
            val m = MessageDigest.getInstance("MD5")
            m.update(PAD)
            var x = m.digest(id)
            for (i in 0..19) x = Rc4(ByteArray(k.size) { (k[it].toInt() xor i).toByte() }).run(x)
            return x.contentEquals(u.copyOf(16))
        }

        /** The password of the owner opens the file too: it leads to the one of the reader. */
        private fun owner(word: ByteArray, o: ByteArray, r: Int, n: Int): ByteArray {
            val m = MessageDigest.getInstance("MD5")
            var h = m.digest(padded(word))
            if (r >= 3) repeat(50) { h = m.digest(h) }
            val k = h.copyOf(n)
            var x = o.copyOf(32)
            if (r == 2) x = Rc4(k).run(x) else for (i in 19 downTo 0) x = Rc4(ByteArray(n) { (k[it].toInt() xor i).toByte() }).run(x)
            return x
        }

        private fun unlock256(password: String, r: Int, o: ByteArray, u: ByteArray, e: Dict) {
            val w = java.text.Normalizer.normalize(password, java.text.Normalizer.Form.NFKC).toByteArray(Charsets.UTF_8).let { if (it.size > 127) it.copyOf(127) else it }
            val none = ByteArray(0)
            val u48 = u.copyOf(48)
            fun hash(salt: ByteArray, more: ByteArray) = if (r >= 6) hash6(w, salt, more) else MessageDigest.getInstance("SHA-256").run { update(w); update(salt); digest(more) }
            val (k, locked) = when {
                hash(u.copyOfRange(32, 40), none).contentEquals(u.copyOf(32)) -> hash(u.copyOfRange(40, 48), none) to e.text("UE")
                hash(o.copyOfRange(32, 40), u48).contentEquals(o.copyOf(32)) -> hash(o.copyOfRange(40, 48), u48) to e.text("OE")
                else -> throw WrongPassword()
            }
            key = Cipher.getInstance("AES/CBC/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), IvParameterSpec(ByteArray(16))); doFinal(locked, 0, 32) }
        }

        /** The slow way of PDF 2.0. */
        private fun hash6(w: ByteArray, salt: ByteArray, more: ByteArray): ByteArray {
            var k = MessageDigest.getInstance("SHA-256").run { update(w); update(salt); digest(more) }
            var i = 0
            while (true) {
                val one = w + k + more
                val all = ByteArray(one.size * 64) { one[it % one.size] }
                val x = Cipher.getInstance("AES/CBC/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, 0, 16, "AES"), IvParameterSpec(k, 16, 16)); doFinal(all) }
                val kind = (0 until 16).sumOf { x[it].toInt() and 0xff } % 3
                k = MessageDigest.getInstance(when (kind) { 0 -> "SHA-256"; 1 -> "SHA-384"; else -> "SHA-512" }).digest(x)
                i++
                if (i >= 64 && (x[x.size - 1].toInt() and 0xff) <= i - 32) break
            }
            return k.copyOf(32)
        }

        private fun plain(way: Way, n: Int, g: Int, x: ByteArray, from: Int = 0, size: Int = x.size - from): ByteArray {
            if (way == Way.NONE) return x.copyOfRange(from, from + size)
            val k = if (way == Way.AES256) key else MessageDigest.getInstance("MD5").run {
                update(key)
                update(byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), g.toByte(), (g shr 8).toByte()))
                if (way == Way.AES) update("sAlT".toByteArray())
                digest().copyOf(minOf(16, key.size + 5))
            }
            if (way == Way.RC4) return Rc4(k).run(x, from, size)
            val len = (size - 16) / 16 * 16
            if (len <= 0) return ByteArray(0)
            val out = Cipher.getInstance("AES/CBC/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), IvParameterSpec(x, from, 16)); doFinal(x, from + 16, len) }
            val pad = out.last().toInt() and 0xff
            return if (pad in 1..16) out.copyOf(out.size - pad) else out
        }

        // ------------------------------------------------------------- writing

        private class Counted(private val o: OutputStream) {
            var n = 0L
            fun put(s: String) = put(s.toByteArray(Charsets.ISO_8859_1))
            fun put(x: ByteArray) { o.write(x); n += x.size }
        }

        private fun show(v: Any, n: Int, g: Int, s: StringBuilder, open: Boolean) {
            when (v) {
                is Raw -> s.append(v.s)
                is Name -> s.append('/').append(v.s)
                is Ref -> s.append(v.n).append(' ').append(v.g).append(" R")
                is Text -> { s.append('<'); for (x in if (open) plain(strings, n, g, v.b) else v.b) { s.append(HEX[(x.toInt() shr 4) and 15]).append(HEX[x.toInt() and 15]) }; s.append('>') }
                is Dict -> { s.append("<<"); for ((k, x) in v) { s.append('/').append(k).append(' '); show(x, n, g, s, open); s.append('\n') }; s.append(">>") }
                is List<*> -> { s.append('['); for (x in v) { show(x!!, n, g, s, open); s.append(' ') }; s.append(']') }
            }
        }

        fun write(password: String, to: OutputStream) {
            unlock(password)
            val t = trailer()
            val lock = (t["Encrypt"] as? Ref)?.n
            val o = Counted(to)
            o.put("%PDF-1.7\n%\u00E2\u00E3\u00CF\u00D3\n")
            // Kind 1: where an object begins. Kind 2: which bundle it lies in, and at which place.
            val places = java.util.TreeMap<Int, LongArray>()
            // In the order of the file: what comes later replaces what was there before.
            for (x in objects.values) {
                val kind = ((x.v as? Dict)?.get("Type") as? Name)?.s
                if (x.n == lock || kind == "XRef" && x.from >= 0) continue
                val s = StringBuilder()
                val here = longArrayOf(1, o.n, x.g.toLong())
                if (x.from < 0) {
                    s.append(x.n).append(' ').append(x.g).append(" obj\n")
                    show(x.v, x.n, x.g, s, true)
                    o.put(s.append("\nendobj\n").toString())
                } else {
                    val d = x.v as Dict
                    val own = (d["Filter"] as? Name)?.s == "Crypt" || (d["Filter"] as? List<*>)?.any { (it as? Name)?.s == "Crypt" } == true
                    val data = plain(if (kind == "Metadata" && !meta || own) Way.NONE else streams, x.n, x.g, b, x.from, x.to - x.from)
                    if (own) d.remove("DecodeParms").also { d["Filter"] = (d["Filter"] as? List<*>)?.filter { (it as? Name)?.s != "Crypt" } ?: emptyList<Any>() }
                    d["Length"] = Raw(data.size.toString())
                    s.append(x.n).append(' ').append(x.g).append(" obj\n")
                    show(d, x.n, x.g, s, true)
                    o.put(s.append("\nstream\n").toString())
                    o.put(data)
                    o.put("\nendstream\nendobj\n")
                    if (kind == "ObjStm") bundle(d, data).forEachIndexed { i, n -> places[n] = longArrayOf(2, x.n.toLong(), i.toLong()) }
                }
                places[x.n] = here
            }
            val me = (if (places.isEmpty()) 0 else places.lastKey()) + 1
            places[me] = longArrayOf(1, o.n, 0)
            places[0] = longArrayOf(0, 0, 65535)
            val table = ByteArrayOutputStream()
            val index = StringBuilder()
            var first = -1
            var before = -2
            for ((n, p) in places) {
                if (n != before + 1) { if (first >= 0) index.append("$first ${before - first + 1} "); first = n }
                before = n
                table.write(p[0].toInt())
                for (i in 4 downTo 0) table.write((p[1] shr (8 * i)).toInt())
                for (i in 1 downTo 0) table.write((p[2] shr (8 * i)).toInt())
            }
            index.append("$first ${before - first + 1}")
            val s = StringBuilder("$me 0 obj\n<</Type/XRef/Size ${me + 1}/W[1 5 2]/Index[$index]/Length ${table.size()}")
            for (k in listOf("Root", "Info", "ID")) t[k]?.let { s.append('/').append(k).append(' '); show(it, 0, 0, s, false) }
            val start = o.n
            o.put(s.append(">>\nstream\n").toString())
            o.put(table.toByteArray())
            o.put("\nendstream\nendobj\nstartxref\n$start\n%%EOF\n")
        }

        /** The numbers of the objects that lie in a bundle. */
        private fun bundle(d: Dict, data: ByteArray): List<Int> {
            val n = d.int("N", 0)
            val first = d.int("First", 0)
            val filter = (look(d["Filter"]) as? Name)?.s ?: ((look(d["Filter"]) as? List<*>)?.singleOrNull() as? Name)?.s
            val open = if (filter == null) data else if (filter == "FlateDecode") inflate(data, first) else return emptyList()
            return String(open, 0, minOf(first, open.size), Charsets.ISO_8859_1).trim().split(Regex("\\s+")).chunked(2).take(n).mapNotNull { it[0].toIntOrNull() }
        }

        private fun inflate(x: ByteArray, most: Int): ByteArray {
            val i = Inflater()
            try {
                i.setInput(x)
                val o = ByteArray(maxOf(1, most))
                var n = 0
                while (n < o.size && !i.finished()) { val k = i.inflate(o, n, o.size - n); if (k == 0 && (i.needsInput() || i.needsDictionary())) break; n += k }
                return o.copyOf(n)
            } catch (_: java.util.zip.DataFormatException) { return ByteArray(0) } finally { i.end() }
        }
    }

    private const val HEX = "0123456789ABCDEF"
}
