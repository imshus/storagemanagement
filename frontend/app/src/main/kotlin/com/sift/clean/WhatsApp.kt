package com.sift.clean

import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.io.File
import java.util.Locale

/**
 * Who sent each WhatsApp file. WhatsApp keeps no sender inside its media files. Names come from
 * WhatsApp's own encrypted backup when the user gives its key (see WaBackup), from an exported
 * chat, or from WhatsApp's notifications: Sift reads those ("Rahul: 📷 Photo", "Family: Mom: 📄 bill.pdf") and links each new file in the
 * WhatsApp folders to the chat (person or group) and sender whose notification came at the
 * same time for the same kind of file (documents also by file name).
 *
 * Only the chat name, sender, kind of media and document name are kept, on the phone; message
 * text is never stored and nothing here goes to the server. Works for files received after
 * Notification access is turned on; chats you have open, or have muted without notifications,
 * post no notification and stay "not known".
 */
object WhatsApp {

    val PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

    /** Media kinds, with names. */
    val KINDS: Map<String, String> = linkedMapOf(
        "image" to "Photo", "video" to "Video", "voice" to "Voice note", "audio" to "Audio",
        "document" to "Document", "sticker" to "Sticker",
    )

    /** How far apart a notification and its file may be. */
    private const val WINDOW_MS = 5 * 60_000L

    class Event(val at: Long, val chat: String, val isGroup: Boolean, val sender: String, val kind: String, val doc: String, val count: Int)

    class WaFile(val path: String, val size: Long, val modified: Long, val kind: String, val sent: Boolean,
                 val chat: String?, val isGroup: Boolean, val sender: String?) {
        val file: File get() = File(path)
        val name: String get() = file.name
        val known: Boolean get() = chat != null
    }

    /** This APK has the notification reader ("usb" build); the "share" build does not. */
    val hasReader: Boolean get() = BuildConfig.WA_READER

    fun accessOn(ctx: Context): Boolean {
        if (!hasReader) return false
        val list = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        return list.split(':').any { it.startsWith(ctx.packageName + "/") }
    }

    // ------------------------------------------------------- notifications

