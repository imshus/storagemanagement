package com.sift.clean

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The password does not open the file. */
class WrongPassword : Exception("wrong password")

/** The stream cipher of old Office and PDF files. */
internal class Rc4(key: ByteArray) {
    private val s = IntArray(256) { it }
    private var i = 0
    private var j = 0
    init {
        var k = 0
        for (n in 0..255) { k = (k + s[n] + (key[n % key.size].toInt() and 0xff)) and 0xff; val t = s[n]; s[n] = s[k]; s[k] = t }
    }
    fun next(): Int {
        i = (i + 1) and 0xff
        j = (j + s[i]) and 0xff
        val t = s[i]; s[i] = s[j]; s[j] = t
        return s[(s[i] + s[j]) and 0xff]
    }
    fun run(b: ByteArray, from: Int = 0, n: Int = b.size - from) = ByteArray(n) { (b[from + it].toInt() xor next()).toByte() }
}

/**
 * Opens Word, Excel and PowerPoint files that have a password: the new ones (AES) and the old .doc and .xls
 * (RC4). The password is only used here and never kept. Plain Kotlin so it can be tested on a PC.
 */
object OfficeLock {
    /** The file cannot be opened here with any password. */
    class Unknown : Exception("this lock is not known")

    private const val MOST = 80_000_000L
    /** Excel locks a file with this word when only changes are to be stopped; anybody may read it. */
    const val READER = "VelvetSweatshop"

    /** Whether the file asks for a password. */
    fun needs(f: File): Boolean = try {
        if (f.length() > MOST || f.inputStream().use { s -> ByteArray(4).also { s.read(it) } }.let { it[0] != 0xD0.toByte() || it[1] != 0xCF.toByte() }) false else {
            val d = OleDisk(f.readBytes())
            d.has("EncryptedPackage") || d.stream("WordDocument")?.let { it.size > 12 && u16(it, 10) and 0x100 != 0 } == true || (d.stream("Workbook") ?: d.stream("Book"))?.let { pass(it) >= 0 } == true
        }
    } catch (_: Exception) { false }

    /**
     * Writes the open file to [to] and says what it is: "docx", "xlsx"... for the new ones. An old .doc or .xls
     * is written as its bare streams (see [Bare]).
     */
    fun open(f: File, password: String, to: File): String {
        val d = OleDisk(f.readBytes())
        val pack = d.stream("EncryptedPackage")
        if (pack != null) {
            to.writeBytes(unpack(d.stream("EncryptionInfo") ?: throw Unknown(), pack, password))
            return FileType.of(to)
        }
        d.stream("WordDocument")?.let { w ->
            val table = d.stream(if (u16(w, 10) and 0x200 != 0) "1Table" else "0Table") ?: throw Unknown()
            if (u16(w, 10) and 0x8000 != 0) throw Unknown() // the oldest kind, only mixed up
            val key = old(table, 0, password)
            val n = i32(w, 14)
            val open = blocks(w, key, 512).also { System.arraycopy(w, 0, it, 0, 68) }
            open[11] = (open[11].toInt() and 0xFE).toByte()
            val all = linkedMapOf("WordDocument" to open, (if (u16(w, 10) and 0x200 != 0) "1Table" else "0Table") to blocks(table, key, 512).also { System.arraycopy(table, 0, it, 0, minOf(n, table.size)) })
            d.stream("Data")?.let { all["Data"] = blocks(it, key, 512) } // the pictures
            Bare.write(to, all)
            return "doc"
        }
        (d.stream("Workbook") ?: d.stream("Book"))?.let { b ->
            val at = pass(b)
            if (at < 0 || u16(b, at + 4) != 1) throw Unknown()
            Bare.write(to, mapOf("Workbook" to sheets(b, old(b, at + 6, password), at)))
            return "xls"
        }
        throw Unknown()
    }

    /** Streams one after the other, as a file that was opened is kept for the moment it is read. */
    internal object Bare {
        private const val MARK = "SwiftBare1"
        fun write(to: File, l: Map<String, ByteArray>) = java.io.DataOutputStream(to.outputStream().buffered()).use { o ->
            o.writeUTF(MARK)
            o.writeInt(l.size)
            for ((k, v) in l) { o.writeUTF(k); o.writeInt(v.size); o.write(v) }
        }
        /** Null when the file is not one of these. */
        fun read(f: File): Map<String, ByteArray>? = try {
            java.io.DataInputStream(f.inputStream().buffered()).use { i -> if (i.readUTF() != MARK) null else (0 until i.readInt()).associate { i.readUTF() to ByteArray(i.readInt()).also { b -> i.readFully(b) } } }
        } catch (_: java.io.IOException) { null }
    }

