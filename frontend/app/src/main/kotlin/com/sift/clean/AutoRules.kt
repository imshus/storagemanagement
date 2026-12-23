package com.sift.clean

/**
 * The rules made with "+ Auto" on Home ("Videos older than 30 days") and what they may move.
 * Plain Kotlin so it can be tested on a PC.
 */
object AutoRules {
    const val CALLS = "audio"
    const val PHOTOS = "photos"
    const val VIDEOS = "videos"
    const val DOCS = "docs"
    const val WA_PHOTOS = "waphotos"
    const val WA_VIDEOS = "wavideos"
    const val WA_VOICE = "wavoice"
    const val WA_DOCS = "wadocs"

    /** What can be chosen on the Phone page and on the WhatsApp page. */
    val TYPES = listOf(listOf(CALLS, PHOTOS, VIDEOS, DOCS), listOf(WA_PHOTOS, WA_VIDEOS, WA_VOICE, WA_DOCS))
    val NAMES = mapOf(
        CALLS to "Call recordings", PHOTOS to "Photos", VIDEOS to "Videos", DOCS to "Documents",
        WA_PHOTOS to "Photos", WA_VIDEOS to "Videos", WA_VOICE to "Voice notes", WA_DOCS to "Documents",
    )
    val AGES = listOf(0, 7, 30, 90)

    data class Rule(val type: String, val days: Int, val on: Boolean, /** One of the four always shown for WhatsApp. */ val base: Boolean = false) {
        val page: Int get() = page(type)
        fun same(o: Rule) = type == o.type && days == o.days && base == o.base
    }

    fun page(type: String) = if (type in TYPES[1]) 1 else 0

    /** The WhatsApp rows that are always there. Off until switched on. */
    private val BASE = TYPES[1].map { Rule(it, 30, on = false, base = true) }

    /** One rule per line: type|days|on|base. */
    fun encode(rules: List<Rule>): String = rules.joinToString("\n") { "${it.type}|${it.days}|${if (it.on) 1 else 0}|${if (it.base) 1 else 0}" }

    /** Reads saved rules. A line that cannot be read is dropped, never guessed: a wrong age could move new files. */
    fun decode(text: String?): List<Rule> {
        val saved = text.orEmpty().lines().mapNotNull { line ->
            val p = line.split('|')
            val days = p.getOrNull(1)?.toIntOrNull()
            if (p.size != 4 || p[0] !in NAMES || days == null || days !in 0..3650) null
            else Rule(p[0], days, p[2] == "1", p[3] == "1")
        }
        val base = BASE.map { b -> saved.firstOrNull { it.same(b) } ?: b }
        return base + saved.filter { !it.base }.distinctBy { it.type to it.days }
    }

    /** Adds [types] with one age. A rule that is already there is switched on instead of doubled. */
    fun add(rules: List<Rule>, types: List<String>, days: Int): List<Rule> {
        var out = rules
        for (t in types) {
            val r = Rule(t, days, on = true)
            out = if (out.any { it.same(r) }) out.map { if (it.same(r)) r else it } else out + r
        }
        return out
    }

    fun set(rules: List<Rule>, rule: Rule, on: Boolean) = rules.map { if (it.same(rule)) it.copy(on = on) else it }

    fun remove(rules: List<Rule>, rule: Rule) = rules.filter { it.base || !it.same(rule) }

    private const val DAY = 24L * 3600 * 1000

    /**
     * May a rule for files older than [days] move this file? Even with "Any" age a file stays for its
     * first day. Camera files, files you sent, restored files, and photos and documents that look
     * important or that the AI has not read yet always stay. [ageMs] below 0 = age unknown: it stays.
     */
    fun mayGo(days: Int, ageMs: Long, camera: Boolean, byMe: Boolean, restored: Boolean, read: WaAuto.Read): Boolean =
        !camera && ageMs >= 0 && WaAuto.verdict(byMe, ageMs, maxOf(days, 1) * DAY, restored, read) == WaAuto.Verdict.GO
}