    /** Reads one WhatsApp notification and keeps its media messages. */
    fun record(ctx: Context, sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val x = n.extras ?: return
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val conv = x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val groupFlag = Build.VERSION.SDK_INT >= 28 && x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        val store = LabelStore.get(ctx)
        @Suppress("DEPRECATION")
        val messages = x.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!messages.isNullOrEmpty()) {
            for (m in messages) {
                val b = m as? Bundle ?: continue
                val text = b.getCharSequence("text")?.toString() ?: continue
                save(store, b.getLong("time", sbn.postTime), WaTitle.who(title, conv, groupFlag, senderOf(b)), text)
            }
            return
        }
        // Older layout: "Group: Sender" in the title, or "Sender: 📷 Photo" in the text.
        val text = x.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
        val inText = Regex("^[^:📷🎥🎤🎵📄]{1,40}: ").containsMatchIn(text) && kindOf(text.substringAfter(": ")) != null
        if (inText) {
            val chat = WaTitle.clean(conv ?: title)
            save(store, sbn.postTime, WaTitle.Who(chat, true, WaTitle.person(text.substringBefore(": "))), text.substringAfter(": "))
        } else {
            save(store, sbn.postTime, WaTitle.who(title, conv, groupFlag, null), text)
        }
    }

    private fun senderOf(b: Bundle): String? {
        if (Build.VERSION.SDK_INT >= 28) {
            @Suppress("DEPRECATION")
            (b.getParcelable<Person>("sender_person"))?.name?.toString()?.let { return it }
        }
        return b.getCharSequence("sender")?.toString()
    }

    private fun save(store: LabelStore, at: Long, who: WaTitle.Who, text: String) {
        val kind = kindOf(text) ?: return // not a file: nothing is kept
        val doc = if (kind == "document") text.removePrefix("📄").trim().substringBefore(" • ").substringBefore(" (").trim() else ""
        val count = Regex("""(\d+) (photos|videos|files|documents|voice messages)""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        store.addWaEvent(Event(at, who.chat.take(100), who.isGroup, who.sender.take(100), kind, doc.take(200), count.coerceIn(1, 100)))
    }

    /** The kind of file a message is about, from WhatsApp's emoji (same in every language), else null. */
    fun kindOf(text: String): String? {
        val t = text.trimStart()
        return when {
            t.startsWith("📷") -> "image"
            t.startsWith("🎥") || t.startsWith("👾") -> "video"
            t.startsWith("🎤") -> "voice"
            t.startsWith("🎵") -> "audio"
            t.startsWith("📄") -> "document"
            t.startsWith("Sticker") || t.startsWith("💟") -> "sticker"
            t.startsWith("GIF") -> "video"
            else -> null
        }
    }

    // ------------------------------------------------------------- files

    private fun mediaRoots(): List<File> {
        val s = Environment.getExternalStorageDirectory()
        return listOf(
            "Android/media/com.whatsapp/WhatsApp/Media", "WhatsApp/Media",
            "Android/media/com.whatsapp.w4b/WhatsApp Business/Media", "WhatsApp Business/Media",
        ).map { File(s, it) }.filter { it.isDirectory }
    }

    private fun kindOfFolder(name: String): String? {
        val n = name.lowercase(Locale.ROOT)
        return when {
            n.endsWith("images") -> "image"
            n.endsWith("video") || n.endsWith("animated gifs") -> "video"
            n.endsWith("voice notes") -> "voice"
            n.endsWith("audio") -> "audio"
            n.endsWith("documents") -> "document"
            n.endsWith("stickers") -> "sticker"
            else -> null
        }
    }

    /**
     * Every WhatsApp file, with the chat and sender for the ones matched to a notification.
     * Links new files first (outside the main thread).
     */
    /** Every file in the WhatsApp media folders: file, kind, sent by you. */
    internal fun allMedia(): List<Triple<File, String, Boolean>> {
        val raw = ArrayList<Triple<File, String, Boolean>>()
        for (root in mediaRoots()) {
            for (dir in root.listFiles() ?: emptyArray()) {
                val kind = kindOfFolder(dir.name) ?: continue
                dir.walkTopDown().maxDepth(3).filter { it.isFile && !it.name.startsWith(".") && it.name != "nomedia" }.forEach { f ->
                    val sent = f.parentFile?.name.equals("Sent", ignoreCase = true) || f.path.contains("/Sent/")
                    raw.add(Triple(f, kind, sent))
                }
            }
        }
        return raw
    }

    fun files(ctx: Context): List<WaFile> {
        val store = LabelStore.get(ctx)
        val known = store.waFiles()
        val raw = allMedia()
        match(store, raw.filter { !it.third && it.first.path !in known }, known)
        val links = store.waFiles()
        val names = WaContacts.names(ctx) // numbers become the names saved on the phone
        fun named(s: String) = WaTitle.clean(s).let { names?.of(it) ?: it }
        return raw.map { (f, kind, sent) ->
            val l = links[f.path]
            WaFile(f.path, f.length(), f.lastModified(), kind, sent, l?.chat?.let { if (l.isGroup) WaTitle.clean(it) else named(it) }, l?.isGroup ?: false, l?.sender?.let { named(it) })
        }.sortedByDescending { it.modified }
    }

    /** Links files to notifications: same kind, closest time within 5 minutes; documents by name first. */
    private fun match(store: LabelStore, files: List<Triple<File, String, Boolean>>, known: Map<String, WaFile>) {
        if (files.isEmpty()) return
        val events = store.waEvents(System.currentTimeMillis() - 30L * 24 * 3600 * 1000)
        if (events.isEmpty()) return
        val since = events.minOf { it.at } - WINDOW_MS
        // How many files each notification can still take (an album notification can stand for several).
        val left = HashMap<Event, Int>()
        events.forEach { left[it] = it.count }
        // Notifications already used by files linked on an earlier run.
        for (w in known.values) {
            events.firstOrNull { it.chat == w.chat && it.kind == w.kind && kotlin.math.abs(it.at - w.modified) <= WINDOW_MS && (left[it] ?: 0) > 0 }
                ?.let { left[it] = (left[it] ?: 1) - 1 }
        }
        for ((f, kind, _) in files.sortedBy { it.first.lastModified() }) {
            val t = f.lastModified()
            if (t < since) continue
            val base = f.nameWithoutExtension.replace(Regex("""\s*\(\d+\)$"""), "").lowercase(Locale.ROOT)
            val near = events.filter { it.kind == kind && (left[it] ?: 0) > 0 && kotlin.math.abs(it.at - t) <= WINDOW_MS }
            val byName = if (kind == "document") near.firstOrNull { it.doc.isNotEmpty() && it.doc.substringBeforeLast('.').lowercase(Locale.ROOT) == base } else null
            val e = byName ?: near.minByOrNull { kotlin.math.abs(it.at - t) } ?: continue
            left[e] = (left[e] ?: 1) - 1
            store.putWaFile(f.path, kind, t, e.chat, e.isGroup, e.sender)
        }
        store.pruneWaEvents(System.currentTimeMillis() - 30L * 24 * 3600 * 1000)
    }

    // ------------------------------------------------------- chat import

    class ImportResult(
        val chat: String,
        val isGroup: Boolean,
        /** Files on the phone that now have a sender. */
        val named: Int,
        /** Files named in the chat that are no longer on the phone. */
        val missing: Int,
        val bySender: Map<String, Int>,
        val omitted: Int,
        val lines: Int,
    )

    /**
     * Uses an exported chat ("WhatsApp Chat with X.txt") to write the chat and sender on every
     * WhatsApp file it mentions. Only file name, chat and sender are kept; message text is dropped.
     */
    fun importChat(ctx: Context, text: String, fileName: String?): ImportResult {
        val p = ChatParse.parse(text)
        val byName = allMedia().groupBy { it.first.name.lowercase(Locale.ROOT) }
        // Me: whoever sent the files that are in WhatsApp's Sent folders.
        val me = HashSet<String>()
        for (m in p.media) if (byName[m.file.lowercase(Locale.ROOT)]?.any { it.third } == true) me.add(m.sender)
        var chat = ChatParse.chatName(fileName)
        if (me.isEmpty() && chat != null && chat in p.senders && p.senders.size == 2) me.addAll(p.senders - chat)
        val others = p.senders - me
        val isGroup = !(others.size <= 1 && (chat == null || others.isEmpty() || chat in others))
        if (chat == null) chat = if (!isGroup && others.size == 1) others.first() else "Imported chat"

        val store = LabelStore.get(ctx)
        var named = 0
        var missing = 0
        val bySender = LinkedHashMap<String, Int>()
        val done = HashSet<String>()
        for (m in p.media) {
            val mine = m.sender in me
            val hits = byName[m.file.lowercase(Locale.ROOT)]
            if (hits.isNullOrEmpty()) { if (done.add("?" + m.file)) missing++; continue }
            val hit = hits.firstOrNull { it.third == mine } ?: hits.first()
            if (!done.add(hit.first.path)) continue
            val sender = if (mine || hit.third) "You" else m.sender
            store.putWaFile(hit.first.path, hit.second, hit.first.lastModified(), chat, isGroup, sender)
            named++
            bySender[sender] = (bySender[sender] ?: 0) + 1
        }
        return ImportResult(chat, isGroup, named, missing, bySender, p.omitted, p.lines)
    }

    // ------------------------------------------------- auto delete per chat

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)

    private fun savedAuto(ctx: Context): Set<String> = prefs(ctx).getStringSet("auto_chats", null)?.toSet() ?: emptySet()

    private fun nameNow(ctx: Context): (String) -> String = WaContacts.names(ctx).let { n -> { s -> n?.of(s) ?: s } }

    /** Chats switched on for auto delete (WaAuto keys). Kept on the phone only. Outside the main thread. */
    fun autoOn(ctx: Context): Set<String> = savedAuto(ctx).let { if (it.isEmpty()) it else WaAuto.resolve(it, nameNow(ctx)) }

    @Synchronized
    fun setAuto(ctx: Context, key: String, on: Boolean) {
        prefs(ctx).edit().putStringSet("auto_chats", WaAuto.change(savedAuto(ctx), key, on, nameNow(ctx))).apply()
    }

    /** What the automatic clean would do with the files of the chats in [on]. */
    class AutoPlan(val go: List<WaFile>, val counts: Map<WaAuto.Verdict, Int>)

    fun autoPlan(ctx: Context, files: List<WaFile>, on: Set<String>, catalog: List<Engine.Pick>? = null, docItems: List<Docs.Item>? = null): AutoPlan {
        val mine = files.filter { w -> w.chat != null && WaAuto.canSwitch(w.chat) && WaAuto.key(w.chat, w.isGroup) in on }
        if (mine.isEmpty()) return AutoPlan(emptyList(), emptyMap())
        val photos = if (mine.any { it.kind == "image" }) (catalog ?: Engine.catalog(ctx).second).associateBy { it.path } else emptyMap()
        val docs = if (mine.any { it.kind == "document" }) (docItems ?: Docs.items(ctx, Docs.scan(ctx))).associateBy { it.doc.path } else emptyMap()
        val kept = Rules.keptFiles(ctx)
        val now = System.currentTimeMillis()
        val go = ArrayList<WaFile>()
        val counts = HashMap<WaAuto.Verdict, Int>()
        for (w in mine) {
            val photo = photos[w.path]
            val read = when (w.kind) {
                "image" -> when {
                    photo == null || !photo.labeled -> WaAuto.Read.NOT_YET
                    listOf("id_card", "document").any { (photo.scores[it] ?: 0.0) >= Rules.PROTECT_AT } -> WaAuto.Read.IMPORTANT
                    else -> WaAuto.Read.FINE
                }
                "document" -> docs[w.path]?.label.let { if (it == null) WaAuto.Read.NOT_YET else if (it.important) WaAuto.Read.IMPORTANT else WaAuto.Read.FINE }
                else -> WaAuto.Read.NOT_NEEDED
            }
            val v = WaAuto.verdict(w.sent || w.sender == "You", now - w.modified, Rules.FILE_MIN_AGE_MS, w.path in kept || photo?.kept == true, read)
            counts[v] = (counts[v] ?: 0) + 1
            if (v == WaAuto.Verdict.GO) go.add(w)
        }
        return AutoPlan(go, counts)
    }

    // ------------------------------------------------------------ remove

    fun moveToTrash(ctx: Context, files: List<WaFile>): String {
        val r = Engine.moveOther(ctx, files.map { it.file to "whatsapp_${it.kind}" })
        ServerSync.report(ctx, "trash", r.moved, r.bytes, r.failed, what = "WhatsApp files")
        return "WHATSAPP: moved ${r.moved} files to SiftTrash (restorable for 7 days), failed=${r.failed}"
    }

    fun deleteForever(ctx: Context, files: List<WaFile>): String {
        var deleted = 0
        var bytes = 0L
        val gone = ArrayList<String>()
        for (w in files) {
            val len = w.file.length()
            if (w.file.isFile && w.file.delete()) { deleted++; bytes += len; gone.add(w.path) }
        }
        if (gone.isNotEmpty()) android.media.MediaScannerConnection.scanFile(ctx, gone.toTypedArray(), null, null)
        ServerSync.report(ctx, "delete_forever", deleted, bytes, files.size - deleted)
        return "WHATSAPP: $deleted files deleted for good (${Ui.size(bytes)} freed), failed=${files.size - deleted}"
    }
}

/** Receives notifications once the user turns on Notification access for Sift; keeps only WhatsApp's. */
class WaListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName !in WhatsApp.PACKAGES) return
        try {
            WhatsApp.record(this, sbn)
        } catch (e: Exception) {
            CleanLog.add("WHATSAPP: could not read a notification (${e.javaClass.simpleName})")
        }
    }

    override fun onListenerConnected() {
        CleanLog.add("WHATSAPP: notification reader connected")
    }
}