    // ------------------------------------------------------ new files: AES

    private fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun ByteArray.fit(n: Int) = if (size >= n) copyOf(n) else ByteArray(n) { if (it < size) this[it] else 0x36 }

    private fun spin(m: MessageDigest, salt: ByteArray, password: String, times: Int): ByteArray {
        m.update(salt)
        var h = m.digest(password.toByteArray(Charsets.UTF_16LE))
        for (i in 0 until times) { m.update(le(i)); h = m.digest(h) }
        return h
    }

    private fun aes(key: ByteArray, iv: ByteArray?, b: ByteArray, from: Int = 0, n: Int = b.size - from): ByteArray =
        Cipher.getInstance(if (iv == null) "AES/ECB/NoPadding" else "AES/CBC/NoPadding").run {
            if (iv == null) init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES")) else init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(b, from, n)
        }

    private fun unpack(info: ByteArray, pack: ByteArray, password: String): ByteArray {
        val size = (i32(pack, 0).toLong() and 0xffffffffL).coerceAtMost(pack.size - 8L).toInt()
        val minor = u16(info, 2)
        return if (minor == 4) agile(info, pack, size, password) else if (minor == 2) standard(info, pack, size, password) else throw Unknown()
    }

    /** Office 2010 and later. */
    private fun agile(info: ByteArray, pack: ByteArray, size: Int, password: String): ByteArray {
        val tags = ArrayList<Pair<String, Map<String, String>>>()
        SheetText.parse(ByteArrayInputStream(info, 8, info.size - 8), object : SheetText.Base() {
            override fun start(name: String, a: org.xml.sax.Attributes) { tags.add(name to (0 until a.length).associate { a.getQName(it).ifEmpty { a.getLocalName(it) } to a.getValue(it) }) }
            override fun end(name: String) {}
        })
        val data = tags.firstOrNull { it.first == "keyData" }?.second ?: throw Unknown()
        val lock = tags.firstOrNull { it.first == "encryptedKey" && it.second.containsKey("spinCount") }?.second ?: throw Unknown() // others are for certificates
        if (data["cipherAlgorithm"] != "AES" || lock["cipherAlgorithm"] != "AES" || data["cipherChaining"] != "ChainingModeCBC") throw Unknown()
        fun Map<String, String>.raw(k: String) = Base64.getDecoder().decode((this[k] ?: throw Unknown()).trim())
        fun Map<String, String>.int(k: String) = this[k]?.toIntOrNull() ?: throw Unknown()
        fun Map<String, String>.hash() = MessageDigest.getInstance((this["hashAlgorithm"] ?: "").let { if (it.startsWith("SHA") && '-' !in it) "SHA-" + it.drop(3) else it })
        val m = lock.hash()
        val salt = lock.raw("saltValue")
        val times = lock.int("spinCount").also { if (it !in 0..10_000_000) throw Unknown() }
        val h = spin(m, salt, password, times)
        val iv = salt.fit(lock.int("blockSize"))
        fun part(what: String, mark: String): ByteArray {
            m.update(h)
            val key = m.digest(ByteArray(8) { mark.substring(it * 2, it * 2 + 2).toInt(16).toByte() }).fit(lock.int("keyBits") / 8)
            return aes(key, iv, lock.raw(what))
        }
        // The marks are the same for every file; Microsoft's description of the format has them.
        val test = part("encryptedVerifierHashInput", "fea7d2763b4b9e79").copyOf(lock.int("saltSize"))
        val want = part("encryptedVerifierHashValue", "d7aa0f6d3061344e")
        val got = m.digest(test)
        if (!got.indices.all { it < want.size && got[it] == want[it] }) throw WrongPassword()
        val key = part("encryptedKeyValue", "146e0be7abacd0d6").copyOf(data.int("keyBits") / 8)
        val dm = data.hash()
        val dSalt = data.raw("saltValue")
        val block = data.int("blockSize")
        val out = ByteArrayOutputStream(size + 4096)
        var at = 8
        var i = 0
        while (at < pack.size && out.size() < size) {
            val n = minOf(4096, pack.size - at) / block * block
            if (n <= 0) break
            dm.update(dSalt)
            out.write(aes(key, dm.digest(le(i++)).fit(block), pack, at, n))
            at += 4096
        }
        return out.toByteArray().copyOf(minOf(size, out.size()))
    }

