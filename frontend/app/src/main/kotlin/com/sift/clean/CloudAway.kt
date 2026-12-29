package com.sift.clean

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * The files that are only in the cloud, sorted like the phone's own. The lists do not show them (the page
 * Cloud does), but one that comes back is in its old list at once, with all that was known about it. They
 * are kept apart from the phone's files on purpose: nothing that deletes, cleans or adds up sizes ever
 * gets to see them.
 */
class CloudAway(
    /** By part of the storage, like Stock.Snapshot.files. */
    val files: Map<String, List<Stock.Item>> = emptyMap(),
    val photos: List<Engine.Pick> = emptyList(),
    val clips: List<Audio.Clip> = emptyList(),
    val docs: List<Docs.Item> = emptyList(),
    val wa: List<WhatsApp.WaFile> = emptyList(),
    private val of: Map<String, CloudStored> = emptyMap(),
) {
    /** The file in the cloud that was at [path]; null when there is a file there now, or never was one. */
    operator fun get(path: String): CloudStored? = of[path]

    /** Those of [paths] that lie on the phone now, as the lists knew them while they were in the cloud. */
    fun back(paths: Set<String>): CloudAway {
        return only(paths.filterTo(HashSet()) { it in of && File(it).isFile })
    }

    /** Just these, as files of the phone. */
    fun only(on: Set<String>): CloudAway {
        if (on.isEmpty() || files.isEmpty()) return CloudAway()
        return CloudAway(
            files.mapValues { (_, l) -> l.filter { it.path in on }.map { it.here() } }.filterValues { it.isNotEmpty() },
            photos.filter { it.path in on }, clips.filter { it.path in on }, docs.filter { it.doc.path in on }, wa.filter { it.path in on },
        )
    }

    companion object {
        /** Not on the main thread. */
        fun read(ctx: Context, all: List<CloudStored>): CloudAway {
            val root = Environment.getExternalStorageDirectory().path
            val of = LinkedHashMap<String, CloudStored>()
            // Two versions of a file: the one that was saved last counts.
            for (s in all.sortedByDescending { it.savedAt }) {
                val path = s.home(root) ?: continue
                if (path !in of && !File(path).isFile) of[path] = s
            }
            if (of.isEmpty()) return CloudAway()
            // What the AI and the notifications said about them is still known here.
            val photos = Engine.away(ctx, of.filterKeys(Thumbs::isImage))
            val clips = of.filter { (p, s) -> s.kind in Audio.KINDS || !Thumbs.isImage(p) && !Thumbs.isVideo(p) && Audio.isAudio(File(p)) }.map { (p, s) -> Audio.away(p, s) }
            val docs = Docs.away(ctx, of.filterKeys { Docs.isDoc(File(it)) })
            val wa = WhatsApp.away(ctx, of.filterKeys { Stock.inWhatsApp(it) && !FileGroups.onCard(it) })
            val pick = photos.associateBy { it.path }
            val doc = docs.associateBy { it.doc.path }
            val clip = clips.associateBy { it.path }
            val chat = wa.associateBy { it.path }
            val files = HashMap<String, ArrayList<Stock.Item>>()
            for ((p, s) in of) {
                val w = chat[p]
                val (key, item) = when {
                    w != null -> Stock.waKey(w.kind) to Stock.ofWa(w, pick[p], doc[p], cloud = s)
                    pick[p] != null -> Stock.PHOTOS to Stock.ofPhoto(pick.getValue(p), s)
                    clip[p] != null -> (if (clip.getValue(p).kind == "call_recording") Stock.CALLS else "audio") to Stock.ofClip(clip.getValue(p), cloud = s)
                    Thumbs.isVideo(p) -> Stock.VIDEOS to Stock.Item(p, s.size, s.second, "video", camera = Rules.folderKind(p) == Rules.CAMERA, cloud = s)
                    doc[p] != null -> Stock.DOCS to Stock.ofDoc(doc.getValue(p), cloud = s)
                    else -> FileGroups.other(p) to Stock.Item(p, s.size, s.time, s.kind.ifEmpty { "installer" }, cloud = s)
                }
                files.getOrPut(key) { ArrayList() }.add(item)
            }
            return CloudAway(files, photos.filter { chat[it.path]?.kind != "sticker" }, clips.sortedByDescending { it.at }, docs, wa, of)
        }
    }
}
