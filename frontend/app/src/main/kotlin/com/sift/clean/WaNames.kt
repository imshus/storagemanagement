package com.sift.clean

/**
 * Turns the phone numbers in WhatsApp chats into the names saved in the phone's contacts.
 * Plain Kotlin (no Android) so it can be tested on a PC; WaContacts reads the contacts.
 */
class WaNames(profiles: List<Pair<String, String>>, phones: List<Pair<String, String>>) {

    private val full = HashMap<String, String>()
    /** Last 10 digits, for contacts saved without a country code. Null: two different names share them. */
    private val tail = HashMap<String, String?>()

    init {
        // WhatsApp's own entries ("919876543210@s.whatsapp.net") are exact, so they go first.
        for ((jid, name) in profiles) if (jid.endsWith("@s.whatsapp.net") && isName(name)) full.putIfAbsent(digits(jid.substringBefore('@')), name.trim())
        for ((number, name) in phones) {
            if (!isName(name)) continue
            val d = digits(number)
            if (d.length < 7) continue
            if (number.trim().startsWith("+")) full.putIfAbsent(d, name.trim())
            else if (d.length >= 10) d.takeLast(10).let { t ->
                if (t !in tail) tail[t] = name.trim() else if (tail[t] != name.trim()) tail[t] = null
            }
        }
    }

    val size: Int get() = full.size + tail.size

    /** The saved name for a bare number ("+919876543210"); anything else comes back as it is. */
    fun of(text: String): String {
        if (!isNumber(text)) return text
        val d = digits(text)
        return full[d] ?: (if (d.length >= 10) tail[d.takeLast(10)] else null) ?: text
    }

    companion object {
        private val NUMBER = Regex("""\+\d{7,15}""")

        fun isNumber(text: String): Boolean = NUMBER.matches(text)

        private fun digits(s: String) = s.filter { it in '0'..'9' }

        /** Not empty and not just a phone number again. */
        private fun isName(s: String) = s.isNotBlank() && !Regex("""[+\d\s()./-]+""").matches(s)
    }
}