    /** Office 2007. */
    private fun standard(info: ByteArray, pack: ByteArray, size: Int, password: String): ByteArray {
        val head = 12
        val bits = i32(info, head + 16)
        val v = head + i32(info, 8)
        val salt = info.copyOfRange(v + 4, v + 4 + i32(info, v))
        val m = MessageDigest.getInstance("SHA-1")
        m.update(spin(m, salt, password, 50_000))
        val h = m.digest(le(0))
        fun half(x: Int) = m.digest(ByteArray(64) { ((if (it < h.size) h[it].toInt() else 0) xor x).toByte() })
        val key = (half(0x36) + half(0x5C)).copyOf(bits / 8)
        val test = aes(key, null, info, v + 20, 16)
        val want = aes(key, null, info, v + 40, 32)
        val got = m.digest(test)
        if (!got.indices.all { got[it] == want[it] }) throw WrongPassword()
        return aes(key, null, pack, 8, (pack.size - 8) / 16 * 16).let { it.copyOf(minOf(size, it.size)) }
    }

    // ------------------------------------------------- old .doc, .xls: RC4

    /** Makes the key of a block. The lock is described at [at]. */
    private fun old(b: ByteArray, at: Int, password: String): (Int) -> Rc4 {
        val major = u16(b, at)
        val minor = u16(b, at + 2)
        val word = password.toByteArray(Charsets.UTF_16LE)
        if (major == 1 && minor == 1) {
            val m = MessageDigest.getInstance("MD5")
            val salt = b.copyOfRange(at + 4, at + 20)
            val short = m.digest(word).copyOf(5)
            repeat(16) { m.update(short); m.update(salt) }
            val h = m.digest().copyOf(5)
            val key = { i: Int -> m.update(h); Rc4(m.digest(le(i))) }
            val r = key(0)
            val test = r.run(b, at + 20, 16)
            if (!m.digest(test).contentEquals(r.run(b, at + 36, 16))) throw WrongPassword()
            return key
        }
        if (minor != 2 || major !in 2..4) throw Unknown()
        val head = at + 12
        val v = head + i32(b, at + 8)
        val bits = i32(b, head + 16).let { if (it == 0) 40 else it }
        val salt = b.copyOfRange(v + 4, v + 4 + i32(b, v))
        val m = MessageDigest.getInstance("SHA-1")
        m.update(salt)
        val h = m.digest(word)
        // A key of 40 bits is used with zeros behind it.
        val key = { i: Int -> m.update(h); Rc4(m.digest(le(i)).copyOf(bits / 8).let { if (bits == 40) it.copyOf(16) else it }) }
        val r = key(0)
        val test = r.run(b, v + 20, 16)
        if (!m.digest(test).contentEquals(r.run(b, v + 40, 20))) throw WrongPassword()
        return key
    }

    private fun blocks(b: ByteArray, key: (Int) -> Rc4, size: Int): ByteArray {
        val out = ByteArray(b.size)
        var at = 0
        while (at < b.size) { val n = minOf(size, b.size - at); key(at / size).run(b, at, n).copyInto(out, at); at += n }
        return out
    }

    /** Where the record is that says "this workbook has a password"; -1 = none. */
    private fun pass(b: ByteArray): Int {
        var at = 0
        while (at + 4 <= b.size) {
            val type = u16(b, at)
            if (type == 0x002F) return at
            if (type == 0x000A || type == 0x0085) return -1
            at += 4 + u16(b, at + 2)
        }
        return -1
    }

    /** The heads of the records are not locked, and a few records are not at all. */
    private fun sheets(b: ByteArray, key: (Int) -> Rc4, lock: Int): ByteArray {
        val out = blocks(b, key, 1024)
        var at = 0
        while (at + 4 <= b.size) {
            val type = u16(b, at)
            val n = u16(b, at + 2)
            val plain = 4 + when (type) { 0x0809, 0x002F, 0x0194, 0x0195, 0x00E1, 0x0193, 0x0138 -> n; 0x0085 -> 4; else -> 0 }
            System.arraycopy(b, at, out, at, minOf(plain, b.size - at))
            // Nobody is asked again: the record is made one that means nothing.
            if (at == lock) { out[at] = 0xFF.toByte(); out[at + 1] = 0x7F }
            at += 4 + n
        }
        return out
    }
}
