package com.sift.clean

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** File operations: test files, WhatsApp folder checks, and the clean run itself. */
object Engine {
    private const val TRASH_DAYS = 7

    val base: File get() = File(Environment.getExternalStorageDirectory(), "SiftTest")

    private val whatsappRoots: List<File> get() {
        val s = Environment.getExternalStorageDirectory()
        return listOf(
            File(s, "Android/media/com.whatsapp/WhatsApp/Media"),
            File(s, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media"),
            File(s, "WhatsApp/Media"),
            File(s, "WhatsApp Business/Media"),
        )
    }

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

    /** The scheduled job: move everything in SiftTest/in to dated trash, purge old trash. */
    fun cleanTest(ctx: Context): String {
        val inDir = File(base, "in")
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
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
}
