package com.sift.clean

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * Audio scan, done on the phone without the AI: finds every audio file (MediaStore plus the
 * usual call-recording folders), sorts it into a kind from its folder, name and MediaStore
 * flags, and reads call details (number or name, call time) from call-recording file names.
 */
object Audio {

    /** Audio kinds in screen order, with their names. */
    val KINDS: Map<String, String> = linkedMapOf(
        "call_recording" to "Call recordings",
        "voice_recording" to "Voice recordings",
        "whatsapp_voice" to "WhatsApp voice notes",
        "whatsapp_audio" to "WhatsApp audio",
        "music" to "Music",
        "ringtone" to "Ringtones and alerts",
        "other_audio" to "Other audio",
    )

    private val EXTS = setOf("mp3", "m4a", "aac", "amr", "3gp", "3ga", "wav", "ogg", "opus", "flac", "awb", "wma", "mid", "midi")

    class Clip(
        val id: Long,
        val path: String,
        val size: Long,
        val durationMs: Long,
        /** When the file was made or last changed (ms). */
        val modified: Long,
        val mime: String,
        val kind: String,
        /** Call recordings only: phone number and contact name read from the file name. */
        val number: String? = null,
        val contact: String? = null,
        /** Call recordings only: call time from the file name, else 0. */
        val callAt: Long = 0L,
        val direction: String? = null,
    ) {
        val name: String get() = File(path).name
        val ext: String get() = File(path).extension.lowercase(Locale.ROOT)
        /** When the call or recording happened: from the name if known, else the file time. */
        val at: Long get() = if (callAt > 0) callAt else modified
        /** Who: contact name, else number, else the file name. */
        val title: String get() = contact ?: number ?: File(path).nameWithoutExtension
    }

    class Result(val clips: List<Clip>) {
        val byKind: Map<String, List<Clip>> = clips.groupBy { it.kind }
        val totalBytes: Long = clips.sumOf { it.size }
    }

    fun isAudio(f: File) = f.extension.lowercase(Locale.ROOT) in EXTS

