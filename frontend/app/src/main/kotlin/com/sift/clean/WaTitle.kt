package com.sift.clean

/**
 * Works out the chat, the sender and "group or person" from the parts of a WhatsApp notification.
 * Plain Kotlin (no Android) so it can be tested on a PC.
 */
object WaTitle {

    class Who(val chat: String, val isGroup: Boolean, val sender: String)

    /** "Family (5 messages)", "Family (3 संदेश)" -> "Family". "Batch (2024)" stays as it is. */
    private val COUNT = Regex("""\s*\(\d+\s+[^\d()]+\)\s*$""")
    private val INVISIBLE = Regex("""[\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff]""")

    fun clean(t: String): String = COUNT.replace(INVISIBLE.replace(t, "").trim(), "").trim()

    fun person(t: String): String = clean(t).removePrefix("~").trim()

    /**
     * One message. [conversation] is the notification's conversation title, [groupFlag] Android's
     * own "this is a group" mark, [sender] the message's sender (null for older layouts).
     */
    fun who(title: String, conversation: String?, groupFlag: Boolean, sender: String?): Who {
        val from = sender?.let { person(it) }?.takeIf { it.isNotEmpty() }
        val conv = conversation?.let { clean(it) }?.takeIf { it.isNotEmpty() }
        if (conv != null) {
            // A chat with one person can carry a conversation title too: then the sender is that person.
            val group = groupFlag || (from != null && from != person(conv))
            return if (group) Who(conv, true, from ?: "") else Who(person(conv), false, person(conv))
        }
        // "Family (3 messages): Mom" or "Family: Mom"
        val cut = title.indexOf(": ")
        if (cut > 0) {
            val chat = clean(title.substring(0, cut))
            val tail = person(title.substring(cut + 2))
            if (chat.isNotEmpty() && (groupFlag || from == null || from == tail)) return Who(chat, true, from ?: tail)
        }
        val chat = clean(title)
        val group = groupFlag || (from != null && from != person(chat))
        return if (group) Who(chat, true, from ?: "") else Who(person(chat), false, person(chat))
    }
}
