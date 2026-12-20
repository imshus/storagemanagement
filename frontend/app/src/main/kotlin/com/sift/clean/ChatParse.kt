package com.sift.clean

/**
 * Reads the text of a WhatsApp "Export chat" (Include media). Each message line such as
 * "20/12/26, 10:15 am - Rahul: IMG-20261220-WA0012.jpg (file attached)" gives a file name and
 * who sent it. Plain Kotlin (no Android) so it can be tested on a PC. Message text is not kept.
 */
object ChatParse {

    /** One attached file and the name of the person who sent it. */
    class Media(val file: String, val sender: String)

    class Result(
        /** Every person who wrote in the chat (system lines left out). */
        val senders: Set<String>,
        /** Attached files in chat order. */
        val media: List<Media>,
        /** "<Media omitted>" lines: the chat was exported without media, so files have no names. */
        val omitted: Int,
        val lines: Int,
    )

    private const val DATE = """\d{1,4}[./-]\d{1,2}[./-]\d{1,4}"""
    /** Android: "20/12/26, 10:15 am - Rahul: ..." (24 h, am/pm, or a local word before the dash). */
    private val ANDROID = Regex("""^($DATE),?\s+\d{1,2}[:.]\d{2}(?:[:.]\d{2})?(?:\s?[^\s\-–]{1,12}){0,2}\s+[-–]\s+(.*)$""")
    /** iPhone: "[20/12/26, 10:15:32 AM] Rahul: ..." */
    private val IOS = Regex("""^\[($DATE),?\s+[^\]]{3,20}]\s+(.*)$""")
    /** File names WhatsApp gives on Android: IMG-20261220-WA0012.jpg, PTT-20261220-WA0003.opus ... */
    private val WA_NAME = Regex("""(?:IMG|VID|AUD|PTT|STK|DOC|GIF)-\d{8}-WA\d+(?:\s?\(\d+\))?\.[A-Za-z0-9]{2,5}""")
    private val ATTACHED = Regex("""<attached:\s*([^>]+)>""")
    /** Other file names (documents keep their own name): only kept when the file is on the phone. */
    private val ANY_FILE = Regex(
        """([^\n•:<>"/\\]{1,120}?\.(?:pdf|docx?|xlsx?|pptx?|txt|csv|zip|rar|apk|epub|odt|ods|odp|rtf|vcf|mp3|m4a|opus|aac|ogg|wav|amr|mp4|3gp|mkv|mov|jpe?g|png|webp|gif|heic))(?=\s*(?:\(|•|$))""",
        RegexOption.IGNORE_CASE,
    )
    private val INVISIBLE = Regex("""[\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff]""")

    fun parse(text: String): Result {
        val senders = LinkedHashSet<String>()
        val media = ArrayList<Media>()
        var omitted = 0
        var lines = 0
        var sender: String? = null
        for (raw in text.lineSequence()) {
            val line = INVISIBLE.replace(raw, "").replace('\u202f', ' ').replace('\u00a0', ' ').trimEnd()
            if (line.isBlank()) continue
            val m = ANDROID.find(line) ?: IOS.find(line)
            val body: String
            if (m != null) {
                lines++
                val rest = m.groupValues[2]
                val cut = rest.indexOf(": ")
                if (cut <= 0 || cut > 80) { sender = null; continue } // "Rahul added Mom", "Messages are end-to-end encrypted"
                sender = cleanName(rest.substring(0, cut))
                if (sender.isEmpty()) { sender = null; continue }
                senders.add(sender)
                body = rest.substring(cut + 2).trim()
            } else {
                body = line.trim() // a message running onto the next line
            }
            val who = sender ?: continue
            if (body.contains("<Media omitted>", ignoreCase = true) || body.contains("<मीडिया हटाया गया>")) { omitted++; continue }
            val found = LinkedHashSet<String>()
            WA_NAME.findAll(body).forEach { found.add(it.value) }
            ATTACHED.findAll(body).forEach { found.add(it.groupValues[1].trim()) }
            if (found.isEmpty()) ANY_FILE.find(body)?.let { found.add(it.groupValues[1].trim()) }
            found.forEach { media.add(Media(it, who)) }
        }
        return Result(senders, media, omitted, lines)
    }

    /** "~ Rahul", "‪+91 98765 43210‬" -> "Rahul", "+91 98765 43210". */
    fun cleanName(s: String): String = INVISIBLE.replace(s, "").trim().removePrefix("~").trim()

    /**
     * The chat's name from the exported file name: "WhatsApp Chat with Family.txt" -> "Family".
     * Other languages: drops the words WhatsApp, Chat, with (and a few translations).
     */
    fun chatName(fileName: String?): String? {
        if (fileName.isNullOrBlank()) return null
        var n = fileName.substringAfterLast('/').replace(Regex("""\.(txt|zip)$""", RegexOption.IGNORE_CASE), "")
        n = n.replace(Regex("""\s*\(\d+\)$"""), "").replace('_', ' ')
        Regex("""(?i)whatsapp\s+chat\s+(?:with|-)\s+(.+)""").find(n)?.let { return it.groupValues[1].trim().ifEmpty { null } }
        val words = Regex("""(?i)\b(whatsapp|chat|with|mit|con|avec|com|met|ile)\b|चैट|के साथ|सोबत|সাথে|சாட்""")
        return n.replace(words, " ").replace(Regex("""\s+"""), " ").trim(' ', '-').ifEmpty { null }
    }
}
