package com.sift.clean

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.ZipFile

/**
 * What a file is, told by what is in it and not by its name: WhatsApp saves documents as "DOC-2025-WA0001."
 * with nothing after the dot, and many files have the wrong ending. Plain Kotlin so it can be tested on a PC.
 */
object FileType {
    val PICTURES = setOf("jpg", "jpeg", "jfif", "png", "gif", "webp", "bmp", "heic", "heif", "avif")
    val VIDEOS = setOf("mp4", "m4v", "3gp", "3g2", "mkv", "webm", "avi", "mov", "mpg", "mpeg", "ts", "mts", "m2ts", "flv", "wmv")
    val SOUNDS = setOf("mp3", "m4a", "aac", "opus", "ogg", "oga", "amr", "wav", "flac", "awb", "mid")
    val TABLES = setOf("xlsx", "xlsm", "xls", "ods", "csv", "tsv")
    /** Shown as pages of paper, with the look they have in Word. */
    val PAGES = setOf("docx", "docm", "dotx", "doc", "dot", "htm", "html")
    private val WORDS = setOf("txt", "md", "htm", "html", "csv", "tsv", "log", "json", "xml", "vcf", "ics")
    private val KNOWN = PICTURES + VIDEOS + SOUNDS + TABLES + PAGES + WORDS +
        setOf("pdf", "rtf", "odt", "odp", "ppt", "pptx", "pps", "ppsx", "epub", "apk", "xapk", "apks", "apkm", "aab", "zip", "rar", "7z", "tar", "gz", "exe", "psd", "dwg", "tif", "tiff", "svg", "xlsb", "msg", "eml")

