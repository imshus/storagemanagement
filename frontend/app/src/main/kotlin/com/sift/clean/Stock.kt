package com.sift.clean

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File

/**
 * What fills the phone: the numbers and file lists behind the storage cards, the auto rules and
 * "Review next cleanup". Read on the phone only; nothing here goes to the server.
 */
object Stock {
    const val PHOTOS = AutoRules.PHOTOS
    const val VIDEOS = AutoRules.VIDEOS
    const val CALLS = AutoRules.CALLS
    const val DOCS = AutoRules.DOCS
    const val OTHER = "other"
    const val TRASH = "trash"
    const val FREE = "free"
    const val WA_AUDIO = AutoRules.WA_AUDIO
    const val WA_STICKERS = AutoRules.WA_STICKERS

    val PHONE_KEYS = listOf(PHOTOS, VIDEOS, CALLS, DOCS, OTHER, TRASH, FREE)
    val WA_KEYS = listOf(AutoRules.WA_PHOTOS, AutoRules.WA_VIDEOS, AutoRules.WA_VOICE, WA_AUDIO, AutoRules.WA_DOCS, WA_STICKERS)

    val NAMES = mapOf(
        PHOTOS to "Photos", VIDEOS to "Videos", CALLS to "Calls", DOCS to "Docs", OTHER to "Apps", TRASH to "Trash", FREE to "Free",
        AutoRules.WA_PHOTOS to "Photos", AutoRules.WA_VIDEOS to "Videos", AutoRules.WA_VOICE to "Voice notes",
        WA_AUDIO to "Audio", AutoRules.WA_DOCS to "Documents", WA_STICKERS to "Stickers", FileGroups.INSTALLERS to "Installer files",
    )

    /** WhatsApp's own names for its kinds of files. */
    private val WA_KIND = mapOf(
        "image" to AutoRules.WA_PHOTOS, "video" to AutoRules.WA_VIDEOS, "voice" to AutoRules.WA_VOICE,
        "audio" to WA_AUDIO, "document" to AutoRules.WA_DOCS, "sticker" to WA_STICKERS,
    )

    /** The part of the storage a WhatsApp file belongs to ("image" to WhatsApp photos). */
    fun waKey(kind: String): String = WA_KIND[kind] ?: WA_STICKERS

    fun color(key: String): Int = when (key) {
        PHOTOS, AutoRules.WA_PHOTOS -> Ui.PHOTOS
        VIDEOS, AutoRules.WA_VIDEOS -> Ui.VIDEOS
        CALLS, WA_AUDIO -> Ui.AUDIO
        DOCS, AutoRules.WA_VOICE -> Ui.DOCS
        AutoRules.WA_DOCS -> Ui.SKY
        TRASH -> Ui.TRASH
        FREE -> Ui.FREE
        else -> Ui.OTHER
    }

    fun icon(key: String): Int = when (key) {
        PHOTOS, AutoRules.WA_PHOTOS -> R.drawable.ic_photo
        VIDEOS, AutoRules.WA_VIDEOS -> R.drawable.ic_video
        CALLS, WA_AUDIO, AutoRules.WA_VOICE -> R.drawable.ic_audio
        DOCS, AutoRules.WA_DOCS -> R.drawable.ic_doc
        WA_STICKERS -> R.drawable.ic_smile
        TRASH -> R.drawable.ic_trash
        else -> R.drawable.ic_apps
    }

    /** One file. [kind] is what the trash list says about it; [seen] is when it came to this phone. */
    class Item(
        val path: String, val size: Long, val modified: Long, val kind: String,
        val seen: Long = modified, val id: Long = -1, val hash: String = "", val who: String? = null,
        val camera: Boolean = false, val byMe: Boolean = false, val kept: Boolean = false,
        val read: WaAuto.Read = WaAuto.Read.NOT_NEEDED,
        /** What the AI says it is; empty until it has read the file. */
        val tag: String = "",
        /** "g:Family" or "p:Rahul", when known. */
        val chat: String? = null,
        /** Set for a file that is not on the phone but in the cloud. */
        val cloud: CloudStored? = null,
    ) {
        /** On the memory card: shown, but not counted as phone storage and never moved (the trash is on the phone). */
        val card: Boolean = FileGroups.onCard(path)
        val file: File get() = File(path)
        val name: String get() = path.substringAfterLast('/')
        /** Cannot be deleted from the phone: on the memory card, or not here at all. Camera files can, but only one by one or ticked: never by a rule or with a whole category. */
        val stays: Boolean get() = card || cloud != null
        /** The same file, on the phone again. Brought back on purpose, so the automatic clean leaves it alone. */
        fun here() = Item(path, size, modified, kind, seen, id, hash, who, camera, byMe, kept = true, read = read, tag = tag, chat = chat)
    }

