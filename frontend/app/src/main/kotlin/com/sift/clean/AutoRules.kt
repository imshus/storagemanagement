package com.sift.clean

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The rules made with "+ Auto" on Home or "Auto delete" on a page ("Videos older than 30 days") and
 * what they may move. Plain Kotlin so it can be tested on a PC.
 */
object AutoRules {
    const val CALLS = "audio"
    const val PHOTOS = "photos"
    const val VIDEOS = "videos"
    const val DOCS = "docs"
    const val APKS = "apk"
    const val WA_PHOTOS = "waphotos"
    const val WA_VIDEOS = "wavideos"
    const val WA_VOICE = "wavoice"
    const val WA_AUDIO = "waaudio"
    const val WA_DOCS = "wadocs"
    const val WA_STICKERS = "waother"

    /** What can be chosen on the Phone page and on the WhatsApp page. */
    val TYPES = listOf(listOf(CALLS, PHOTOS, VIDEOS, DOCS, APKS), listOf(WA_PHOTOS, WA_VIDEOS, WA_VOICE, WA_AUDIO, WA_DOCS, WA_STICKERS))
    val NAMES = mapOf(
        CALLS to "Call recordings", PHOTOS to "Photos", VIDEOS to "Videos", DOCS to "Documents", APKS to "Installer files",
        WA_PHOTOS to "Photos", WA_VIDEOS to "Videos", WA_VOICE to "Voice notes", WA_AUDIO to "Audio", WA_DOCS to "Documents", WA_STICKERS to "Stickers",
    )
    val AGES = listOf(0, 7, 30, 90)

    data class Rule(
        val type: String, val days: Int, val on: Boolean, /** One of those always shown for WhatsApp. */ val base: Boolean = false,
        /** Only one category of the type (an id from Groups, like "folder:Downloads"); null = all of it. */
        val group: String? = null,
    ) {
        val page: Int get() = page(type)
        fun same(o: Rule) = type == o.type && days == o.days && base == o.base && group == o.group
    }

    fun page(type: String) = if (type in TYPES[1]) 1 else 0

    /** The WhatsApp rows that are always there. Off until switched on. */
    private val BASE = TYPES[1].map { Rule(it, 30, on = false, base = true) }

    /** One rule per line: type|days|on|base|category. The category is escaped: a chat can have any name. */
    fun encode(rules: List<Rule>): String = rules.joinToString("\n") { r ->
        "${r.type}|${r.days}|${if (r.on) 1 else 0}|${if (r.base) 1 else 0}" + (r.group?.let { "|" + URLEncoder.encode(it, "UTF-8") } ?: "")
    }

    /** Reads saved rules. A line that cannot be read is dropped, never guessed: a wrong age could move new files. */
    fun decode(text: String?): List<Rule> {
        val saved = text.orEmpty().lines().mapNotNull { line ->
            val p = line.split('|')
            val days = p.getOrNull(1)?.toIntOrNull()
            if (p.size !in 4..5 || p[0] !in NAMES || days == null || days !in 0..3650) return@mapNotNull null
            // A category that cannot be read must not turn into "all of it".
            val group = if (p.size == 5) (try { URLDecoder.decode(p[4], "UTF-8") } catch (_: Exception) { "" }).ifEmpty { return@mapNotNull null } else null
            Rule(p[0], days, p[2] == "1", p[3] == "1", group)
        }
        val base = BASE.map { b -> saved.firstOrNull { it.same(b) } ?: b }
        return base + saved.filter { !it.base }.distinctBy { Triple(it.type, it.days, it.group) }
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

    /** The rule in force for exactly this type or category; the strictest when there are several. */
    fun of(rules: List<Rule>, type: String, group: String?): Rule? =
        rules.filter { it.on && it.type == type && it.group == group }.minByOrNull { it.days }

    /** Makes [days] the only rule for this type or category; null switches it off. */
    fun choose(rules: List<Rule>, type: String, group: String?, days: Int?): List<Rule> {
        val rest = rules.filter { it.base || it.type != type || it.group != group }
            .map { if (it.base && it.type == type && group == null) it.copy(on = it.days == days) else it }
        if (days == null || rest.any { it.on && it.type == type && it.group == group }) return rest
        return rest + Rule(type, days, on = true, group = group)
    }

    private const val DAY = 24L * 3600 * 1000

    /**
     * May a rule for files older than [days] move this file? Even with "Any" age a file stays for its
     * first day. Camera files, files you sent, restored files, and photos and documents that look
     * important or that the AI has not read yet always stay. [ageMs] below 0 = age unknown: it stays.
     */
    fun mayGo(days: Int, ageMs: Long, camera: Boolean, byMe: Boolean, restored: Boolean, read: WaAuto.Read): Boolean =
        !camera && ageMs >= 0 && WaAuto.verdict(byMe, ageMs, maxOf(days, 1) * DAY, restored, read) == WaAuto.Verdict.GO
}

/** Finds a name in the list of auto delete. */
object AutoFind {
    /** Every word of [q] is somewhere in [name]; a number is found with or without spaces and country code. */
    fun match(name: String, q: String): Boolean {
        val want = q.trim().lowercase()
        if (want.isEmpty()) return true
        val n = name.lowercase()
        if (want.split(' ').all { it.isEmpty() || it in n }) return true
        if (want.any { it.isLetter() }) return false
        val digits = want.filter { it.isDigit() }.trimStart('0')
        return digits.length >= 3 && digits in name.filter { it.isDigit() }
    }
}
