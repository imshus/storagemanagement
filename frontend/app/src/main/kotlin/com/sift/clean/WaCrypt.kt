package com.sift.clean

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Opens the user's own WhatsApp backup (".crypt15", end-to-end encrypted backup) with the 64-digit
 * key WhatsApp gave them. Plain Kotlin, no Android classes, so it can be tested on a computer.
 *
 * File: size of the header (varint), header (protobuf: field 3 > field 1 is the 16-byte IV),
 * AES-256-GCM data, 16-byte GCM tag, 16-byte MD5 of everything before it (missing in some files).
 * The data is a zlib-compressed SQLite database.
 *
 * Android's own GCM keeps the whole file in memory until the tag is checked, which a backup of
 * 100 MB or more does not fit in. So this reads it in pieces (AES-CTR) and computes the GCM tag
 * itself; the output file is deleted when the tag is wrong.
 */
object WaCrypt {

    /** The key does not open this file, or the file is damaged. */
    class CannotOpen(message: String) : IOException(message)

    class Stopped : IOException("stopped")

    private const val TAG = 16
    private const val SQLITE = "SQLite format 3"

    /** The 32 key bytes from what the user typed (64 characters 0-9 a-f; spaces and dashes are fine), else null. */
    fun parseKey(text: String): ByteArray? {
        val t = text.filterNot { it.isWhitespace() || it == '-' }
        if (t.length != 64) return null
        val out = ByteArray(32)
        for (i in out.indices) {
            val hi = Character.digit(t[i * 2], 16)
            val lo = Character.digit(t[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = (hi * 16 + lo).toByte()
        }
        return out
    }

    private fun hmac(key: ByteArray, msg: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(msg) }

    /** The AES key for backups, from the 64-digit key. */
    fun aesKey(root: ByteArray): ByteArray = hmac(hmac(ByteArray(32), root), "backup encryption".toByteArray() + 1)

    // ------------------------------------------------------------- header

    private class Header(val iv: ByteArray, val length: Int)

    private fun header(f: File): Header {
        val b = ByteArray(minOf(f.length(), 4096L).toInt())
        FileInputStream(f).use { readFully(it, b, b.size) }
        val p = Proto(b, 0, b.size)
        val size = p.varint()
        val start = p.pos
        if (size <= 0 || start + size > b.size) throw CannotOpen("not a WhatsApp backup")
        val e2ee = Proto(b, start, start + size.toInt()).bytes(3) ?: throw CannotOpen("not an end-to-end encrypted backup")
        val iv = Proto(b, e2ee.first, e2ee.last + 1).bytes(1) ?: throw CannotOpen("no IV in the backup")
        if (iv.last - iv.first + 1 != 16) throw CannotOpen("unexpected IV size")
        return Header(b.copyOfRange(iv.first, iv.last + 1), start + size.toInt())
    }

    /** Just enough protobuf to find a length-delimited field. */
    private class Proto(val b: ByteArray, var pos: Int, val end: Int) {
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                if (pos >= end || shift > 63) throw CannotOpen("damaged header")
                val x = b[pos++].toInt()
                v = v or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) return v
                shift += 7
            }
        }