    /** A file the next clean moves, and under which name it is listed. */
    class Planned(val item: Item, val label: String, val color: Int)

    class Snapshot(
        /** Bytes per part. */
        val sizes: Map<String, Long>,
        val total: Long,
        /** Files per part, newest first. */
        val files: Map<String, List<Item>>,
        val galleryTotal: Int = 0,
        val catalog: List<Engine.Pick> = emptyList(),
        val clips: List<Audio.Clip> = emptyList(),
        val docs: List<Docs.Item> = emptyList(),
        val wa: List<WhatsApp.WaFile> = emptyList(),
        /** Parts the phone did not give an answer for ("photos"): their numbers are missing, not zero. */
        val failed: Set<String> = emptySet(),
    ) {
        fun size(key: String) = sizes[key] ?: 0L
        val used: Long get() = total - size(FREE)
        val waTotal: Long get() = WA_KEYS.sumOf { size(it) }
        val labeled: Int get() = catalog.count { it.labeled }
        /** Photos the AI has still to read. */
        val unread: List<Engine.Pick> get() = catalog.filter { !it.labeled && it.group != Engine.UNREADABLE }
        /** Bytes of a part on the memory card; they are not in [size]. */
        fun onCard(key: String): Long = files[key].orEmpty().filter { it.card }.sumOf { it.size }

        /** The same picture without files that were just moved, so lists and sizes are right before the next reading. What did not go to the Trash ([trashed]) is free now. */
        fun without(gone: Set<String>, trashed: Long): Snapshot {
            val left = files.mapValues { (_, l) -> l.filter { it.path !in gone } }
            val s = HashMap(sizes)
            var out = 0L
            for ((k, l) in files) { val x = l.filter { it.path in gone && !it.card }.sumOf { it.size }; s[k] = maxOf(0L, size(k) - x); out += x }
            s[TRASH] = maxOf(0L, size(TRASH) + trashed)
            s[FREE] = (size(FREE) + maxOf(0L, out - maxOf(0L, trashed))).coerceAtMost(total)
            others(s)
            return Snapshot(s, total, left, galleryTotal, catalog.filter { it.path !in gone }, clips.filter { it.path !in gone }, docs.filter { it.doc.path !in gone }, wa.filter { it.path !in gone }, failed)
        }

        /** The same picture with another free space: something outside these files has changed. */
        fun free(now: Long): Snapshot = Snapshot(HashMap(sizes).also { it[FREE] = now.coerceIn(0L, total); others(it) }, total, files, galleryTotal, catalog, clips, docs, wa, failed)

        /** Whatever is in none of the parts belongs to the apps. */
        private fun others(s: HashMap<String, Long>) { s[OTHER] = maxOf(0L, total - s.filterKeys { it in PHONE_KEYS && it != OTHER }.values.sum()) }

        /** The same picture with files that have just come back from the cloud. */
        fun with(back: CloudAway): Snapshot {
            if (back.files.isEmpty()) return this
            val all = HashMap(files)
            val s = HashMap(sizes)
            for ((k, l) in back.files) {
                val have = all[k].orEmpty()
                val new = Cloud.plus(have, l) { it.path }
                if (new.size == have.size) continue
                all[k] = new.sortedByDescending { it.modified }
                val x = new.drop(have.size).filter { !it.card }.sumOf { it.size }
                s[k] = size(k) + x
                s[FREE] = maxOf(0L, (s[FREE] ?: 0L) - x)
            }
            others(s)
            return Snapshot(
                s, total, all, galleryTotal, Cloud.plus(catalog, back.photos) { it.path }, Cloud.plus(clips, back.clips) { it.path }.sortedByDescending { it.at },
                Cloud.plus(docs, back.docs) { it.doc.path }, Cloud.plus(wa, back.wa) { it.path }, failed,
            )
        }
    }

