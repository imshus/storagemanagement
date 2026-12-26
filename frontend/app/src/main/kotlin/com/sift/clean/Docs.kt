package com.sift.clean

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.text.Html
import android.util.Base64
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Documents: finds PDF, Word, Excel, PowerPoint and text files on the phone, reads their words
 * on the phone with Android's built-in tools (PdfRenderer, zip and XML readers, no extra library),
 * masks long numbers, and sends the words to the backend, where the AI says what each one is
 * (bank, bill, ID, tax, medical, study, forward...). Scanned PDFs with no words go as a picture
 * of the first page. Labels are kept on the phone and on the server, so a file is read only once.
 */
object Docs {

    /** Document kinds in screen order, with their names (same list as the backend). */
    val KINDS: Map<String, String> = linkedMapOf(
        "id_proof" to "ID proofs",
        "bank_finance" to "Bank and money",
        "bill_receipt" to "Bills and receipts",
        "tax" to "Tax papers",
        "insurance" to "Insurance",
        "medical" to "Medical",
        "certificate" to "Certificates and marksheets",
        "study" to "Study material",
        "work" to "Work and jobs",
        "legal_property" to "Legal and property",
        "travel" to "Tickets and travel",
        "government" to "Government papers",
        "personal" to "Personal notes and letters",
        "book" to "Books and magazines",
        "forward_junk" to "Forwards and ads",
        "other_doc" to "Other documents",
    )

    /** Files the AI has not sorted yet. */
    const val UNSORTED = "unsorted"

    /** Short names for the Trash tiles. */
    val SHORT: Map<String, String> = mapOf(
        "id_proof" to "ID", "bank_finance" to "Bank", "bill_receipt" to "Bill", "tax" to "Tax",
        "insurance" to "Insurance", "medical" to "Medical", "certificate" to "Certificate", "study" to "Study",
        "work" to "Work", "legal_property" to "Legal", "travel" to "Ticket", "government" to "Govt",
        "personal" to "Personal", "book" to "Book", "forward_junk" to "Forward", "other_doc" to "Document",
        UNSORTED to "Document",
    )

    val EXTS = setOf(
        "pdf", "doc", "docx", "odt", "rtf", "txt", "md", "csv", "tsv",
        "xls", "xlsx", "ods", "ppt", "pptx", "odp", "htm", "html", "epub",
    )

    /** Most words sent per document (the backend takes 8000). */
    private const val MAX_TEXT = 6000
    /** Keep each upload under ~700 KB: the server's proxy refuses bodies over 1 MB. */
    private const val MAX_BODY = 700_000
    private const val MAX_BATCH = 10

    fun isDoc(f: File) = f.extension.lowercase(Locale.ROOT) in EXTS

    class Doc(val id: Long, val path: String, val size: Long, val modified: Long, val mime: String, /** When it came to this phone (ms). */ val added: Long = modified) {
        val file: File get() = File(path)
        val name: String get() = file.name
        val ext: String get() = file.extension.lowercase(Locale.ROOT)
        val folder: String get() = file.parentFile?.name ?: ""
    }

    class Label(
        val kind: String, val confidence: Double, val title: String, val summary: String, val language: String,
        val important: Boolean, val sensitive: Boolean, val junk: Double, val source: String,
    ) {
        companion object {
            fun of(o: JSONObject) = Label(
                kind = o.optString("kind", "other_doc").let { if (it in KINDS) it else "other_doc" },
                confidence = o.optDouble("confidence", 0.0),
                title = o.optString("title", ""),
                summary = o.optString("summary", ""),
                language = o.optString("language", ""),
                important = o.optBoolean("important", false),
                sensitive = o.optBoolean("sensitive", false),
                junk = o.optDouble("junk", 0.0),
                source = o.optString("source", ""),
            )
        }
    }

    /** A document with its AI label, when it has one. */
    class Item(val doc: Doc, val hash: String?, val label: Label?) {
        val kind: String get() = label?.kind ?: UNSORTED
        val title: String get() = label?.title?.takeIf { it.isNotBlank() } ?: doc.file.nameWithoutExtension
    }

    // ------------------------------------------------------------------- scan