        fun bytes(field: Int): IntRange? {
            while (pos < end) {
                val tag = varint()
                val n = when ((tag and 7).toInt()) {
                    0 -> { varint(); 0L }
                    1 -> 8L
                    2 -> varint()
                    5 -> 4L
                    else -> throw CannotOpen("damaged header")
                }
                if (n < 0 || n > end - pos) throw CannotOpen("damaged header")
                val from = pos
                pos += n.toInt()
                if (tag == (field.toLong() shl 3 or 2)) return from until pos
            }
            return null
        }
    }

    // --------------------------------------------------------------- open

    /** Does this key open this file? Reads only the first few hundred bytes. */
    fun fits(f: File, root: ByteArray): Boolean {
        return try {
            val h = header(f)
            val b = ByteArray(minOf(512L, f.length() - h.length - TAG).toInt().coerceAtLeast(0))
            FileInputStream(f).use { skip(it, h.length.toLong()); readFully(it, b, b.size) }
            Gcm(aesKey(root), h.iv).decrypt(b, b.size)
            val inf = Inflater()
            try {
                inf.setInput(b)
                val out = ByteArray(SQLITE.length)
                var n = 0
                while (n < out.size) {
                    val k = inf.inflate(out, n, out.size - n)
                    if (k == 0) break
                    n += k
                }
                String(out, Charsets.ISO_8859_1) == SQLITE
            } finally {
                inf.end()
            }
        } catch (_: IOException) {
            false
        } catch (_: DataFormatException) {
            false
        }
    }

    /**
     * Decrypts [f] into the SQLite file [out]. On any failure [out] is deleted.
     * [room]: the most bytes [out] may take. [stop] is asked now and then.
     */
    fun open(f: File, root: ByteArray, out: File, room: Long = Long.MAX_VALUE, stop: () -> Boolean = { false }) {
        var ok = false
        try {
            val h = header(f)
            val total = f.length()
            // With the MD5 at the end the tag is before it; without it the tag is last.
            val tagEnd = if (hasMd5(f, total, stop)) total - 16 else total
            val bodyEnd = tagEnd - TAG
            if (bodyEnd <= h.length) throw CannotOpen("the backup is incomplete")
            val gcm = Gcm(aesKey(root), h.iv)
            val inf = Inflater()
            val buf = ByteArray(1 shl 16) // a multiple of 16
            val plain = ByteArray(1 shl 16)
            val tag = ByteArray(TAG)
            var written = 0L
            try {
                FileInputStream(f).use { input ->
                    FileOutputStream(out).use { o ->
                        skip(input, h.length.toLong())
                        var left = bodyEnd - h.length
                        while (left > 0) {
                            if (stop()) throw Stopped()
                            val n = minOf(left, buf.size.toLong()).toInt()
                            readFully(input, buf, n)
                            gcm.hash(buf, n)
                            gcm.decrypt(buf, n)
                            left -= n
                            if (inf.finished()) continue // still needed for the tag
                            inf.setInput(buf, 0, n)
                            while (true) {
                                val k = inf.inflate(plain)
                                if (k == 0) break
                                written += k
                                if (written > room) throw IOException("not enough free space on the phone")
                                o.write(plain, 0, k)
                            }
                        }
                    }
                    readFully(input, tag, TAG)
                }
                if (!MessageDigest.isEqual(tag, gcm.tag())) throw CannotOpen("the key does not match, or the backup is damaged")
                if (!inf.finished()) throw CannotOpen("the backup is incomplete")
            } catch (_: DataFormatException) {
                throw CannotOpen("the key does not match, or the backup is damaged")
            } finally {
                inf.end()
            }
            val head = ByteArray(SQLITE.length)
            if (out.length() < head.size) throw CannotOpen("the backup is empty")
            FileInputStream(out).use { readFully(it, head, head.size) }
            if (String(head, Charsets.ISO_8859_1) != SQLITE) throw CannotOpen("the backup is not a database")
            ok = true
        } finally {
            if (!ok) out.delete()
        }
    }

    private fun hasMd5(f: File, total: Long, stop: () -> Boolean): Boolean {
        if (total < 32) throw CannotOpen("the backup is incomplete")
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(1 shl 16)
        FileInputStream(f).use { input ->
            var left = total - 16
            while (left > 0) {
                if (stop()) throw Stopped()
                val n = minOf(left, buf.size.toLong()).toInt()
                readFully(input, buf, n)
                md.update(buf, 0, n)
                left -= n
            }
            val end = ByteArray(16)
            readFully(input, end, 16)
            return end.contentEquals(md.digest())
        }
    }

    private fun readFully(input: InputStream, b: ByteArray, n: Int) {
        var at = 0
        while (at < n) {
            val k = input.read(b, at, n - at)
            if (k < 0) throw CannotOpen("the backup is incomplete")
            at += k
        }
    }

    private fun skip(input: InputStream, n: Long) = readFully(input, ByteArray(n.toInt()), n.toInt())

    // ---------------------------------------------------------------- GCM

    /**
     * AES-GCM decryption in pieces, for a 16-byte IV and no extra data. Every piece but the last
     * must be a multiple of 16 bytes; call [hash] on it before [decrypt], and [tag] at the end.
     */
    internal class Gcm(key: ByteArray, iv: ByteArray) {
        private val spec = SecretKeySpec(key, "AES")
        private val hh = LongArray(16)
        private val hl = LongArray(16)
        private var yh = 0L
        private var yl = 0L
        private var length = 0L
        /** The first counter block, before counting up. */
        private val j0: ByteArray
        private val counter: ByteArray
        private var untilWrap: Long
        private val ctr = Cipher.getInstance("AES/CTR/NoPadding")

        init {
            val h = block(ByteArray(16))
            var vh = long(h, 0)
            var vl = long(h, 8)
            hh[8] = vh
            hl[8] = vl
            var i = 4
            while (i > 0) {
                val t = if (vl and 1L != 0L) 0xe1L shl 56 else 0L
                vl = (vh shl 63) or (vl ushr 1)
                vh = (vh ushr 1) xor t
                hh[i] = vh
                hl[i] = vl
                i = i shr 1
            }
            i = 2
            while (i <= 8) {
                for (j in 1 until i) { hh[i + j] = hh[i] xor hh[j]; hl[i + j] = hl[i] xor hl[j] }
                i *= 2
            }
            mult(long(iv, 0), long(iv, 8))
            mult(0L, 128L) // the IV's length in bits
            j0 = ByteArray(16).also { put(it, 0, yh); put(it, 8, yl) }
            yh = 0L
            yl = 0L
            counter = j0.copyOf()
            untilWrap = (1L shl 32) - low32(counter) - 1
            count(counter, 1)
            if (untilWrap == 0L) untilWrap = 1L shl 32
            ctr.init(Cipher.DECRYPT_MODE, spec, IvParameterSpec(counter))
        }

        /** Where the 32-bit counter starts (tests look for one that is about to wrap around). */
        val startCounter: Long get() = low32(j0)

        fun hash(b: ByteArray, n: Int) {
            var i = 0
            while (i + 16 <= n) { mult(long(b, i), long(b, i + 8)); i += 16 }
            if (i < n) {
                val last = ByteArray(16)
                System.arraycopy(b, i, last, 0, n - i)
                mult(long(last, 0), long(last, 8))
            }
            length += n
        }

        /**
         * Decrypts in place. GCM counts in the last 32 bits only, Java's CTR in all 128: when the
         * 32 bits wrap around, the cipher starts again from 0 so that the carry is dropped.
         */
        fun decrypt(b: ByteArray, n: Int) {
            var at = 0
            while (at < n) {
                val now = minOf((n - at).toLong(), untilWrap * 16).toInt()
                ctr.update(b, at, now, b, at)
                at += now
                untilWrap -= (now + 15) / 16
                if (untilWrap == 0L) {
                    for (i in 12..15) counter[i] = 0
                    ctr.init(Cipher.DECRYPT_MODE, spec, IvParameterSpec(counter))
                    untilWrap = 1L shl 32
                }
            }
        }

        fun tag(): ByteArray {
            mult(0L, length * 8)
            val out = block(j0)
            val y = ByteArray(16).also { put(it, 0, yh); put(it, 8, yl) }
            for (i in out.indices) out[i] = (out[i].toInt() xor y[i].toInt()).toByte()
            return out
        }

        private fun block(b: ByteArray): ByteArray =
            Cipher.getInstance("AES/ECB/NoPadding").run { init(Cipher.ENCRYPT_MODE, spec); doFinal(b) }

        /** y = (y xor x) * H, four bits at a time. */
        private fun mult(xh: Long, xl: Long) {
            val ah = yh xor xh
            val al = yl xor xl
            var i = (al and 15).toInt()
            var zh = hh[i]
            var zl = hl[i]
            for (k in 1 until 32) {
                val r = (zl and 15).toInt()
                zl = (zh shl 60) or (zl ushr 4)
                zh = (zh ushr 4) xor (LAST4[r] shl 48)
                i = ((if (k < 16) al ushr (4 * k) else ah ushr (4 * (k - 16))) and 15).toInt()
                zh = zh xor hh[i]
                zl = zl xor hl[i]
            }
            yh = zh
            yl = zl
        }
    }

    private val LAST4 = longArrayOf(
        0x0000, 0x1c20, 0x3840, 0x2460, 0x7080, 0x6ca0, 0x48c0, 0x54e0,
        0xe100, 0xfd20, 0xd940, 0xc560, 0x9180, 0x8da0, 0xa9c0, 0xb5e0,
    )

    private fun long(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[at + i].toLong() and 0xff)
        return v
    }

    private fun put(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 8) b[at + i] = (v ushr (56 - 8 * i)).toByte()
    }

    private fun low32(b: ByteArray): Long = long(b, 8) and 0xffffffffL

    private fun count(b: ByteArray, by: Long) {
        val v = (low32(b) + by) and 0xffffffffL
        for (i in 0 until 4) b[12 + i] = (v ushr (24 - 8 * i)).toByte()
    }
}