    /** Pictures and videos: shown as a grid. */
    val PICTURES = setOf(PHOTOS, VIDEOS, AutoRules.WA_PHOTOS, AutoRules.WA_VIDEOS, WA_STICKERS)

    // --------------------------------------------------------------- reading

    private val WA_FOLDER = Regex("/WhatsApp( Business)?/Media/", RegexOption.IGNORE_CASE)
    fun inWhatsApp(path: String) = WA_FOLDER.containsMatchIn(path)

    /** What is free now. */
    fun free(ctx: Context): Long = space(ctx).second

    /** Total and free space as the phone's Settings show them. */
    private fun space(ctx: Context): Pair<Long, Long> = try {
        val m = ctx.getSystemService(StorageStatsManager::class.java)
        m.getTotalBytes(StorageManager.UUID_DEFAULT) to m.getFreeBytes(StorageManager.UUID_DEFAULT)
    } catch (_: Exception) {
        StatFs(Environment.getDataDirectory().path).let { it.totalBytes to it.availableBytes }
    }

    fun photoRead(p: Engine.Pick?): WaAuto.Read = when {
        p == null || !p.labeled -> WaAuto.Read.NOT_YET
        Rules.PROTECTED.any { (p.scores[it] ?: 0.0) >= Rules.PROTECT_AT } -> WaAuto.Read.IMPORTANT
        else -> WaAuto.Read.FINE
    }

    fun docRead(l: Docs.Label?): WaAuto.Read =
        if (l == null) WaAuto.Read.NOT_YET else if (l.important) WaAuto.Read.IMPORTANT else WaAuto.Read.FINE

    fun ofClip(c: Audio.Clip, kept: Set<String> = emptySet(), cloud: CloudStored? = null) =
        Item(c.path, c.size, c.at, c.kind, seen = maxOf(c.modified, c.at), id = c.id, who = c.title, kept = c.path in kept, cloud = cloud)

    fun ofDoc(d: Docs.Item, kept: Set<String> = emptySet(), cloud: CloudStored? = null) =
        Item(d.doc.path, d.doc.size, d.doc.modified, d.kind, seen = maxOf(d.doc.modified, d.doc.added), id = d.doc.id, kept = d.doc.path in kept, read = docRead(d.label), tag = d.label?.kind ?: "", cloud = cloud)

    fun ofPhoto(p: Engine.Pick, cloud: CloudStored? = null) =
        Item(p.path, p.size, p.modified, p.tag.ifEmpty { "photo" }, id = p.id, hash = p.hash, camera = p.isCamera, kept = p.kept, read = photoRead(p), tag = p.tag, cloud = cloud)

    /** A WhatsApp file with what the AI says about the photo or the document in it. */
    fun ofWa(w: WhatsApp.WaFile, p: Engine.Pick?, d: Docs.Item?, kept: Set<String> = emptySet(), cloud: CloudStored? = null) = Item(
        w.path, w.size, w.modified, "whatsapp_${w.kind}", id = p?.id ?: -1, hash = p?.hash ?: "",
        who = if (w.sent || w.sender == "You") "Sent by you" + (w.chat?.let { " to $it" } ?: "") else if (w.isGroup && w.sender != null) "${w.chat}: ${w.sender}" else w.chat,
        byMe = w.sent || w.sender == "You", kept = p?.kept == true || w.path in kept,
        tag = when (w.kind) { "image" -> p?.tag?.ifEmpty { null }; "document" -> d?.label?.kind; else -> null } ?: FileGroups.untagged(w.kind, w.path, Docs.isDoc(w.file)),
        chat = w.chat?.let { WaAuto.key(it, w.isGroup) },
        read = when (w.kind) { "image" -> photoRead(p); "document" -> docRead(d?.label); else -> WaAuto.Read.NOT_NEEDED },
        cloud = cloud,
    )