    /** The ending of a name when it says what the file is; "" for "DOC-1.", "Invoice No. 5" and names without one. */
    fun ending(name: String): String = name.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT).let { if (it in KNOWN) it else "" }

    /** The ending the file should have, by its name and its content together; "" when neither says it. */
    fun real(f: File): String {
        val named = ending(f.name)
        val seen = try { of(f) } catch (_: Exception) { "" }
        return when {
            seen.isEmpty() || seen == LOCKED -> named
            // Words are words: only the name tells a table from a note. Banks save web pages as ".xls", which the table reader knows.
            seen in WORDS && (named in WORDS || named in TABLES || named == "eml" || named == "svg") -> named
            seen == "xlsx" && named == "xlsm" || seen == "docx" && named in PAGES && named != "doc" -> named
            seen == "zip" && named in setOf("xapk", "apks", "apkm", "aab", "xlsb") -> named
            seen == "ogg" && named in SOUNDS || seen == "mp4" && (named in VIDEOS || named in SOUNDS) || seen == "mkv" && named in VIDEOS -> named
            else -> seen
        }
    }

    /** An Office file of any kind behind a password. */
    const val LOCKED = "locked"

    /** By its content alone; "" when it is not known. */
    fun of(f: File): String {
        val h = head(f, 4096)
        if (h.size < 4) return ""
        fun at(i: Int, s: String) = h.size >= i + s.length && s.indices.all { h[i + it] == s[it].code.toByte() }
        fun bytes(vararg x: Int) = h.size >= x.size && x.indices.all { h[it] == x[it].toByte() }
        return when {
            bytes(0x50, 0x4B, 3, 4) || bytes(0x50, 0x4B, 5, 6) -> zipped(f)
            bytes(0xD0, 0xCF, 0x11, 0xE0) -> old(f)
            bytes(0xFF, 0xD8, 0xFF) -> "jpg"
            bytes(0x89, 0x50, 0x4E, 0x47) -> "png"
            at(0, "GIF8") -> "gif"
            at(0, "RIFF") && at(8, "WEBP") -> "webp"
            at(0, "RIFF") && at(8, "WAVE") -> "wav"
            at(0, "RIFF") && at(8, "AVI ") -> "avi"
            at(4, "ftyp") -> brand(String(h, 8, 4, Charsets.ISO_8859_1))
            bytes(0x1A, 0x45, 0xDF, 0xA3) -> "mkv"
            at(0, "OggS") -> "ogg"
            at(0, "fLaC") -> "flac"
            at(0, "#!AMR") -> "amr"
            at(0, "ID3") -> "mp3"
            h[0] == 0xFF.toByte() && h[1].toInt() and 0xF6 == 0xF0 -> "aac"
            h[0] == 0xFF.toByte() && h[1].toInt() and 0xE6 in setOf(0xE2, 0xE4) && h[2].toInt() and 0xF0 != 0xF0 -> "mp3"
            at(0, "BM") && h.size > 26 && i32(h, 14) in setOf(12, 40, 52, 56, 108, 124) -> "bmp"
            at(0, "{\\rtf") -> "rtf"
            at(0, "Rar!") -> "rar"
            bytes(0x37, 0x7A, 0xBC, 0xAF) -> "7z"
            bytes(0x1F, 0x8B) -> "gz"
            bytes(0x49, 0x49, 0x2A, 0) || bytes(0x4D, 0x4D, 0, 0x2A) -> "tif"
            // The mark of a PDF may have a few other bytes in front of it.
            String(h, 0, minOf(h.size, 1100), Charsets.ISO_8859_1).contains("%PDF-") -> "pdf"
            else -> words(h)
        }
    }

    private fun head(f: File, n: Int): ByteArray = RandomAccessFile(f, "r").use { r -> ByteArray(minOf(r.length(), n.toLong()).toInt()).also { r.readFully(it) } }

    private fun brand(b: String) = when {
        b.trim() in setOf("heic", "heix", "hevc", "heim", "heis", "mif1", "msf1") -> "heic"
        b.startsWith("avi") -> "avif"
        b.startsWith("M4A") || b.startsWith("M4B") -> "m4a"
        b.startsWith("3g") -> "3gp"
        b.startsWith("qt") -> "mov"
        else -> "mp4"
    }

    private fun zipped(f: File): String = try {
        ZipFile(f).use { z ->
            val names = z.entries().asSequence().take(4000).map { it.name.replace('\\', '/').trimStart('/') }.toList()
            fun has(dir: String) = names.any { it.startsWith(dir, ignoreCase = true) }
            val mime = z.getEntry("mimetype")?.let { e -> z.getInputStream(e).use { s -> ByteArray(100).let { b -> String(b, 0, maxOf(0, s.read(b)), Charsets.ISO_8859_1) } } }.orEmpty()
            when {
                "opendocument.text" in mime -> "odt"
                "opendocument.spreadsheet" in mime -> "ods"
                "opendocument.presentation" in mime -> "odp"
                "epub" in mime -> "epub"
                has("word/") -> "docx"
                has("xl/") -> if (names.any { it.equals("xl/workbook.bin", true) }) "xlsb" else "xlsx"
                has("ppt/") -> "pptx"
                "AndroidManifest.xml" in names -> "apk"
                else -> "zip"
            }
        }
    } catch (_: java.io.IOException) { "zip" }

    private const val MOST_OLD = 80_000_000L

    private fun old(f: File): String {
        if (f.length() > MOST_OLD) return ""
        val d = try { OleDisk(f.readBytes()) } catch (_: IndexOutOfBoundsException) { return "" }
        return when {
            d.has("EncryptedPackage") -> LOCKED
            d.has("WordDocument") -> "doc"
            d.has("Workbook") || d.has("Book") -> "xls"
            d.has("PowerPoint Document") -> "ppt"
            d.has("__properties_version1.0") -> "msg"
            else -> ""
        }
    }

    /** Files that are only letters. */
    private fun words(h: ByteArray): String {
        val wide = h.size > 2 && (h[0] == 0xFF.toByte() && h[1] == 0xFE.toByte() || h[0] == 0xFE.toByte() && h[1] == 0xFF.toByte())
        if (!wide && h.count { val c = it.toInt() and 0xff; c < 9 || c in 14..31 && c != 27 } > h.size / 200) return ""
        val s = String(h, if (wide) Charsets.UTF_16 else Charsets.UTF_8).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (s.isBlank()) return ""
        val low = s.take(1500).lowercase(Locale.ROOT)
        return when {
            low.startsWith("begin:vcard") -> "vcf"
            low.startsWith("begin:vcalendar") -> "ics"
            "urn:schemas-microsoft-com:office:spreadsheet" in low -> "xls"
            low.startsWith("<!doctype html") || low.startsWith("<html") || "<html" in low && low.startsWith("<") -> "html"
            low.startsWith("mime-version:") && "multipart/related" in low -> "eml"
            low.startsWith("<svg") || low.startsWith("<?xml") && "<svg" in low -> "svg"
            low.startsWith("<?xml") -> "xml"
            table(s) -> "csv"
            else -> "txt"
        }
    }

    /** At least three lines that are cut into the same number of parts. */
    private fun table(s: String): Boolean {
        val l = s.lines().dropLast(1).filter { it.isNotBlank() }.take(12)
        if (l.size < 3) return false
        return listOf(',', '\t', ';', '|').any { c -> val n = l.map { x -> x.count { it == c } }; n[0] >= 1 && n.count { it == n[0] } >= l.size * 0.9 && (n[0] >= 2 || c == '\t') }
    }
}