    /** Every document on the phone, newest first. Needs All files access. Outside the main thread. */
    fun scan(ctx: Context): List<Doc> {
        val out = LinkedHashMap<String, Doc>()
        val trash = Engine.trashRoot.absolutePath
        fun skip(path: String) = path.startsWith(trash) || path.contains("/Android/data/") || path.contains("/Android/obb/") || path.contains("/.")
        try {
            val where = EXTS.joinToString(" OR ") { "${MediaStore.Files.FileColumns.DATA} LIKE ?" }
            val args = EXTS.map { "%.$it" }.toTypedArray()
            ctx.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(
                    MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE,
                    MediaStore.Files.FileColumns.DATE_MODIFIED, MediaStore.Files.FileColumns.MIME_TYPE, MediaStore.Files.FileColumns.DATE_ADDED,
                ),
                where, args, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(1) ?: continue
                    if (skip(path) || !isDoc(File(path))) continue
                    val size = c.getLong(2)
                    if (size <= 0) continue
                    out[path] = Doc(c.getLong(0), path, size, c.getLong(3) * 1000, c.getString(4) ?: "", c.getLong(5) * 1000)
                }
            }
        } catch (e: Exception) {
            CleanLog.add("DOCS: media list failed (${e.javaClass.simpleName}); walking folders only")
        }
        // Folders that are often missing from the media list.
        for (dir in docDirs()) {
            dir.walkTopDown().maxDepth(4).filter { it.isFile && isDoc(it) && it.length() > 0 && it.absolutePath !in out }.forEach { f ->
                if (!skip(f.absolutePath)) out[f.absolutePath] = Doc(-1, f.absolutePath, f.length(), f.lastModified(), "")
            }
        }
        return out.values.sortedByDescending { it.modified }
    }

    private fun docDirs(): List<File> {
        val s = Environment.getExternalStorageDirectory()
        return listOf(
            "Download", "Documents", "WhatsApp/Media/WhatsApp Documents",
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents",
            "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Documents",
            "Telegram/Telegram Documents", "Android/media/org.telegram.messenger/Telegram/Telegram Documents",
        ).map { File(s, it) }.filter { it.isDirectory }
    }

    /** The documents joined with the hashes and labels stored on the phone (no reading, fast). */
    fun items(ctx: Context, docs: List<Doc>): List<Item> {
        val store = LabelStore.get(ctx)
        val hashes = store.allDocHashes()
        val labels = store.allDocLabels()
        return docs.map { d ->
            val h = hashes[d.path]?.takeIf { it.first == d.size && it.second == d.modified }?.third
            Item(d, h, h?.let { labels[it] }?.let { Label.of(it) })
        }
    }

    // ------------------------------------------------------------------- hash

    /**
     * A sha256 of the size plus the first and last 64 KB: fast even for a 100 MB PDF, and the
     * same file on two phones gets the same hash, so the AI reads it once.
     */
    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("sift-doc-v1:${f.length()}:".toByteArray())
        RandomAccessFile(f, "r").use { r ->
            val len = r.length()
            val buf = ByteArray(65536)
            var n = r.read(buf, 0, minOf(buf.size.toLong(), len).toInt())
            if (n > 0) md.update(buf, 0, n)
            if (len > buf.size) {
                r.seek(maxOf(buf.size.toLong(), len - buf.size))
                n = r.read(buf)
                if (n > 0) md.update(buf, 0, n)
            }
        }
        val sb = StringBuilder(64)
        for (b in md.digest()) sb.append(String.format("%02x", b.toInt() and 0xff))
        return sb.toString()
    }

    private fun hashOf(ctx: Context, d: Doc): String? {
        val store = LabelStore.get(ctx)
        store.docHash(d.path, d.size, d.modified)?.let { return it }
        return try {
            hash(d.file).also { store.putDocHash(d.path, d.size, d.modified, it) }
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------- read

    class Extract(val text: String, val truncated: Boolean, val pages: Int, val locked: Boolean, val image: ByteArray?)

    /** Reads the words of one document on the phone; never throws. */
    fun extract(d: Doc): Extract {
        val f = d.file
        var pages = 0
        var locked = false
        var image: ByteArray? = null
        var raw = try {
            when (d.ext) {
                "pdf" -> {
                    val info = pdfInfo(f)
                    pages = info.first
                    locked = info.second
                    if (locked) "" else pdfText(f)
                }
                else -> words(f, d.ext, MAX_TEXT * 2)
            }
        } catch (e: Exception) {
            ""
        }
        raw = tidy(raw)
        // A PDF whose words cannot be read (a scan): send a picture of page 1 instead.
        if (d.ext == "pdf" && !locked && !readable(raw)) {
            image = try { firstPage(f) } catch (_: Exception) { null }
            if (image != null) raw = ""
        }
        val truncated = raw.length > MAX_TEXT
        return Extract(mask(raw.take(MAX_TEXT)), truncated, pages, locked, image)
    }

    /** The words of a file that is no PDF, about [max] letters at most. */
    private fun words(f: File, ext: String, max: Int): String = when (ext) {
        "docx" -> zipXml(f, max) { it == "word/document.xml" }
        "xlsx" -> SheetText.read(f, max)
        "pptx" -> zipXml(f, max) { Regex("""ppt/slides/slide\d+\.xml""").matches(it) }
        "odt", "ods", "odp" -> zipXml(f, max) { it == "content.xml" }
        "epub" -> epub(f, max)
        "htm", "html" -> html(head(f, 300_000))
        "rtf" -> rtf(head(f, 300_000))
        "doc", "xls", "ppt" -> oleText(f)
        else -> head(f, maxOf(64_000, max))
    }

    /** Most letters the viewer shows: more would make the page slow. */
    private const val MAX_SHOWN = 60_000

    /**
     * The words of a document for the viewer, which stay on the phone (so nothing is masked); null
     * when there are none this phone can read. Not for PDFs: their pages are shown.
     */
    fun preview(f: File): String? {
        val ext = f.extension.lowercase(Locale.ROOT)
        val s = try { tidy(words(f, ext, MAX_SHOWN)) } catch (_: Exception) { "" }
        // The old Office files are searched for words, which can also find noise.
        if (s.isBlank() || ext in setOf("doc", "xls", "ppt") && !readable(s)) return null
        return if (s.length <= MAX_SHOWN) s else s.take(MAX_SHOWN).substringBeforeLast(' ') + "…\n\nThis is only the first part. Tap Open for the rest."
    }

    private fun pdfInfo(f: File): Pair<Int, Boolean> = try {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { it.pageCount to false }
        }
    } catch (_: SecurityException) {
        0 to true // password protected
    } catch (_: Exception) {
        0 to false
    }

    /** Android 15+ reads PDF text itself; older phones use the built-in reader in PdfText. */
    private fun pdfText(f: File): String {
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                val sb = StringBuilder()
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { r ->
                        for (i in 0 until minOf(r.pageCount, 8)) {
                            r.openPage(i).use { p -> for (t in p.textContents) sb.append(t.text).append('\n') }
                            if (sb.length > MAX_TEXT * 2) break
                        }
                    }
                }
                if (readable(sb.toString())) return sb.toString()
            } catch (_: Throwable) {
                // Fall through to the built-in reader.
            }
        }
        return PdfText.extract(f, MAX_TEXT * 2)
    }

    /** First page as a JPEG, about 1000 px wide and under 380 KB. */
    private fun firstPage(f: File): ByteArray? {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                if (r.pageCount == 0) return null
                r.openPage(0).use { p ->
                    var w = 1000
                    while (w >= 500) {
                        val h = (w.toLong() * p.height / maxOf(1, p.width)).toInt().coerceIn(100, (w * 1.6).toInt())
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        for (q in intArrayOf(70, 50)) {
                            val out = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, q, out)
                            if (out.size() <= 380_000) { bmp.recycle(); return out.toByteArray() }
                        }
                        bmp.recycle()
                        w -= 250
                    }
                }
            }
        }
        return null
    }

    /** Text from XML parts inside a zip (Word, Excel, PowerPoint, OpenDocument). */
    private fun zipXml(f: File, max: Int, want: (String) -> Boolean): String {
        val sb = StringBuilder()
        ZipFile(f).use { z ->
            val names = z.entries().asSequence().map { it.name }.filter(want)
                .sortedWith(compareBy({ it.length }, { it })).toList() // slide2 before slide10
            for (name in names) {
                if (sb.length > max) break
                z.getInputStream(z.getEntry(name)).use { input ->
                    val p = Xml.newPullParser()
                    p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                    p.setInput(input, null)
                    var ev = p.eventType
                    while (ev != XmlPullParser.END_DOCUMENT && sb.length <= max) {
                        when (ev) {
                            XmlPullParser.TEXT -> sb.append(p.text)
                            XmlPullParser.START_TAG -> when (p.name.substringAfter(':')) {
                                "tab" -> sb.append(' ')
                                "br" -> sb.append('\n')
                            }
                            XmlPullParser.END_TAG -> when (p.name.substringAfter(':')) {
                                "p", "h", "si", "row", "tr", "title" -> sb.append('\n')
                                "c", "tc", "table-cell" -> sb.append(" | ")
                            }
                        }
                        ev = p.next()
                    }
                }
                sb.append('\n')
            }
        }
        return sb.toString()
    }

    private fun epub(f: File, max: Int): String {
        val sb = StringBuilder()
        ZipFile(f).use { z ->
            val names = z.entries().asSequence().map { it.name }
                .filter { it.endsWith(".xhtml") || it.endsWith(".html") || it.endsWith(".htm") }.sorted().toList()
            for (name in names) {
                if (sb.length > max) break
                val bytes = z.getInputStream(z.getEntry(name)).use { it.readBytes() }
                sb.append(html(String(bytes, Charsets.UTF_8).take(200_000))).append('\n')
            }
        }
        return sb.toString()
    }

    private fun html(s: String): String {
        val body = s.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<(br|/p|/div|/li|/tr|/h\\d)[^>]*>"), "\n")
        return Html.fromHtml(body, Html.FROM_HTML_MODE_LEGACY).toString()
    }

    private fun rtf(s: String): String = s
        .replace(Regex("""\{\\\*[^{}]*\}"""), " ")
        .replace(Regex("""\\'([0-9a-fA-F]{2})""")) { it.groupValues[1].toInt(16).toChar().toString() }
        .replace(Regex("""\\u(-?\d+)\??""")) { (it.groupValues[1].toInt().let { v -> if (v < 0) v + 65536 else v }).toChar().toString() }
        .replace(Regex("""\\(par|line)\b ?"""), "\n")
        .replace(Regex("""\\[a-zA-Z]+-?\d* ?"""), "")
        .replace(Regex("""[{}]"""), "")

    /** Old binary Office files (.doc, .xls, .ppt): the readable runs of text (UTF-16 or plain). */
    private fun oleText(f: File): String {
        val b = RandomAccessFile(f, "r").use { r ->
            val n = minOf(r.length(), 4L * 1024 * 1024).toInt()
            ByteArray(n).also { r.readFully(it) }
        }
        fun ok(c: Int) = c in 32..126 || c == 10 || c == 13 || c == 9
        val wide = StringBuilder()
        val run = StringBuilder()
        var i = 0
        while (i + 1 < b.size) {
            val lo = b[i].toInt() and 0xff
            val hi = b[i + 1].toInt() and 0xff
            val ch = (hi shl 8) or lo
            val good = (hi == 0 && ok(lo)) || (ch in 0x0900..0x097F) // English or Devanagari
            if (good) run.append(ch.toChar()) else {
                if (run.length >= 6) wide.append(run).append('\n')
                run.setLength(0)
            }
            i += 2
        }
        if (run.length >= 6) wide.append(run)
        val narrow = StringBuilder()
        run.setLength(0)
        for (x in b) {
            val c = x.toInt() and 0xff
            if (ok(c)) run.append(c.toChar()) else {
                if (run.length >= 6) narrow.append(run).append('\n')
                run.setLength(0)
            }
        }
        val noise = Regex("""(?i)^(microsoft|times new roman|arial|calibri|normal|default paragraph|table normal|heading \d|root entry|worddocument|summaryinformation|documentsummaryinformation|compobj|\[content_types\]).*""")
        val best = if (wide.length >= narrow.length / 2) wide else narrow
        return best.lineSequence().map { it.trim() }.filter { it.length >= 3 && !noise.matches(it) }.joinToString("\n")
    }

    private fun head(f: File, max: Int): String {
        val bytes = RandomAccessFile(f, "r").use { r ->
            val n = minOf(r.length(), max.toLong()).toInt()
            ByteArray(n).also { r.readFully(it) }
        }
        val utf = String(bytes, Charsets.UTF_8)
        return if (utf.count { it == '\uFFFD' } > utf.length / 20) String(bytes, Charsets.ISO_8859_1) else utf
    }

    /** Spaces collapsed, at most one empty line in a row. */
    private fun tidy(s: String): String = s
        .replace('\u00A0', ' ')
        .replace(Regex("[\\t\\x0B\\f\\r ]+"), " ")
        .replace(Regex(" ?\\n ?"), "\n")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    /** True when the text looks like real words, not font codes or binary noise. */
    fun readable(s: String): Boolean {
        val t = s.filter { !it.isWhitespace() }
        if (t.length < 40) return false
        val letters = t.count { it.isLetterOrDigit() }
        val words = s.split(Regex("\\s+")).count { w -> w.length in 2..20 && w.count { it.isLetter() } >= 2 }
        return letters >= t.length * 0.7 && words >= 8
    }

    /**
     * Hides long numbers before anything leaves the phone: Aadhaar, account, card and phone
     * numbers keep only their last 4 digits; PAN numbers keep their pattern.
     */
    fun mask(s: String): String {
        var out = Regex("""(?<![\dA-Za-z])\d[\d -]{7,22}\d(?![\dA-Za-z])""").replace(s) { m ->
            val digits = m.value.count { it.isDigit() }
            if (digits < 9) m.value else {
                var keep = 4
                m.value.reversed().map { ch -> if (ch.isDigit() && keep-- <= 0) 'X' else ch }.joinToString("").reversed()
            }
        }
        out = Regex("""\b[A-Z]{5}\d{4}[A-Z]\b""").replace(out) { "XXXXX" + it.value.substring(5, 9) + "X" }
        return out
    }

    // ------------------------------------------------------------------- sort

    @Volatile private var running = false
    @Volatile private var stopAsked = false

    fun isRunning() = running
    fun cancel() { stopAsked = true }

    class SortResult(val total: Int, val fromCache: Int, val sorted: Int, val failed: Int, val stopped: Boolean, val error: String?)

    /**
     * Sorts every document with the AI: phone cache first, then the server's cache (/v1/documents/lookup),
     * then reads the rest on the phone and sends their words (/v1/documents/classify). Outside the main thread.
     * It ends by itself at [until]; what is left waits for the next time.
     */
    fun sortAll(ctx: Context, until: Long = Long.MAX_VALUE, progress: (String) -> Unit): SortResult {
        if (running) return SortResult(0, 0, 0, 0, false, "already running")
        running = true
        stopAsked = false
        try {
            Backend.ensureConnected(ctx)
            val store = LabelStore.get(ctx)
            progress("Finding documents…")
            val docs = scan(ctx)
            val byHash = LinkedHashMap<String, Doc>()
            var hashed = 0
            for (d in docs) {
                if (stopAsked) return SortResult(docs.size, 0, 0, 0, true, null)
                hashOf(ctx, d)?.let { byHash.putIfAbsent(it, d) }
                if (++hashed % 50 == 0) progress("Step 1/2: checking files $hashed of ${docs.size}")
            }
            val known = store.allDocLabels().keys
            var todo = byHash.keys.filter { it !in known }
            val fromPhone = byHash.size - todo.size

            // Labels the server already has (from before a reinstall, or another phone).
            var fromServer = 0
            for (part in todo.chunked(1000)) {
                val res = Backend.docLookup(ctx, part)
                val k = res.optJSONObject("known") ?: JSONObject()
                for (h in k.keys()) { store.putDocLabel(h, k.getJSONObject(h)); fromServer++ }
            }
            todo = todo.filter { store.docLabel(it) == null }
            CleanLog.add("DOCS: ${docs.size} files, ${byHash.size} different; labels on phone=$fromPhone, from server=$fromServer, to read=${todo.size}")

            var sorted = 0
            var failed = 0
            val pending = ArrayList<String>()
            var batch = JSONArray()
            var batchBytes = 0
            var fatal: String? = null

            fun send() {
                if (batch.length() == 0) return
                val res = try {
                    Backend.docClassify(ctx, batch)
                } catch (e: Exception) {
                    CleanLog.add("DOCS: upload failed: ${e.message}")
                    failed += batch.length()
                    batch = JSONArray(); batchBytes = 0
                    return
                }
                val results = res.optJSONArray("results") ?: JSONArray()
                for (i in 0 until results.length()) {
                    val o = results.getJSONObject(i)
                    store.putDocLabel(o.getString("hash"), o)
                    sorted++
                }
                val errors = res.optJSONArray("errors") ?: JSONArray()
                for (i in 0 until errors.length()) {
                    val e = errors.getJSONObject(i)
                    if (e.optBoolean("pending")) pending.add(e.getString("hash")) else failed++
                    if (e.optBoolean("fatal")) fatal = e.optString("error")
                }
                batch = JSONArray(); batchBytes = 0
            }

            for ((n, h) in todo.withIndex()) {
                if (stopAsked || fatal != null || System.currentTimeMillis() > until) break
                val d = byHash[h] ?: continue
                progress("Step 2/2: AI reading ${n + 1} of ${todo.size} (${d.name.take(40)})")
                val x = extract(d)
                val o = JSONObject()
                    .put("hash", h).put("name", d.name).put("ext", d.ext).put("size", d.size)
                    .put("pages", x.pages).put("folder", d.folder).put("text", x.text)
                    .put("truncated", x.truncated).put("locked", x.locked)
                if (x.image != null) o.put("image", Base64.encodeToString(x.image, Base64.NO_WRAP))
                val bytes = o.toString().toByteArray(Charsets.UTF_8).size
                if (batch.length() > 0 && (batch.length() >= MAX_BATCH || batchBytes + bytes > MAX_BODY)) send()
                batch.put(o)
                batchBytes += bytes
            }
            if (!stopAsked && fatal == null) send()

            // Labels the server was still working on: pick them up.
            var round = 0
            while (pending.isNotEmpty() && round < 3 && !stopAsked && System.currentTimeMillis() < until) {
                round++
                progress("Waiting for ${pending.size} labels from the AI…")
                Thread.sleep(20_000)
                val res = Backend.docLookup(ctx, pending)
                val k = res.optJSONObject("known") ?: JSONObject()
                for (h in k.keys()) { store.putDocLabel(h, k.getJSONObject(h)); sorted++ }
                pending.retainAll { !k.has(it) }
            }
            failed += pending.size
            CleanLog.add("DOCS: sorted=$sorted failed=$failed stopped=$stopAsked${fatal?.let { " error=$it" } ?: ""}")
            return SortResult(docs.size, fromPhone + fromServer, sorted, failed, stopAsked, fatal)
        } finally {
            running = false
        }
    }

    // ----------------------------------------------------------------- remove

    /** A content:// uri to open the file in another app, or null when it is not in the media list. */
    fun uri(d: Doc): Uri? = if (d.id >= 0) ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), d.id) else null

    fun mimeOf(d: Doc): String = d.mime.ifBlank {
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(d.ext) ?: "*/*"
    }

    /** Moves the documents to SiftTrash/<day> (restorable from the Trash tab for 7 days). */
    fun moveToTrash(ctx: Context, items: List<Item>): String {
        val r = Engine.moveOther(ctx, items.map { it.doc.file to it.kind })
        ServerSync.report(ctx, "trash", r.moved, r.bytes, r.failed, what = "Documents")
        return "DOCS: moved ${r.moved} files to SiftTrash (restorable for 7 days), failed=${r.failed}"
    }

    /** Deletes the documents for good. */
    fun deleteForever(ctx: Context, items: List<Item>): String {
        var deleted = 0
        var bytes = 0L
        val gone = ArrayList<String>()
        for (it in items) {
            val f = it.doc.file
            val len = f.length()
            if (f.isFile && f.delete()) { deleted++; bytes += len; gone.add(f.path) }
        }
        if (gone.isNotEmpty()) android.media.MediaScannerConnection.scanFile(ctx, gone.toTypedArray(), null, null)
        ServerSync.report(ctx, "delete_forever", deleted, bytes, items.size - deleted)
        return "DOCS: $deleted files deleted for good (${Ui.size(bytes)} freed), failed=${items.size - deleted}"
    }
}