    /** Reads everything. Takes a few seconds on a full phone: never on the main thread. */
    fun load(ctx: Context): Snapshot {
        Cloud.sort(ctx) // a file may be here again, or gone
        val kept = Rules.keptFiles(ctx)
        val trash = Engine.trashRoot.absolutePath
        // The phone's media service restarts now and then, and the first question to it then fails: ask twice.
        val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        fun <T> safe(what: String, none: T, work: () -> T): T {
            for (i in 1..2) try { return work() } catch (e: Exception) {
                CleanLog.add("STORAGE: could not read $what, try $i (${e.javaClass.simpleName}: ${e.message?.take(120)})")
                if (i == 1) Thread.sleep(700)
            }
            failed.add(what)
            return none
        }

        // The slow parts do not depend on each other.
        var imgs: List<Gallery.Img> = emptyList()
        var cat: Pair<Int, List<Engine.Pick>> = 0 to emptyList()
        var clips: List<Audio.Clip> = emptyList()
        var docs: List<Docs.Item> = emptyList()
        var wa: List<WhatsApp.WaFile> = emptyList()
        var videos: List<Item> = emptyList()
        var rest: Map<String, List<Item>> = emptyMap()
        val jobs = listOf(
            Thread { cat = safe("photos", 0 to emptyList()) { Engine.catalog(ctx) }; imgs = safe("photos", emptyList()) { Gallery.list(ctx) } },
            Thread { clips = safe("audio", emptyList()) { Audio.scan(ctx).clips }; videos = safe("videos", emptyList()) { videos(ctx, kept) } },
            Thread { AppSizes.count(ctx); rest = safe("other files", emptyMap()) { others(ctx, kept) } },
            Thread { docs = safe("documents", emptyList()) { Docs.items(ctx, Docs.scan(ctx)) }; wa = safe("WhatsApp", emptyList()) { WhatsApp.files(ctx) } },
        )
        jobs.forEach { it.start() }
        jobs.forEach { it.join() }

        val pick = cat.second.associateBy { it.path }
        val files = HashMap<String, List<Item>>()
        files[PHOTOS] = imgs.filter { it.path.isNotBlank() && !it.path.startsWith(trash) && counts(it.path) && File(it.path).isFile }.map { im ->
            val p = pick[im.path]
            Item(
                im.path, im.size, im.modified * 1000, p?.tag?.ifEmpty { null } ?: "photo", seen = maxOf(im.modified, im.added) * 1000, id = im.id, hash = p?.hash ?: "",
                camera = Rules.folderKind(im.path) == Rules.CAMERA, kept = p?.kept == true || im.path in kept, read = photoRead(p),
                tag = p?.tag ?: "",
            )
        }.sortedByDescending { it.modified }
        files[VIDEOS] = videos
        files[CALLS] = clips.filter { it.kind == "call_recording" }.map { ofClip(it, kept) }
        files[DOCS] = docs.filter { counts(it.doc.path) }.map { ofDoc(it, kept) }
        files[FileGroups.INSTALLERS] = rest[FileGroups.INSTALLERS].orEmpty()
        val docOf = docs.associateBy { it.doc.path }
        val byKind = wa.groupBy { WA_KIND[it.kind] ?: WA_STICKERS }
        for (key in WA_KEYS) files[key] = byKind[key].orEmpty().map { ofWa(it, pick[it.path], docOf[it.path], kept) }

        val (total, free) = space(ctx)
        val sizes = HashMap<String, Long>()
        for ((k, l) in files) sizes[k] = l.filter { !it.card }.sumOf { it.size }
        for (k in listOf(FileGroups.THUMBS, FileGroups.OTHER)) sizes[k] = rest[k].orEmpty().sumOf { it.size }
        sizes[TRASH] = safe("trash", 0L) { Engine.trashSize().second }
        sizes[FREE] = free
        sizes[OTHER] = maxOf(0L, total - free - listOf(PHOTOS, VIDEOS, CALLS, DOCS, TRASH).sumOf { sizes[it] ?: 0L })
        return Snapshot(sizes, total, files, cat.first, cat.second, clips, docs, wa, failed)
            .also { if (failed.isEmpty()) save(ctx, it) } // a part that could not be read must not be remembered as 0
    }

    /** WhatsApp's files have their own card; an old copy of its folder on the memory card has not. */
    private fun counts(path: String) = !inWhatsApp(path) || FileGroups.onCard(path)

