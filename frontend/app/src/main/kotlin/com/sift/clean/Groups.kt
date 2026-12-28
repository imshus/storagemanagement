package com.sift.clean

/** Splits the files behind one part of a wheel into categories: by kind, chat, folder or file type. */
object Groups {
    /** [items]: on the phone. [away]: only in the cloud; they are shown, and take no space here. */
    class Group(val id: String, val name: String, val icon: Int, val color: Int, val items: List<Stock.Item>, val away: List<Stock.Item> = emptyList()) {
        val bytes: Long = items.sumOf { it.size }
        val card: Boolean get() = id == CARD
    }

    /** Not split at all: every file, pictures as a grid like the phone's gallery. */
    const val ALL = "all"
    const val KIND = "kind"
    const val CHAT = "chat"
    const val FOLDER = "folder"
    const val TYPE = "type"
    const val CARD = "card"
    private const val UNREAD = Engine.UNREAD

    val NAMES = mapOf(ALL to "All", KIND to "Kind (AI)", CHAT to "Chat", FOLDER to "Folder", TYPE to "File type")

    /** How a part can be split; empty = it opens as a plain list. The first is used until another is chosen. WhatsApp is split by chat, not by what the AI sees. */
    fun modes(key: String): List<String> = when (key) {
        Stock.PHOTOS -> listOf(ALL, KIND, FOLDER)
        Stock.VIDEOS -> listOf(ALL, FOLDER)
        Stock.DOCS -> listOf(KIND, TYPE)
        AutoRules.WA_PHOTOS, AutoRules.WA_VIDEOS -> listOf(CHAT, ALL)
        AutoRules.WA_DOCS -> listOf(CHAT, TYPE)
        AutoRules.WA_VOICE, Stock.WA_AUDIO -> listOf(CHAT)
        else -> emptyList()
    }

    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("clean", android.content.Context.MODE_PRIVATE)

    /** The way this part was looked at last; null when it cannot be split. */
    fun mode(ctx: android.content.Context, key: String): String? = modes(key).let { m -> prefs(ctx).getString("view_$key", null)?.takeIf { it in m } ?: m.firstOrNull() }
    fun setMode(ctx: android.content.Context, key: String, mode: String) = prefs(ctx).edit().putString("view_$key", mode).apply()

    /** "All | Kind (AI) | Folder" above a part; null when there is only one way. */
    fun seg(host: MainActivity, key: String, now: String, pick: (String) -> Unit): Seg? = modes(key).takeIf { it.size > 1 }?.let { m ->
        Seg(host, m.map { NAMES[it] ?: it }) { i -> if (m[i] != now) pick(m[i]) }.apply { choose(m.indexOf(now)) }
    }

    /** "Photos", "WhatsApp photos": the title of a part's page. */
    fun title(key: String) = (if (key in Stock.WA_KEYS) "WhatsApp " + (Stock.NAMES[key] ?: "").lowercase() else if (key == Stock.DOCS) "Documents" else Stock.NAMES[key]) ?: "Files"

    private fun value(mode: String, i: Stock.Item): String = when (mode) {
        KIND -> i.tag.ifEmpty { UNREAD }
        FOLDER -> FileGroups.folder(i.path, i.camera)
        TYPE -> FileGroups.docType(i.file.extension)
        else -> i.chat ?: if (i.byMe) "me" else "?"
    }

    fun of(s: Stock.Snapshot, key: String, mode: String): List<Group> {
        val (card, own) = s.files[key].orEmpty().partition { it.card }
        var n = 0
        val here = own.groupBy { value(mode, it) }
        val far = Cloud.away.files[key].orEmpty().groupBy { value(mode, it) }
        fun size(l: List<Stock.Item>?) = l.orEmpty().sumOf { it.size }
        val out = (here.keys + far.keys).sortedByDescending { size(here[it]) + size(far[it]) }.map { v -> // with the cloud, so a group keeps its place when its files go there
            val l = here[v].orEmpty()
            val f = far[v].orEmpty()
            val rest = v == UNREAD || v == "?" || v == "me"
            fun next() = if (rest) Ui.OTHER else shade(n++)
            val id = "$mode:$v"
            when (mode) {
                KIND -> if (key == Stock.DOCS || key == AutoRules.WA_DOCS)
                    Group(id, if (rest) "Not sorted yet" else Engine.kindName(v), docIcon(v), if (v in FileGroups.UNTAGGED) Kinds.color(v) else next(), l, f)
                else Group(id, if (rest) "Not read by the AI yet" else Engine.kindName(v), Kinds.icon(v), Kinds.color(v), l, f)
                TYPE -> FileGroups.UNTAGGED.entries.firstOrNull { it.value == v }?.key.let { x -> Group(id, v, docIcon(x ?: v), if (x != null) Kinds.color(x) else typeColor(v), l, f) }
                FOLDER -> Group(id, v, when (v) { "Camera" -> R.drawable.ic_camera; "Screen recordings", "Screenshots" -> R.drawable.ic_shot; else -> Stock.icon(key) }, next(), l, f)
                else -> Group(
                    id, when (v) { "?" -> "No name yet"; "me" -> "Sent by you"; else -> v.substring(2) },
                    if (v.startsWith("g:")) R.drawable.ic_people else if (v == "?") R.drawable.ic_dots else R.drawable.ic_person, next(), l, f,
                )
            }
        }
        return if (card.isEmpty()) out else out + Group(CARD, "On the SD card", R.drawable.ic_card, Ui.OTHER, card)
    }

    /** The name of one category from its id: "folder:Downloads", "chat:g:Family". */
    fun nameOf(id: String): String {
        val v = id.substringAfter(':')
        return when (id.substringBefore(':')) {
            CARD -> "On the SD card"
            KIND -> Engine.kindName(v)
            CHAT -> when (v) { "?" -> "No name yet"; "me" -> "Sent by you"; else -> v.substring(2) }
            else -> v
        }
    }

    /** A file sent as a document shows what it really is. */
    fun docIcon(v: String) = if (v in FileGroups.UNTAGGED) Kinds.icon(v) else R.drawable.ic_doc

    /** Colours for categories that have none of their own: the biggest gets the first. */
    fun shade(i: Int): Int = listOf(Ui.PHOTOS, Ui.VIDEOS, Ui.SKY, Ui.AUDIO, Ui.DOCS, Ui.VIOLET, Ui.COPPER, Ui.OLIVE).getOrElse(i) { Ui.OTHER }

    /** The files of one category; [id] null = all files on the phone itself. */
    fun items(s: Stock.Snapshot, key: String, id: String?): List<Stock.Item> {
        val all = s.files[key].orEmpty()
        return when (id) {
            null -> all.filter { !it.card }
            CARD -> all.filter { it.card }
            else -> { val mode = id.substringBefore(':'); val v = id.substringAfter(':'); all.filter { !it.card && value(mode, it) == v } }
        }
    }

    /** The files of one category that are only in the cloud. They are for the lists and nothing else. */
    fun away(key: String, id: String?): List<Stock.Item> = Cloud.away.files[key].orEmpty().filter { id == null || id != CARD && value(id.substringBefore(':'), it) == id.substringAfter(':') }

    fun typeColor(t: String): Int = when (t) { "PDF" -> Ui.RED; "Word" -> Ui.PHOTOS; "Excel" -> Ui.GREEN; "PowerPoint" -> Ui.COPPER; else -> Ui.OTHER }
}