/** What to read from the opened backup, and how a row becomes a chat and a sender. Plain Kotlin. */
object WaRows {

    /** Every file in the chats: received ones first, then the oldest, so a forwarded file keeps who sent it to you. */
    fun mediaSql(hasLidMap: Boolean): String {
        val phone = if (hasLidMap) "chat_phone.raw_string, sender_phone.raw_string" else "NULL, NULL"
        val join = if (hasLidMap) {
            " LEFT JOIN jid_map chat_map ON chat_map.lid_row_id = chat_jid._id LEFT JOIN jid chat_phone ON chat_phone._id = chat_map.jid_row_id" +
                " LEFT JOIN jid_map sender_map ON sender_map.lid_row_id = sender_jid._id LEFT JOIN jid sender_phone ON sender_phone._id = sender_map.jid_row_id"
        } else ""
        return "SELECT message_media.file_path, message.from_me, chat.subject, chat_jid.raw_string, sender_jid.raw_string, $phone" +
            " FROM message_media JOIN message ON message._id = message_media.message_row_id" +
            " JOIN chat ON chat._id = message.chat_row_id JOIN jid chat_jid ON chat_jid._id = chat.jid_row_id" +
            " LEFT JOIN jid sender_jid ON sender_jid._id = message.sender_jid_row_id" + join +
            " WHERE message_media.file_path IS NOT NULL AND message_media.file_path <> ''" +
            " ORDER BY message.from_me, message.timestamp"
    }