    /** Files on the phone that are no photo, video, audio or document: installers, picture cache and the rest. */
    private fun others(ctx: Context, kept: Set<String>): Map<String, List<Item>> {
        val out = ArrayList<Item>()
        val trash = Engine.trashRoot.absolutePath
        val c = MediaStore.Files.FileColumns.MEDIA_TYPE
        ctx.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED, MediaStore.Files.FileColumns.DATE_ADDED),
            "$c NOT IN (1, 2, 3) AND ${MediaStore.Files.FileColumns.SIZE} > 0", null, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC",
        )?.use { q ->
            while (q.moveToNext()) {
                val path = q.getString(1) ?: continue
                if (path.startsWith(trash) || inWhatsApp(path) || FileGroups.onCard(path) || Docs.isDoc(File(path)) || !File(path).isFile) continue
                val at = q.getLong(3) * 1000
                out.add(Item(path, q.getLong(2), at, "installer", seen = maxOf(at, q.getLong(4) * 1000), id = q.getLong(0), kept = path in kept))
            }
        }
        return out.groupBy { FileGroups.other(it.path) }
    }

    /** How long the videos are, by path, as Android has read them. */
    @Volatile private var lengths: Map<String, Long> = emptyMap()

    /** "0:42" for a video, when it is known. */
    fun length(f: Item): String? = lengths[f.path]?.let(Audio::duration)

    /** Videos outside WhatsApp and the trash, newest first. */
    private fun videos(ctx: Context, kept: Set<String>): List<Item> {
        val out = ArrayList<Item>()
        val trash = Engine.trashRoot.absolutePath
        ctx.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DATA, MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DATE_MODIFIED, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DURATION),
            null, null, "${MediaStore.Video.Media.DATE_MODIFIED} DESC",
        )?.use { c ->
            val long = HashMap<String, Long>()
            while (c.moveToNext()) {
                val path = c.getString(1) ?: continue
                c.getLong(5).let { if (it > 0) long[path] = it }
                val size = c.getLong(2).let { if (it > 0) it else File(path).length() }
                if (path.startsWith(trash) || !counts(path) || !File(path).isFile) continue
                val at = c.getLong(3) * 1000
                out.add(Item(path, size, at, "video", seen = maxOf(at, c.getLong(4) * 1000), id = c.getLong(0), camera = Rules.folderKind(path) == Rules.CAMERA, kept = path in kept))
            }
            lengths = long
        }
        return out
    }

    // The last sizes, so the cards are filled the moment the app opens.
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)

    private fun save(ctx: Context, s: Snapshot) {
        val o = JSONObject().put("total", s.total)
        for ((k, v) in s.sizes) o.put(k, v)
        prefs(ctx).edit().putString("stock_sizes", o.toString()).apply()
    }

    fun last(ctx: Context): Snapshot? = try {
        prefs(ctx).getString("stock_sizes", null)?.let { t ->
            val o = JSONObject(t)
            Snapshot((PHONE_KEYS + WA_KEYS).associateWith { o.optLong(it) }, o.getLong("total"), emptyMap())
        }
    } catch (_: Exception) { null }

    // ----------------------------------------------------------- auto rules

    fun rules(ctx: Context): List<AutoRules.Rule> = AutoRules.decode(prefs(ctx).getString("auto_rules", null))

    fun saveRules(ctx: Context, rules: List<AutoRules.Rule>) = prefs(ctx).edit().putString("auto_rules", AutoRules.encode(rules)).apply()

    /** "WhatsApp photos", "Videos": how a part is called outside its own page. */
    fun fullName(key: String): String = (NAMES[key] ?: "Files").let { if (key in WA_KEYS) "WhatsApp " + it.lowercase() else it }

    /** The same inside a sentence: "photos", "WhatsApp photos". */
    fun inText(key: String): String = if (key in WA_KEYS) fullName(key) else fullName(key).lowercase()

    /** The files a rule would move now. The scheduled clean uses exactly this list. */
    fun going(s: Snapshot, r: AutoRules.Rule): List<Item> = going(s, r.type, r.days, r.group)

    fun going(s: Snapshot, type: String, days: Int, group: String? = null, now: Long = System.currentTimeMillis()): List<Item> =
        Groups.items(s, type, group).filter { AutoRules.mayGo(days, if (it.seen <= 0) -1 else now - it.seen, it.camera, it.byMe, it.kept, it.read) && !it.card }

    /** Those that would go too, had the AI read them. */
    fun waiting(s: Snapshot, r: AutoRules.Rule, now: Long = System.currentTimeMillis()): List<Item> =
        Groups.items(s, r.type, r.group).filter { it.read == WaAuto.Read.NOT_YET && AutoRules.mayGo(r.days, if (it.seen <= 0) -1 else now - it.seen, it.camera, it.byMe, it.kept, WaAuto.Read.FINE) && !it.card }

    // ------------------------------------------------------- the next clean

    /** Everything the next scheduled clean would move with today's switches, each file once. Not on the main thread. */
    fun plan(ctx: Context, s: Snapshot): List<Planned> {
        val out = LinkedHashMap<String, Planned>()
        fun add(i: Item, label: String, color: Int) {
            if (!i.camera && !i.card && Rules.folderKind(i.path) != Rules.CAMERA) out.putIfAbsent(i.path, Planned(i, label, color))
        }
        val on = Rules.load(ctx)
        for (p in s.catalog) {
            val kind = p.matches(on) ?: continue
            add(Item(p.path, p.size, 0, kind, id = p.id, hash = p.hash), Engine.kindName(kind), Kinds.color(kind))
        }
        val kinds = Rules.fileKinds(ctx)
        if (kinds.isNotEmpty()) {
            val kept = Rules.keptFiles(ctx)
            val now = System.currentTimeMillis()
            for (c in s.clips) if (Rules.mayMoveFile(c.kind, kinds, false, now - c.modified, c.path in kept)) add(Item(c.path, c.size, c.at, c.kind, id = c.id), Engine.kindName(c.kind), Ui.AUDIO)
            for (d in s.docs) {
                val l = d.label ?: continue
                if (Rules.mayMoveFile(d.kind, kinds, l.important, now - d.doc.modified, d.doc.path in kept)) add(Item(d.doc.path, d.doc.size, d.doc.modified, d.kind, id = d.doc.id), Engine.kindName(d.kind), Ui.DOCS)
            }
        }
        val chats = WhatsApp.autoOn(ctx)
        if (chats.isNotEmpty()) for (w in WhatsApp.autoPlan(ctx, s.wa, chats, s.catalog, s.docs).go) {
            add(Item(w.path, w.size, w.modified, "whatsapp_${w.kind}"), w.chat ?: "WhatsApp", Ui.DOCS)
        }
        for (r in rules(ctx)) if (r.on) for (i in going(s, r)) add(i, r.group?.let { Groups.nameOf(it) } ?: fullName(r.type), color(r.type))
        return out.values.toList()
    }
}

