package com.sift.clean

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** File operations: test files, WhatsApp folder checks, the AI clean run and its trash. */
object Engine {
    private const val TRASH_DAYS = 7

    val base: File get() = File(Environment.getExternalStorageDirectory(), "SiftTest")

    /** Trash for AI cleans. A .nomedia file keeps it out of the gallery and out of the next scan. */
    val trashRoot: File get() = File(Environment.getExternalStorageDirectory(), "SiftTrash")

    private val whatsappRoots: List<File> get() {
        val s = Environment.getExternalStorageDirectory()
        return listOf(
            File(s, "Android/media/com.whatsapp/WhatsApp/Media"),
            File(s, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media"),
            File(s, "WhatsApp/Media"),
            File(s, "WhatsApp Business/Media"),
        )
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)
    fun dayStamp() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    fun makeTestFiles(): String {
        val dir = File(base, "in")
        if (!dir.exists() && !dir.mkdirs()) return "FAIL: could not create SiftTest/in (is All files access granted?)"
        var ok = 0
        for (i in 1..20) {
            val f = File(dir, "dummy_${System.currentTimeMillis()}_$i.jpg")
            try { f.writeText("sift test file $i"); ok++ } catch (_: Exception) {}
        }
        return "$ok/20 test files created: ${dir.absolutePath}"
    }

    /** Read-only look at the WhatsApp media folders. */
    fun scanWhatsApp(): String {
        val sb = StringBuilder()
        for (r in whatsappRoots) {
            sb.append("${r.path}\n  exists=${r.exists()} canRead=${r.canRead()} canWrite=${r.canWrite()}\n")
            if (r.exists()) {
                val kids = r.listFiles()
                if (kids == null) sb.append("  listFiles = null (access blocked)\n")
                else kids.filter { it.isDirectory }.sortedBy { it.name }.forEach { d ->
                    val n = d.listFiles()?.count { it.isFile }
                    sb.append("  ${d.name}: ${n ?: "?"} files\n")
                }
            }
        }
        return sb.toString()
    }

    /** Creates, moves and deletes a harmless probe file inside each WhatsApp Images folder. */
    fun probeWhatsApp(ctx: Context): String {
        val sb = StringBuilder()
        val trash = File(base, "trash").also { it.mkdirs() }
        var tried = 0
        for (r in whatsappRoots) {
            val images = r.listFiles()?.firstOrNull { it.isDirectory && it.name.endsWith("Images") } ?: continue
            tried++
            val probe = File(images, "sift_probe_${System.currentTimeMillis()}.tmp")
            val created = try { probe.writeText("probe"); probe.exists() } catch (e: Exception) { false }
            val target = File(trash, probe.name)
            val moved = created && probe.renameTo(target)
            val deleted = if (moved) target.delete() else (created && probe.delete())
            sb.append("${images.path}\n  create=$created move=$moved delete=$deleted\n")
            MediaScannerConnection.scanFile(ctx, arrayOf(probe.path), null, null)
        }
        if (tried == 0) sb.append("No WhatsApp Images folder found (is WhatsApp installed?)\n")
        return sb.toString()
    }

    /** The test job (no backend): move everything in SiftTest/in to dated trash, purge old trash. */
    fun cleanTest(ctx: Context): String {
        val inDir = File(base, "in")
        val day = dayStamp()
        val trashDay = File(base, "trash/$day")
        var moved = 0
        var failed = 0
        val files = inDir.listFiles()?.filter { it.isFile } ?: emptyList()
        if (files.isNotEmpty()) trashDay.mkdirs()
        val paths = ArrayList<String>()
        for (f in files) {
            val t = File(trashDay, f.name)
            if (f.renameTo(t)) { moved++; paths.add(f.path) } else failed++
        }
        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(ctx, paths.toTypedArray(), null, null)

        var purged = 0
        val cutoff = System.currentTimeMillis() - TRASH_DAYS * 24L * 3600 * 1000
        File(base, "trash").listFiles()?.forEach { d ->
            if (d.isDirectory && d.lastModified() < cutoff) { purged += d.walkBottomUp().count { it.delete() } }
        }
        return "clean: found=${files.size} moved=$moved failed=$failed purgedOldTrash=$purged"
    }

    // ------------------------------------------------------------------ AI clean

    private class Labeled(val hash: String, val label: LabelStore.Label)

    private fun labelFor(store: LabelStore, im: Gallery.Img): Labeled? {
        val h = store.cachedHash(im.id, im.size, im.modified) ?: return null
        val l = store.label(h) ?: return null
        return Labeled(h, l)
    }

    /** What the AI thinks the gallery holds, and how much the current rules would move. */
    fun aiSummary(ctx: Context): String {
        val store = LabelStore.get(ctx)
        val rules = Rules.load(ctx)
        val imgs = Gallery.list(ctx)
        val tops = HashMap<String, Int>()
        var labeled = 0
        var protectedCount = 0
        var wouldMove = 0
        for (im in imgs) {
            val x = labelFor(store, im) ?: continue
            labeled++
            tops[x.label.top] = (tops[x.label.top] ?: 0) + 1
            if (Rules.PROTECTED.any { (x.label.scores[it] ?: 0.0) >= Rules.PROTECT_AT }) protectedCount++
            if (!store.isKept(x.hash) && Rules.match(x.label, rules, Rules.folderKind(im.path)) != null) wouldMove++
        }
        val sb = StringBuilder("AI SUMMARY: ${imgs.size} images, $labeled labeled, ${imgs.size - labeled} not labeled yet\n")
        tops.entries.sortedByDescending { it.value }.forEach { sb.append("  ${it.key}: ${it.value}\n") }
        sb.append("Protected (ID / document / personal photo): $protectedCount\n")
        val ruleText = rules.joinToString { "${it.category}>=${Math.round(it.minConf * 100)}%" }.ifEmpty { "none" }
        sb.append("Current rules ($ruleText) would move: $wouldMove")
        return sb.toString()
    }

    // ------------------------------------------------------------ review & delete

    /**
     * One labeled gallery image. [group] is the protected kind when the AI saw an ID card,
     * document or person (score >= PROTECT_AT), otherwise its best trashable kind.
     */
    class Pick(
        val id: Long,
        val path: String,
        val size: Long,
        val hash: String,
        val group: String,
        val conf: Double,
        val caption: String,
        val ocr: String,
        val isProtected: Boolean,
        val kept: Boolean,
        val scores: Map<String, Double> = emptyMap(),
        /** CAMERA or SCREENSHOT when the folder says so, else null. */
        val folder: String? = null,
        /** False for photos the AI has not read yet. */
        val labeled: Boolean = true,
        /** When the photo was taken or saved (ms). */
        val modified: Long = 0,
    ) {
        val name: String get() = File(path).name

        /** What the lists sort it under; empty while the AI has still to read it. */
        val tag: String get() = if (group == UNREAD) "" else group
        val isCamera: Boolean get() = folder == Rules.CAMERA

        /** The rule kind that would send this photo to trash, or null to keep it. */
        fun matches(rules: List<Rules.Rule>): String? =
            if (isProtected || kept || !labeled) null else Rules.match(LabelStore.Label(group, caption, scores), rules, folder)

        /** True when this photo would be cleaned if [kind] were switched on at [minConf] (its main kind only). */
        fun wouldClean(kind: String, minConf: Double): Boolean =
            labeled && !isProtected && !kept && group == kind && (scores[kind] ?: 0.0) >= maxOf(minConf, Rules.MIN_CONF_FLOOR)
    }

    /** Not a kind of the AI: photos it has not read yet, and photos that cannot be opened. */
    const val UNREAD = "unread"
    const val UNREADABLE = "unreadable"

    class Review(
        val total: Int,
        /** Every labeled image (outside SiftTrash), most recent first. */
        val all: List<Pick>,
        /** Trashable kind -> images the AI is at least minConf sure about, most sure first. */
        val byCategory: LinkedHashMap<String, List<Pick>>,
        /** Protected kind -> number of images kept safe. */
        val protectedCounts: Map<String, Int>,
    ) {
        val labeled: Int get() = all.count { it.labeled }
    }

    /**
     * Every photo in the gallery: with its kind, confidence, caption and text once the AI has read
     * it. Before that, camera photos and screenshots are known by folder and the rest is UNREAD.
     */
    fun catalog(ctx: Context): Pair<Int, List<Pick>> {
        val store = LabelStore.get(ctx)
        val imgs = Gallery.list(ctx)
        val hashes = store.allHashes()
        val labels = store.allLabels()
        val kept = store.keptHashes()
        val broken = Rules.unreadable(ctx)
        val trashPath = trashRoot.absolutePath
        val out = ArrayList<Pick>()
        for (im in imgs) {
            // The phone's list still has files that were moved a moment ago.
            if (im.path.isBlank() || im.path.startsWith(trashPath) || !File(im.path).isFile) continue
            val h = hashes[im.id]?.takeIf { it.first == im.size && it.second == im.modified }?.third ?: ""
            out.add(pick(im.id, im.path, im.size, h, labels[h], h in kept, h.isNotEmpty() && h in broken, im.modified * 1000))
        }
        return out.size to out
    }

    private fun pick(id: Long, path: String, size: Long, h: String, l: LabelStore.Label?, kept: Boolean, broken: Boolean, modified: Long): Pick {
        val folder = Rules.folderKind(path)
        if (l == null) {
            val group = folder ?: if (broken) UNREADABLE else UNREAD
            return Pick(id, path, size, h, group, if (folder != null) 1.0 else 0.0, "", "", folder == Rules.CAMERA, kept, emptyMap(), folder, labeled = false, modified = modified)
        }
        val s = if (folder == Rules.SCREENSHOT) l.scores + (Rules.SCREENSHOT to 1.0) else l.scores
        val prot = Rules.PROTECTED.filter { (s[it] ?: 0.0) >= Rules.PROTECT_AT }.maxByOrNull { s[it] ?: 0.0 }
        val group = folder ?: prot ?: Rules.TRASHABLE.keys.maxByOrNull { s[it] ?: 0.0 } ?: "other"
        val conf = if (folder != null) 1.0 else s[group] ?: 0.0
        return Pick(id, path, size, h, group, conf, l.caption, l.ocr, prot != null || folder == Rules.CAMERA, kept, s, folder, modified = modified)
    }

    /** Photos that are only in the cloud, by the path they had, with what the AI said when they were here. */
    fun away(ctx: Context, files: Map<String, CloudStored>): List<Pick> {
        if (files.isEmpty()) return emptyList()
        val store = LabelStore.get(ctx)
        val labels = store.allLabels()
        val kept = store.keptHashes()
        var id = -1L // the phone's own ids are not negative
        return files.map { (path, s) -> pick(--id, path, s.size, s.sha256, labels[s.sha256], s.sha256 in kept, false, s.second) }
    }

    /**
     * Groups the labeled gallery for the user to pick what to delete. Protected images,
     * images restored before, and images the AI is less sure about than minConf are left out.
     */
    fun review(ctx: Context, minConf: Double): Review {
        val (total, all) = catalog(ctx)
        val floor = maxOf(minConf, Rules.MIN_CONF_FLOOR)
        val ordered = LinkedHashMap<String, List<Pick>>()
        for (cat in Rules.TRASHABLE.keys) {
            val list = all.filter { it.group == cat && !it.isProtected && !it.kept && it.conf >= floor }
            if (list.isNotEmpty()) ordered[cat] = list.sortedByDescending { it.conf }
        }
        val safe = all.filter { it.isProtected }.groupingBy { it.group }.eachCount()
        return Review(total, all, ordered, safe)
    }

    /** Names for files moved by hand or by a "+ Auto" rule. */
    private val FILE_KINDS = mapOf(
        "photo" to "Photos", "video" to "Videos", "whatsapp_image" to "WhatsApp photos", "whatsapp_video" to "WhatsApp videos",
        "installer" to "Installer files", "whatsapp_document" to "WhatsApp documents", "whatsapp_sticker" to "WhatsApp stickers",
    )

    /** Display name of any AI kind. */
    fun kindName(cat: String): String =
        FILE_KINDS[cat] ?: Rules.TRASHABLE[cat] ?: Rules.PROTECTED_NAMES[cat] ?: Audio.KINDS[cat] ?: Docs.KINDS[cat]
            ?: FileGroups.UNTAGGED[cat] ?: when (cat) { Docs.UNSORTED -> "Document"; UNREAD -> "Not read by the AI yet"; UNREADABLE -> "Cannot be opened"; else -> cat }

    /** Moves files chosen on the screen to the trash, camera files too. The result can be undone with restoreItems. */
    fun moveChosen(ctx: Context, files: List<Pair<File, String>>, what: String): Batch {
        val b = moveFiles(ctx, files, byHand = true)
        ServerSync.report(ctx, "trash", b.moved, b.bytes, b.failed, b.items.groupingBy { it.kind }.eachCount(), what = what)
        CleanLog.add("TRASH: moved ${b.moved} ($what), failed=${b.failed}")
        return b
    }

    /** Does the user want files deleted at once, without the Trash? The automatic clean always uses the Trash. */
    fun direct(ctx: Context) = prefs(ctx).getBoolean("direct_delete", false)
    fun setDirect(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("direct_delete", on).apply(); CleanLog.add("delete without the Trash: $on") }

    /** Deletes files chosen on the screen for good; the items say what is gone, they cannot be restored. */
    fun deleteChosen(ctx: Context, files: List<Pair<File, String>>, what: String): Batch {
        val gone = ArrayList<TrashItem>()
        var bytes = 0L
        var failed = 0
        for ((f, kind) in files) {
            val len = f.length()
            if (f.isFile && f.delete()) { gone.add(TrashItem(f.path, f, kind, "")); bytes += len } else failed++
        }
        if (gone.isNotEmpty()) MediaScannerConnection.scanFile(ctx, gone.map { it.orig }.toTypedArray(), null, null)
        ServerSync.report(ctx, "delete_forever", gone.size, bytes, failed, gone.groupingBy { it.kind }.eachCount(), what = what)
        CleanLog.add("DELETED FOR GOOD: ${gone.size} ($what), failed=$failed")
        return Batch(gone.size, failed, bytes, gone)
    }

    /** Writes every label (file, folder, kind, confidence, caption, text in the image) to Download/SiftClean. */
    fun exportCsv(ctx: Context): String {
        val (total, every) = catalog(ctx)
        val all = every.filter { it.labeled || it.folder != null }
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SiftClean")
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val f = if (dir.isDirectory || dir.mkdirs()) File(dir, "sift-labels-$stamp.csv")
        else File(ctx.getExternalFilesDir(null), "sift-labels-$stamp.csv")
        fun q(s: String) = "\"" + s.replace("\"", "\"\"").replace('\n', ' ') + "\""
        f.bufferedWriter(Charsets.UTF_8).use { w ->
            w.write("\uFEFFfile,folder,size_kb,kind,confidence,protected,caption,text_in_image\n")
            for (p in all) {
                w.write(
                    listOf(
                        q(p.name), q(File(p.path).parent ?: ""), (p.size / 1024).toString(), q(kindName(p.group)),
                        String.format(Locale.US, "%.2f", p.conf), if (p.isProtected) "yes" else "no",
                        q(p.caption), q(p.ocr),
                    ).joinToString(",") + "\n",
                )
            }
        }
        return "LIST SAVED: ${all.size} labeled of $total photos -> ${f.absolutePath}"
    }

    /** Images and bytes currently in SiftTrash. */
    fun trashSize(): Pair<Int, Long> {
        var n = 0
        var bytes = 0L
        trashRoot.listFiles()?.filter { it.isDirectory }?.forEach { d ->
            d.walkTopDown().filter { it.isFile && !it.name.endsWith(".tsv") }.forEach { n++; bytes += it.length() }
        }
        return n to bytes
    }

    /** Permanently deletes everything in SiftTrash. Cannot be undone. */
    fun emptyTrash(ctx: Context): String {
        val (n, bytes) = trashSize()
        var deleted = 0
        trashRoot.listFiles()?.filter { it.isDirectory }?.forEach { d -> deleted += d.walkBottomUp().count { it.delete() } }
        prefs(ctx).edit().remove("last_trash_day").apply()
        ServerSync.report(ctx, "trash_deleted", n, bytes)
        return "TRASH EMPTIED: $n images (${bytes / (1024 * 1024)} MB) deleted for good ($deleted files and folders)"
    }

    // ------------------------------------------------------------------ trash

    /** One photo in SiftTrash: where it came from, where it is now, the AI kind, the day it was moved. */
    class TrashItem(val orig: String, val file: File, val kind: String, val day: String) {
        /** Days until the clean deletes it for good. */
        val daysLeft: Int get() = try {
            val from = SimpleDateFormat("yyyyMMdd", Locale.US).parse(day)!!.time
            (TRASH_DAYS - ((System.currentTimeMillis() - from) / (24L * 3600 * 1000)).toInt()).coerceIn(0, TRASH_DAYS)
        } catch (_: Exception) { TRASH_DAYS }
    }

    /** What one move to the trash did. */
    class Batch(val moved: Int, val failed: Int, val bytes: Long, val items: List<TrashItem>) {
        operator fun component1() = moved
        operator fun component2() = failed
        val paths: Set<String> get() = items.mapTo(HashSet()) { it.orig }
    }

    /** Adds up one run of the scheduled clean, for the Activity page. */
    class Tally {
        var scanned = 0
        var moved = 0
        var bytes = 0L
        var failed = 0
        /** Old enough to go, but the AI has not read them yet. */
        var waiting = 0
        fun add(b: Batch) { moved += b.moved; bytes += b.bytes; failed += b.failed }
    }

    /** Every photo in SiftTrash that can still be restored, newest day first. */
    fun trashItems(): List<TrashItem> {
        val out = ArrayList<TrashItem>()
        val days = trashRoot.listFiles()?.filter { it.isDirectory && it.name.length == 8 }?.sortedByDescending { it.name } ?: return out
        for (d in days) {
            val list = File(d, "restore.tsv")
            if (!list.isFile) continue
            for (line in list.readLines().asReversed()) {
                val p = line.split('\t')
                if (p.size < 2) continue
                val f = File(p[1])
                if (f.isFile) out.add(TrashItem(p[0], f, p.getOrElse(2) { "" }, d.name))
            }
        }
        return out
    }

    /** Puts photos back where they were; restored photos are never moved again by the rules. */
    fun restore(ctx: Context, items: List<TrashItem>): String {
        val (restored, failed) = restoreItems(ctx, items)
        return "RESTORE: $restored photos back in the gallery, failed=$failed (restored photos are never moved again)"
    }

    /** Puts files back. With [keep] the automatic clean never moves them again; Undo right after a move leaves the rules as they were. */
    fun restoreItems(ctx: Context, items: List<TrashItem>, keep: Boolean = true): Pair<Int, Int> {
        val store = LabelStore.get(ctx)
        var restored = 0
        var failed = 0
        val back = ArrayList<String>()
        val done = HashSet<String>()
        val keptHashes = ArrayList<String>()
        val keptPaths = ArrayList<String>()
        for (t in items) {
            val orig = File(t.orig)
            if (!t.file.isFile || orig.exists()) { failed++; continue }
            val h = if (!keep) null else try { t.file.inputStream().use { Gallery.sha256(it) } } catch (_: Exception) { null }
            orig.parentFile?.mkdirs()
            if (t.file.renameTo(orig)) {
                restored++
                back.add(orig.path)
                done.add(t.file.path)
                if (h != null) { store.keep(h); keptHashes.add(h) }
                if (keep && t.kind !in Rules.TRASHABLE) keptPaths.add(orig.path)
            } else {
                failed++
            }
        }
        dropFromManifests(items.map { it.day }.toSet(), done)
        if (back.isNotEmpty()) MediaScannerConnection.scanFile(ctx, back.toTypedArray(), null, null)
        Rules.keepFiles(ctx, keptPaths)
        ServerSync.report(ctx, "restore", restored, failed = failed, hashes = keptHashes, what = items.map { kindName(it.kind) }.distinct().singleOrNull())
        return restored to failed
    }

    /** Files unticked in "Review next cleanup": the automatic clean leaves them alone from now on. */
    fun keep(ctx: Context, items: List<Stock.Item>) {
        if (items.isEmpty()) return
        val store = LabelStore.get(ctx)
        for (i in items) if (i.hash.isNotEmpty()) store.keep(i.hash)
        Rules.keepFiles(ctx, items.filter { it.hash.isEmpty() }.map { it.path })
        CleanLog.add("KEEP: ${items.size} files unticked in the review stay")
    }

    /** Deletes photos in SiftTrash for good. */
    fun deleteFromTrash(ctx: Context, items: List<TrashItem>): String {
        var deleted = 0
        var bytes = 0L
        val done = HashSet<String>()
        val kinds = HashMap<String, Int>()
        for (t in items) {
            val len = t.file.length()
            if (t.file.delete()) {
                deleted++
                bytes += len
                done.add(t.file.path)
                if (t.kind.isNotEmpty()) kinds[t.kind] = (kinds[t.kind] ?: 0) + 1
            }
        }
        dropFromManifests(items.map { it.day }.toSet(), done)
        ServerSync.report(ctx, "trash_deleted", deleted, bytes, items.size - deleted, kinds)
        return "TRASH: $deleted photos deleted for good (${bytes / 1_048_576} MB freed)"
    }

    private fun dropFromManifests(days: Set<String>, trashedPaths: Set<String>) {
        if (trashedPaths.isEmpty()) return
        for (day in days) {
            val list = File(File(trashRoot, day), "restore.tsv")
            if (!list.isFile) continue
            val keep = list.readLines().filter { line -> line.split('\t').getOrNull(1) !in trashedPaths }
            if (keep.isEmpty()) list.delete() else list.writeText(keep.joinToString("\n", postfix = "\n"))
        }
    }

    /** Renames files into today's trash folder, writes the restore list, updates the gallery. Camera files only go when a person chose them ([byHand]). */
    private fun moveFiles(ctx: Context, files: List<Pair<File, String>>, byHand: Boolean = false): Batch {
        val day = dayStamp()
        val dayDir = File(trashRoot, day)
        val trashPath = trashRoot.canonicalPath
        var failed = 0
        var bytes = 0L
        val items = ArrayList<TrashItem>()
        val gone = ArrayList<String>()
        // Written file by file: if Android stops the app halfway, everything moved so far can still be restored.
        val manifest by lazy { java.io.FileOutputStream(File(dayDir, "restore.tsv"), true) }
        val inTrash = HashMap<String?, Boolean>() // by folder: asking for every file is slow
        for ((src, kind) in files) {
            if (inTrash.getOrPut(src.parent) { src.canonicalPath.startsWith(trashPath) }) continue
            if (!byHand && Rules.folderKind(src.path) == Rules.CAMERA) continue // the automatic clean never takes camera files
            if (!src.isFile || !ensureTrashDir(dayDir)) { failed++; continue }
            val dest = freeName(File(dayDir, src.name))
            if (src.renameTo(dest)) {
                bytes += dest.length()
                items.add(TrashItem(src.path, dest, kind, day))
                gone.add(src.path)
                manifest.write("${src.path}\t${dest.path}\t$kind\n".toByteArray())
            } else {
                failed++
            }
        }
        if (items.isNotEmpty()) { manifest.close(); prefs(ctx).edit().putString("last_trash_day", day).apply() }
        // Tell MediaStore the moved files are gone from the gallery.
        if (gone.isNotEmpty()) MediaScannerConnection.scanFile(ctx, gone.toTypedArray(), null, null)
        return Batch(items.size, failed, bytes, items)
    }

    /** The scheduled AI job: move images matching the rules to SiftTrash/<day>, purge old days. */
    fun cleanByRules(ctx: Context, tally: Tally = Tally()): String {
        val rules = Rules.load(ctx)
        val dry = Rules.dryRun(ctx)
        val store = LabelStore.get(ctx)
        val imgs = Gallery.list(ctx)
        val trashPath = trashRoot.canonicalPath
        var unlabeled = 0
        var matched = 0
        val byRule = LinkedHashMap<String, Int>()
        val samples = ArrayList<String>()
        val toMove = ArrayList<Pair<File, String>>()

        if (rules.isNotEmpty()) {
            for (im in imgs) {
                val x = labelFor(store, im)
                if (x == null) { unlabeled++; continue }
                if (store.isKept(x.hash)) continue
                val cat = Rules.match(x.label, rules, Rules.folderKind(im.path)) ?: continue
                if (im.path.isBlank()) continue
                val src = File(im.path)
                if (src.canonicalPath.startsWith(trashPath)) continue
                matched++
                byRule[cat] = (byRule[cat] ?: 0) + 1
                if (samples.size < 15) {
                    samples.add(String.format(Locale.US, "%s %.2f %s | %s", cat, x.label.scores[cat] ?: 1.0, im.path, x.label.caption))
                }
                if (!dry) toMove.add(src to cat)
            }
        }
        tally.scanned += imgs.size
        val (moved, failed) = moveFiles(ctx, toMove).also { tally.add(it) }
        val purged = purgeTrash()
        if (rules.isNotEmpty()) {
            ServerSync.report(ctx, "clean_run", if (dry) matched else moved, failed = failed, kinds = byRule, testMode = dry)
        }

        val head = when {
            rules.isEmpty() -> "AI CLEAN: no rules ticked, nothing moved"
            dry -> "AI CLEAN (DRY RUN, nothing moved): gallery=${imgs.size} unlabeled=$unlabeled wouldMove=$matched"
            else -> "AI CLEAN: gallery=${imgs.size} unlabeled=$unlabeled matched=$matched moved=$moved failed=$failed"
        }
        val sb = StringBuilder(head)
        if (byRule.isNotEmpty()) sb.append("\n  by rule: $byRule")
        for (s in samples) sb.append("\n  ").append(s)
        sb.append("\n  purgedOldTrash=$purged")
        return sb.toString()
    }

    /** The scheduled clean: photos by the AI rules, the audio and document kinds and WhatsApp chats switched on, then the "+ Auto" rules. */
    fun cleanAll(ctx: Context, tally: Tally = Tally()): String =
        cleanByRules(ctx, tally) + "\n" + cleanFiles(ctx, tally) + "\n" + cleanChats(ctx, tally) + "\n" + cleanAuto(ctx, tally)

    /** The rules made with "+ Auto" (see AutoRules for what always stays). */
    private fun cleanAuto(ctx: Context, tally: Tally): String {
        val rules = Stock.rules(ctx).filter { it.on }
        if (rules.isEmpty()) return "AUTO RULES: none switched on"
        val s = Stock.load(ctx)
        val pick = LinkedHashMap<String, Stock.Item>()
        for (r in rules) for (i in Stock.going(s, r)) pick.putIfAbsent(i.path, i)
        tally.waiting += rules.flatMapTo(HashSet()) { r -> Stock.waiting(s, r).map { it.path } }.size
        // No category names: they can be the name of a chat.
        val head = rules.joinToString { "${it.type}${if (it.group != null) "(one category)" else ""}>${it.days}d" }
        if (Rules.dryRun(ctx)) return "AUTO RULES (TEST MODE, nothing moved): would move ${pick.size}, $head"
        val b = moveFiles(ctx, pick.values.filter { it.file.isFile }.map { it.file to it.kind }).also { tally.add(it) }
        if (b.moved > 0) ServerSync.report(ctx, "clean_run", b.moved, b.bytes, b.failed)
        return "AUTO RULES: moved=${b.moved} failed=${b.failed}, $head"
    }

    /** Moves files received in the WhatsApp chats switched on to SiftTrash (see WaAuto for what stays). */
    private fun cleanChats(ctx: Context, tally: Tally): String {
        val on = WhatsApp.autoOn(ctx)
        if (on.isEmpty()) return "CHATS CLEAN: no WhatsApp chats switched on"
        val plan = WhatsApp.autoPlan(ctx, WhatsApp.files(ctx), on)
        // Counts only: chat names do not go into the log.
        val head = "chats=${on.size} ${plan.counts}"
        tally.waiting += plan.counts[WaAuto.Verdict.NOT_READ] ?: 0
        if (Rules.dryRun(ctx)) return "CHATS CLEAN (TEST MODE, nothing moved): would move ${plan.go.size}, $head"
        val (moved, failed) = moveFiles(ctx, plan.go.map { it.file to "whatsapp_${it.kind}" }).also { tally.add(it) }
        if (moved > 0) ServerSync.report(ctx, "clean_run", moved, failed = failed)
        return "CHATS CLEAN: moved=$moved failed=$failed, $head"
    }

    /**
     * Moves audio and documents of the kinds switched on to SiftTrash. Documents need an AI kind
     * already on the phone (nothing is uploaded here); important ones always stay.
     */
    private fun cleanFiles(ctx: Context, tally: Tally): String {
        val on = Rules.fileKinds(ctx)
        if (on.isEmpty()) return "FILES CLEAN: no audio or document kinds switched on"
        val dry = Rules.dryRun(ctx)
        val kept = Rules.keptFiles(ctx)
        val now = System.currentTimeMillis()
        val toMove = ArrayList<Pair<File, String>>()
        if (Audio.KINDS.keys.any { it in on }) {
            for (c in Audio.scan(ctx).clips) {
                if (Rules.mayMoveFile(c.kind, on, false, now - c.modified, c.path in kept)) toMove.add(File(c.path) to c.kind)
            }
        }
        if (Docs.KINDS.keys.any { it in on }) {
            for (d in Docs.items(ctx, Docs.scan(ctx))) {
                val label = d.label ?: continue
                if (Rules.mayMoveFile(d.kind, on, label.important, now - d.doc.modified, d.doc.path in kept)) toMove.add(d.doc.file to d.kind)
            }
        }
        val byKind = toMove.groupingBy { it.second }.eachCount()
        if (dry) return "FILES CLEAN (TEST MODE, nothing moved): would move ${toMove.size} $byKind"
        val (moved, failed) = moveFiles(ctx, toMove).also { tally.add(it) }
        if (moved > 0) ServerSync.report(ctx, "clean_run", moved, failed = failed)
        return "FILES CLEAN: moved=$moved failed=$failed $byKind"
    }

    /** Moves everything from the last clean day back to where it was, and never moves it again. */
    fun restoreLast(ctx: Context): String {
        val day = prefs(ctx).getString("last_trash_day", null) ?: return "RESTORE: nothing to restore"
        val items = trashItems().filter { it.day == day }
        if (items.isEmpty()) return "RESTORE: nothing left from $day (already restored or purged)"
        prefs(ctx).edit().remove("last_trash_day").apply()
        return restore(ctx, items)
    }

    private fun ensureTrashDir(dayDir: File): Boolean {
        if (!dayDir.isDirectory && !dayDir.mkdirs()) return false
        val noMedia = File(trashRoot, ".nomedia")
        if (!noMedia.exists()) try { noMedia.createNewFile() } catch (_: Exception) {}
        return true
    }

    fun freeName(f: File): File {
        if (!f.exists()) return f
        val stem = f.nameWithoutExtension
        val ext = if (f.extension.isEmpty()) "" else ".${f.extension}"
        var i = 1
        while (true) {
            val c = File(f.parentFile, "${stem}_$i$ext")
            if (!c.exists()) return c
            i++
        }
    }

    /** Without it no file can be moved or deleted. */
    fun mayMove(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Empties what has been in the Trash for its 7 days, also when the schedule is off. Not on the main thread. */
    fun purge(ctx: Context) {
        val n = try { if (mayMove(ctx)) purgeTrash() else 0 } catch (e: Exception) { CleanLog.add("TRASH: ${e.javaClass.simpleName}"); 0 }
        if (n > 0) CleanLog.add("TRASH: $n files and folders deleted after $TRASH_DAYS days")
    }

    /** Deletes SiftTrash/<yyyyMMdd> folders whose files all had their TRASH_DAYS. */
    private fun purgeTrash(): Int {
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply { isLenient = false }
        val now = System.currentTimeMillis()
        var n = 0
        trashRoot.listFiles()?.forEach { d ->
            if (!d.isDirectory || d.name.length != 8) return@forEach
            val t = (try { fmt.parse(d.name)?.time } catch (_: Exception) { null }) ?: return@forEach
            if (RunTimes.trashOver(t, TRASH_DAYS, now)) n += d.walkBottomUp().count { it.delete() }
        }
        return n
    }
}