    /** Name columns of wa_contacts, best first. A backup often leaves the saved name empty. */
    private val NAME_COLUMNS = listOf("display_name", "given_name", "nickname", "wa_name")

    /** Contact id and name, from the name columns this database has; null when it has none. */
    fun contactsSql(columns: Set<String>): String? {
        val have = NAME_COLUMNS.filter { it in columns }
        if (have.isEmpty() || "jid" !in columns) return null
        return "SELECT jid, COALESCE(" + have.joinToString(", ") { "NULLIF(TRIM($it), '')" } + ", NULL) FROM wa_contacts WHERE jid IS NOT NULL"
    }

    /** Names of verified businesses. */
    const val BUSINESS_SQL = "SELECT jid, verified_name FROM wa_vnames WHERE jid IS NOT NULL AND TRIM(verified_name) <> ''"

    /** [sure] is false when only a number is known, so a name found another way is better. */
    class Who(val chat: String, val isGroup: Boolean, val sender: String, val sure: Boolean)

    /** Chat and sender of one row; null for status updates, channels and broadcast lists. */
    fun who(
        fromMe: Boolean, subject: String?, chatJid: String?, senderJid: String?, chatPhone: String?, senderPhone: String?,
        contacts: Map<String, String>,
    ): Who? {
        if (chatJid == null) return null
        if (chatJid.endsWith("@g.us")) {
            val group = subject?.trim().orEmpty()
            val name = if (fromMe) "You" else name(senderJid, senderPhone, contacts)
            val sender = name ?: number(senderJid, senderPhone)
            return Who(group.ifEmpty { "Group without a name" }, true, sender, group.isNotEmpty() && name != null)
        }
        if (!chatJid.endsWith("@s.whatsapp.net") && !chatJid.endsWith("@lid")) return null
        val name = name(chatJid, chatPhone, contacts)
        val person = name ?: number(chatJid, chatPhone)
        return Who(person, false, if (fromMe) "You" else person, name != null)
    }

    private fun name(jid: String?, phone: String?, contacts: Map<String, String>): String? =
        phone?.let { contacts[it] } ?: jid?.let { contacts[it] }

    private fun number(jid: String?, phone: String?): String {
        val p = phone ?: jid ?: return "Unknown"
        val digits = p.substringBefore('@').substringBefore(':').substringBefore('.')
        return if (p.endsWith("@s.whatsapp.net")) "+$digits" else "No name (${digits.takeLast(4)})"
    }

    /**
     * The file on the phone for a path in the backup ("Media/WhatsApp Images/IMG-1.jpg"): the same
     * place in WhatsApp's folder, else the only file with that name. [byName] has lower-case names.
     */
    fun locate(path: String, base: String, paths: Set<String>, byName: Map<String, List<String>>): String? {
        val full = if (path.startsWith("/")) path else "$base/$path"
        if (full in paths) return full
        return byName[path.substringAfterLast('/').lowercase()]?.singleOrNull()
    }
}