    /** Every audio file on the phone, newest first. Outside the main thread. */
    fun scan(ctx: Context): Result {
        val out = LinkedHashMap<String, Clip>()
        val trash = Engine.trashRoot.absolutePath
        val proj = arrayListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM,
        )
        val hasRecording = Build.VERSION.SDK_INT >= 31
        if (hasRecording) proj.add(MediaStore.Audio.Media.IS_RECORDING)
        try {
            ctx.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj.toTypedArray(), null, null,
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(1) ?: continue
                    if (path.startsWith(trash)) continue
                    val flags = Flags(
                        music = c.getInt(6) != 0,
                        ringtone = c.getInt(7) != 0 || c.getInt(8) != 0 || c.getInt(9) != 0,
                        recording = hasRecording && c.getInt(10) != 0,
                    )
                    out[path] = clip(c.getLong(0), path, c.getLong(2), c.getLong(3), c.getLong(4) * 1000, c.getString(5) ?: "", flags)
                }
            }
        } catch (_: Exception) {
            // No audio permission: the folder walk below still finds call recordings (All files access).
        }
        // Call recorders often save where MediaStore does not index (for example behind .nomedia).
        for (dir in callDirs()) {
            dir.walkTopDown().maxDepth(4).filter { it.isFile && isAudio(it) && it.absolutePath !in out }.forEach { f ->
                if (!f.absolutePath.startsWith(trash)) {
                    out[f.absolutePath] = clip(-1, f.absolutePath, f.length(), durationOf(f), f.lastModified(), "", Flags(), forceCall = true)
                }
            }
        }
        return Result(out.values.sortedByDescending { it.at })
    }

    private class Flags(val music: Boolean = false, val ringtone: Boolean = false, val recording: Boolean = false)

    /** Folders where Android phones (OPPO / Realme / OnePlus, Xiaomi, Samsung, Vivo, Google) keep call recordings. */
    fun callDirs(): List<File> {
        val s = Environment.getExternalStorageDirectory()
        return listOf(
            "Music/Recordings/Call Recordings", "Recordings/Call Recordings", "Recordings/Call", "Record/Call",
            "Record/PhoneRecord", "Sounds/CallRecord", "Call", "CallRecordings", "Call Recordings",
            "MIUI/sound_recorder/call_rec", "Recordings/CallRecordings", "PhoneRecord", "Music/CallRecord",
        ).map { File(s, it) }.filter { it.isDirectory }
    }

    private fun clip(
        id: Long, path: String, size: Long, duration: Long, modified: Long, mime: String, f: Flags, forceCall: Boolean = false,
    ): Clip {
        val kind = if (forceCall) "call_recording" else kindOf(path, f)
        if (kind != "call_recording") return Clip(id, path, size, duration, modified, mime, kind)
        val call = parseCall(File(path).nameWithoutExtension)
        // A recording already moved into Call Recordings/<Name>/ keeps that name even if the file name has none.
        val contact = call.contact ?: if (call.number == null) nameFolderOf(File(path)) else null
        return Clip(id, path, size, duration, modified, mime, kind, call.number, contact, call.at, call.direction)
    }

    /** The kind from folder, file name and MediaStore flags. */
    private fun kindOf(path: String, f: Flags): String {
        val p = path.lowercase(Locale.ROOT)
        val name = File(p).name
        val callWords = listOf("call recording", "callrecord", "call_rec", "call rec", "/call/", "phonerecord", "/record/call", "call-rec")
        return when {
            callWords.any { p.contains(it) } || name.startsWith("call_") || name.startsWith("call ") -> "call_recording"
            p.contains("whatsapp voice notes") || p.contains("/voice notes/") -> "whatsapp_voice"
            p.contains("whatsapp audio") || (p.contains("whatsapp") && p.contains("audio")) -> "whatsapp_audio"
            f.ringtone || listOf("/ringtones/", "/notifications/", "/alarms/").any { p.contains(it) } -> "ringtone"
            f.recording || listOf("/recordings/", "sound_recorder", "soundrecorder", "voice recorder", "/recorder/", "voice_recorder").any { p.contains(it) } -> "voice_recording"
            f.music -> "music"
            else -> "other_audio"
        }
    }

    private class Call(val number: String?, val contact: String?, val at: Long, val direction: String?)

    /**
     * Reads a call-recording file name, for example "Rahul 2026-12-15 10-30-45",
     * "+919876543210_20261215103045", "Call recording Mom_261215_103045" or "call_9876543210_1734259845000".
     */
    private fun parseCall(stem: String): Call {
        var rest = stem
        var at = 0L

        // yyyy-MM-dd HH-mm-ss (any separators or none)
        Regex("""(20\d{2})[-_. ]?(\d{2})[-_. ]?(\d{2})[-_. T]?(\d{2})[-_.: ]?(\d{2})[-_.: ]?(\d{2})""").find(rest)?.let { m ->
            at = time(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt())
            if (at > 0) rest = rest.removeRange(m.range)
        }
        // yyMMdd_HHmmss
        if (at == 0L) Regex("""(?<!\d)(\d{2})(\d{2})(\d{2})[-_ ](\d{2})(\d{2})(\d{2})(?!\d)""").find(rest)?.let { m ->
            at = time(2000 + m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt())
            if (at > 0) rest = rest.removeRange(m.range)
        }
        // 13-digit millisecond timestamp
        if (at == 0L) Regex("""(?<!\d)(1[5-9]\d{11})(?!\d)""").find(rest)?.let { m ->
            at = m.groupValues[1].toLong()
            rest = rest.removeRange(m.range)
        }

        val number = Regex("""\+?\d[\d -]{6,16}\d""").find(rest)?.value?.replace(" ", "")?.replace("-", "")
        if (number != null) rest = rest.replace(Regex("""\+?\d[\d -]{6,16}\d"""), " ")

        val low = stem.lowercase(Locale.ROOT)
        val direction = when {
            low.contains("incoming") || low.contains("_in_") || low.contains("(in)") -> "Incoming"
            low.contains("outgoing") || low.contains("_out_") || low.contains("(out)") -> "Outgoing"
            else -> null
        }
        val contact = rest
            .replace(Regex("""(?i)call[ _-]?recording|callrecord|call_rec|incoming|outgoing|\b(in|out)\b|^call"""), " ")
            .replace(Regex("""[_@()\[\]]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '.', ',')
            .takeIf { it.length >= 2 && it.any { ch -> ch.isLetter() } }
        return Call(number, contact, at, direction)
    }

    private fun time(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long {
        if (mo !in 1..12 || d !in 1..31 || h > 23 || mi > 59 || s > 59) return 0L
        return Calendar.getInstance().apply { set(y, mo - 1, d, h, mi, s); set(Calendar.MILLISECOND, 0) }.timeInMillis
    }

    private fun durationOf(f: File): Long = try {
        MediaMetadataRetriever().run {
            try {
                setDataSource(f.absolutePath)
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                release()
            }
        }
    } catch (_: Exception) {
        0L
    }

    /** A content:// uri to play the clip in another app, or null when it is not in MediaStore. */
    fun uri(c: Clip): Uri? = if (c.id >= 0) ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.id) else null

    fun duration(ms: Long): String {
        if (ms <= 0) return "--:--"
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
        else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    // ----------------------------------------------------- name folders

    /** The person's folder name when the file sits in <call recording folder>/<Name>/, else null. */
    private fun nameFolderOf(f: File): String? {
        val parent = f.parentFile ?: return null
        val root = parent.parentFile ?: return null
        return if (callDirs().any { it.absolutePath == root.absolutePath }) parent.name else null
    }

    /** The call recording folder a clip belongs to (its own folder, or the one above a name folder). */
    private fun rootOf(f: File): File {
        val parent = f.parentFile ?: return f
        val roots = callDirs().map { it.absolutePath }
        if (parent.absolutePath in roots) return parent
        val up = parent.parentFile
        if (up != null && up.absolutePath in roots) return up
        return parent
    }

    /** A folder name Android accepts: no / \ : * ? " < > |, at most 60 characters. */
    fun folderName(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").replace(Regex("""\s+"""), " ").trim(' ', '.').take(60).ifEmpty { "Unknown caller" }

    private fun free(f: File): File {
        if (!f.exists()) return f
        var i = 2
        while (true) {
            val n = File(f.parentFile, "${f.nameWithoutExtension} ($i)${if (f.extension.isEmpty()) "" else "." + f.extension}")
            if (!n.exists()) return n
            i++
        }
    }

    private fun move(f: File, to: File): Boolean {
        if (f.renameTo(to)) return true
        return try {
            f.copyTo(to)
            if (to.length() == f.length() && f.delete()) true else { to.delete(); false }
        } catch (_: Exception) { false }
    }

    /**
     * Moves each person's call recordings into <call recording folder>/<Name>/ on the phone.
     * "Unknown caller" recordings stay where they are. putBack() undoes it.
     */
    fun moveIntoNameFolders(ctx: Context, groups: Map<String, List<Clip>>): String {
        var moved = 0
        var failed = 0
        val paths = ArrayList<String>()
        val made = HashSet<String>()
        for ((name, clips) in groups) {
            if (name == "Unknown caller") continue
            val dirName = folderName(name)
            for (c in clips) {
                val f = File(c.path)
                if (!f.isFile) { failed++; continue }
                val dir = File(rootOf(f), dirName)
                if (f.parentFile?.absolutePath == dir.absolutePath) continue
                if (!dir.isDirectory && !dir.mkdirs()) { failed++; continue }
                made.add(dir.name)
                val to = free(File(dir, f.name))
                if (move(f, to)) { moved++; paths.add(f.absolutePath); paths.add(to.absolutePath) } else failed++
            }
        }
        if (paths.isNotEmpty()) android.media.MediaScannerConnection.scanFile(ctx, paths.toTypedArray(), null, null)
        return "CALL FOLDERS: moved $moved recordings into ${made.size} name folders, failed=$failed"
    }

    /** Puts recordings from <call recording folder>/<Name>/ back into the call recording folder itself. */
    fun putBack(ctx: Context, clips: List<Clip>): String {
        var back = 0
        var failed = 0
        val paths = ArrayList<String>()
        val dirs = HashSet<File>()
        val roots = callDirs().map { it.absolutePath }
        for (c in clips) {
            val f = File(c.path)
            val parent = f.parentFile ?: continue
            val root = parent.parentFile ?: continue
            if (root.absolutePath !in roots || !f.isFile) continue
            val to = free(File(root, f.name))
            if (move(f, to)) { back++; dirs.add(parent); paths.add(f.absolutePath); paths.add(to.absolutePath) } else failed++
        }
        for (d in dirs) if (d.listFiles()?.isEmpty() == true) d.delete()
        if (paths.isNotEmpty()) android.media.MediaScannerConnection.scanFile(ctx, paths.toTypedArray(), null, null)
        return "CALL FOLDERS: put $back recordings back, failed=$failed"
    }

    // ------------------------------------------------------------ remove

    /** Moves the clips to SiftTrash/<day> (restorable from the Trash tab for 7 days). */
    fun moveToTrash(ctx: Context, clips: List<Clip>): String {
        val r = Engine.moveAudio(ctx, clips.map { File(it.path) to it.kind })
        ServerSync.report(ctx, "trash", r.moved, r.bytes, r.failed, what = if (clips.all { it.kind == "call_recording" }) "Call recordings" else "Audio")
        return "AUDIO: moved ${r.moved} files to SiftTrash (restorable for 7 days), failed=${r.failed}"
    }

    /** Deletes the clips for good. */
    fun deleteForever(ctx: Context, clips: List<Clip>): String {
        var deleted = 0
        var bytes = 0L
        val gone = ArrayList<String>()
        for (c in clips) {
            val f = File(c.path)
            val len = f.length()
            if (f.isFile && f.delete()) { deleted++; bytes += len; gone.add(c.path) }
        }
        if (gone.isNotEmpty()) android.media.MediaScannerConnection.scanFile(ctx, gone.toTypedArray(), null, null)
        ServerSync.report(ctx, "delete_forever", deleted, bytes, clips.size - deleted)
        return "AUDIO: $deleted files deleted for good (${bytes / 1_048_576} MB freed), failed=${clips.size - deleted}"
    }
}