/** Icon and colour of each kind of photo the AI finds (design: Auto cleanup). */
object Kinds {
    fun color(kind: String): Int = when (kind) {
        "wishes_greeting" -> Ui.AUDIO
        "festival" -> Ui.VIDEOS
        "god_religious" -> Ui.VIOLET
        Rules.SCREENSHOT -> Ui.SKY
        "meme_forward" -> Ui.TRASH
        "food" -> Ui.DOCS
        "nature" -> Ui.OLIVE
        Rules.CAMERA, "f_photo" -> Ui.PHOTOS
        FileGroups.SENT_PHOTO -> Ui.VIOLET
        "f_video" -> Ui.VIDEOS
        "f_audio" -> Ui.AUDIO
        "f_apk" -> Ui.SKY
        "f_zip" -> Ui.OLIVE
        "person_photo" -> Ui.SKY
        "id_card" -> Ui.RED
        "document" -> Ui.PHOTOS
        else -> Ui.OTHER
    }

    fun icon(kind: String): Int = when (kind) {
        "wishes_greeting" -> R.drawable.ic_sun
        "festival" -> R.drawable.ic_gift
        "god_religious" -> R.drawable.ic_lamp
        Rules.SCREENSHOT -> R.drawable.ic_shot
        "meme_forward" -> R.drawable.ic_smile
        "food" -> R.drawable.ic_food
        "nature" -> R.drawable.ic_leaf
        Rules.CAMERA -> R.drawable.ic_camera
        FileGroups.HIDDEN_PHOTO, "f_photo", "photo" -> R.drawable.ic_photo
        "f_video" -> R.drawable.ic_video
        "f_audio" -> R.drawable.ic_audio
        "f_apk" -> R.drawable.ic_apps
        "f_zip" -> R.drawable.ic_doc
        "person_photo", FileGroups.SENT_PHOTO -> R.drawable.ic_person
        "id_card" -> R.drawable.ic_card
        "document" -> R.drawable.ic_doc
        else -> R.drawable.ic_dots
    }
}
