package com.sift.clean

/**
 * Auto delete per WhatsApp chat (a person, a number or a group): which chats are switched on and
 * which of their files the automatic clean may move. Plain Kotlin so it can be tested on a PC.
 */
object WaAuto {

    /** How a chat is saved: "g:Family" or "p:Rahul", so a person and a group with one name stay apart. */
    fun key(chat: String, isGroup: Boolean) = (if (isGroup) "g:" else "p:") + chat

    /** Saved chats under the names shown now: a number switched on stays on after it is saved as a contact. */
    fun resolve(saved: Set<String>, name: (String) -> String): Set<String> =
        saved.map { if (it.startsWith("p:")) "p:" + name(it.substring(2)) else it }.toSet()

    /** The saved chats after switching [key] on or off. */
    fun change(saved: Set<String>, key: String, on: Boolean, name: (String) -> String): Set<String> =
        if (on) saved + key else saved.filter { it != key && resolve(setOf(it), name).first() != key }.toSet()

    /** Names that can stand for several different chats get no switch. */
    fun canSwitch(chat: String): Boolean =
        chat.isNotBlank() && chat !in setOf("Group without a name", "Unknown", "Imported chat") && !chat.startsWith("No name (")

    enum class Verdict { GO, SENT_BY_YOU, NEW, RESTORED, NOT_READ, IMPORTANT }

    /** What the AI knows about a photo or document. Other kinds (voice, video...) need no reading. */
    enum class Read { NOT_NEEDED, NOT_YET, FINE, IMPORTANT }

    /**
     * May this file go? Files you sent stay (a photo taken inside WhatsApp exists only there), and
     * photos and documents go only once the AI has read them and seen no ID card or important paper.
     */
    fun verdict(byMe: Boolean, ageMs: Long, minAgeMs: Long, restored: Boolean, read: Read): Verdict = when {
        byMe -> Verdict.SENT_BY_YOU
        restored -> Verdict.RESTORED
        read == Read.IMPORTANT -> Verdict.IMPORTANT
        ageMs < minAgeMs -> Verdict.NEW
        read == Read.NOT_YET -> Verdict.NOT_READ
        else -> Verdict.GO
    }
}
