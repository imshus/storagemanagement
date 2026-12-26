package com.sift.clean

/** Splits the files behind one part of a wheel into categories: by kind, chat, folder or file type. */
object Groups {
    class Group(val id: String, val name: String, val icon: Int, val color: Int, val items: List<Stock.Item>) {
        val bytes: Long = items.sumOf { it.size }
        val card: Boolean get() = id == CARD
    }

    const val KIND = "kind"
    const val CHAT = "chat"
    const val FOLDER = "folder"
    const val TYPE = "type"
    const val CARD = "card"
    private const val UNREAD = Engine.UNREAD

    val NAMES = mapOf(KIND to "Kind (AI)", CHAT to "Chat", FOLDER to "Folder", TYPE to "File type")

    /** How a part can be split; empty = it opens as a plain list. The first is used until another is chosen. */
    fun modes(key: String): List<String> = when (key) {
        Stock.PHOTOS -> listOf(KIND, FOLDER)
        Stock.VIDEOS -> listOf(FOLDER)
        Stock.DOCS -> listOf(KIND, TYPE)
        AutoRules.WA_PHOTOS -> listOf(CHAT, KIND)
        AutoRules.WA_DOCS -> listOf(CHAT, KIND, TYPE)
        AutoRules.WA_VIDEOS, AutoRules.WA_VOICE, Stock.WA_AUDIO -> listOf(CHAT)
        else -> emptyList()
    }

    private fun value(mode: String, i: Stock.Item): String = when (mode) {
        KIND -> i.tag.ifEmpty { UNREAD }
        FOLDER -> FileGroups.folder(i.path, i.camera)
        TYPE -> FileGroups.docType(i.file.extension)
        else -> i.chat ?: if (i.byMe) "me" else "?"
    }

    fun of(s: Stock.Snapshot, key: String, mode: String): List<Group> {
        val (card, own) = s.files[key].orEmpty().partition { it.card }
        var n = 0
        val out = own.groupBy { value(mode, it) }.entries.sortedByDescending { (_, l) -> l.sumOf { it.size } }.map { (v, l) ->
            val rest = v == UNREAD || v == "?" || v == "me"
            fun next() = if (rest) Ui.OTHER else shade(n++)
            val id = "$mode:$v"
            when (mode) {
                KIND -> if (key == Stock.DOCS || key == AutoRules.WA_DOCS)
                    Group(id, if (rest) "Not sorted yet" else Engine.kindName(v), docIcon(v), if (v in FileGroups.UNTAGGED) Kinds.color(v) else next(), l)
                else Group(id, if (rest) "Not read by the AI yet" else Engine.kindName(v), Kinds.icon(v), Kinds.color(v), l)
                TYPE -> FileGroups.UNTAGGED.entries.firstOrNull { it.value == v }?.key.let { x -> Group(id, v, docIcon(x ?: v), if (x != null) Kinds.color(x) else typeColor(v), l) }
                FOLDER -> Group(id, v, when (v) { "Camera" -> R.drawable.ic_camera; "Screen recordings", "Screenshots" -> R.drawable.ic_shot; else -> Stock.icon(key) }, next(), l)
                else -> Group(
                    id, when (v) { "?" -> "No name yet"; "me" -> "Sent by you"; else -> v.substring(2) },
                    if (v.startsWith("g:")) R.drawable.ic_people else if (v == "?") R.drawable.ic_dots else R.drawable.ic_person, next(), l,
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
    fun shade(i: Int): Int = listOf(Ui.PHOTOS, Ui.VIDEOS, Ui.SKY, Ui.AUDIO, Ui.DOCS, Ui.VIOLET, ORANGE, TEAL).getOrElse(i) { Ui.OTHER }

    /** The files of one category; [id] null = all files on the phone itself. */
    fun items(s: Stock.Snapshot, key: String, id: String?): List<Stock.Item> {
        val all = s.files[key].orEmpty()
        return when (id) {
            null -> all.filter { !it.card }
            CARD -> all.filter { it.card }
            else -> { val mode = id.substringBefore(':'); val v = id.substringAfter(':'); all.filter { !it.card && value(mode, it) == v } }
        }
    }

    private fun typeColor(t: String) = android.graphics.Color.parseColor(
        when (t) { "PDF" -> "#DC2626"; "Word" -> "#2563EB"; "Excel" -> "#16A34A"; "PowerPoint" -> "#EA580C"; else -> "#64748B" },
    )

    private val ORANGE = android.graphics.Color.parseColor("#F97316")
    private val TEAL = android.graphics.Color.parseColor("#14B8A6")
}
