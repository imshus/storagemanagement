package com.sift.clean

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Which AI categories get moved to trash, and the safety limits around that. */
object Rules {
    /** Categories the user may choose to clean, with their screen names. */
    val TRASHABLE: Map<String, String> = linkedMapOf(
        "wishes_greeting" to "Wishes / good morning",
        "god_religious" to "God / religious",
        "festival" to "Festival greetings",
        "meme_forward" to "Memes / forwards",
        "screenshot" to "Screenshots",
        "food" to "Food photos",
        "nature" to "Nature photos",
        "other" to "Other",
    )

    /** Cleaned automatically unless the user switches a kind off. */
    val AUTO = listOf("wishes_greeting", "god_religious", "meme_forward", "festival", "food", "nature")

    /** Photos taken with the phone's camera (by folder, not by the AI). The automatic clean never takes them; a person can delete them. */
    const val CAMERA = "camera"
    const val SCREENSHOT = "screenshot"

    /** If the AI thinks an image might be one of these, it is never moved, whatever the rules say. */
    val PROTECTED = listOf("id_card", "document", "person_photo")
    val PROTECTED_NAMES = mapOf(CAMERA to "Camera", "id_card" to "ID cards", "document" to "Documents", "person_photo" to "Personal photos")
    const val PROTECT_AT = 0.5

    /** No rule can move an image the AI is less sure about than this. */
    const val MIN_CONF_FLOOR = 0.7

    private val DEFAULT = AUTO.map { Rule(it, 0.9) }

    data class Rule(val category: String, val minConf: Double)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)

    fun load(ctx: Context): List<Rule> {
        val s = prefs(ctx).getString("rules_json", null) ?: return DEFAULT
        return try { fromJson(JSONArray(s)) } catch (_: Exception) { DEFAULT }
    }

    fun save(ctx: Context, rules: List<Rule>) {
        prefs(ctx).edit().putString("rules_json", toJson(rules).toString()).apply()
    }

    /**
     * Once per phone: switches the AUTO kinds on, test mode off, and a daily clean at 2:00 AM when
     * nothing is scheduled. Kinds the user already cleans stay on. Returns true the first time.
     */
    fun setUpAuto(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (p.getBoolean("auto_clean_set", false)) return false
        val conf = load(ctx).firstOrNull()?.minConf ?: 0.9
        val kinds = TRASHABLE.keys.filter { k -> k in AUTO || load(ctx).any { it.category == k } }
        save(ctx, kinds.map { Rule(it, conf) })
        setDryRun(ctx, false)
        if (Scheduler.freq(ctx) == Scheduler.Freq.OFF) Scheduler.plan(ctx, Scheduler.Freq.DAILY)
        p.edit().putBoolean("auto_clean_set", true).apply()
        return true
    }

    // ------------------------------------------------ audio and documents

    /** Files newer than this are left for the next clean, so nothing goes the day it arrives. */
    const val FILE_MIN_AGE_MS = 24L * 3600 * 1000

    /** Audio and document kinds the user switched on for the automatic clean. None at first. */
    fun fileKinds(ctx: Context): Set<String> = prefs(ctx).getStringSet("auto_file_kinds", null)?.toSet() ?: emptySet()

    fun setFileKind(ctx: Context, kind: String, on: Boolean) {
        val now = fileKinds(ctx)
        prefs(ctx).edit().putStringSet("auto_file_kinds", if (on) now + kind else now - kind).apply()
    }

    /** Audio and documents restored from the trash: never moved again by the automatic clean. */
    fun keptFiles(ctx: Context): Set<String> = prefs(ctx).getStringSet("kept_files", null)?.toSet() ?: emptySet()

    fun keepFiles(ctx: Context, paths: Collection<String>) {
        if (paths.isNotEmpty()) prefs(ctx).edit().putStringSet("kept_files", keptFiles(ctx) + paths).apply()
    }

    /** The user agreed that new documents are read by the AI before each cleanup. */
    fun docsAtNight(ctx: Context): Boolean = prefs(ctx).getBoolean("docs_at_night", false)

    fun setDocsAtNight(ctx: Context) = prefs(ctx).edit().putBoolean("docs_at_night", true).apply()

    /** Fingerprints of photos that could not be opened, so the AI never gets them. */
    fun unreadable(ctx: Context): Set<String> = prefs(ctx).getStringSet("unreadable", null)?.toSet() ?: emptySet()

    fun addUnreadable(ctx: Context, hashes: Collection<String>) {
        if (hashes.isNotEmpty()) prefs(ctx).edit().putStringSet("unreadable", unreadable(ctx) + hashes).apply()
    }

    /** May the automatic clean move this audio file or document? Important documents always stay. */
    fun mayMoveFile(kind: String, on: Set<String>, important: Boolean, ageMs: Long, kept: Boolean): Boolean =
        kind in on && !important && !kept && ageMs >= FILE_MIN_AGE_MS

    /** CAMERA or SCREENSHOT from where the file is saved, else null (the AI decides). */
    fun folderKind(path: String): String? {
        val parts = path.lowercase(Locale.ROOT).split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val dirs = parts.dropLast(1)
        val dcim = dirs.indexOf("dcim")
        val sub = if (dcim >= 0) dirs.getOrNull(dcim + 1) else null
        val camera = "camera" in dirs || (dcim >= 0 && (sub == null || sub.startsWith("camera") || sub == "opencamera" || CAMERA_ROLL.matches(sub)))
        val shot = parts.last().startsWith("screenshot") || dirs.any { it.contains("screenshot") || it == "screen captures" }
        return when {
            "camera" in dirs -> CAMERA
            shot -> SCREENSHOT
            camera -> CAMERA
            else -> null
        }
    }

    /** DCIM/100ANDRO, DCIM/100MEDIA, DCIM/101APPLE ... */
    private val CAMERA_ROLL = Regex("""\d{3}[a-z0-9_]+""")

    /** On only when the user turns it on in Settings. */
    fun dryRun(ctx: Context): Boolean = prefs(ctx).getBoolean("dry_run", false)

    fun setDryRun(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("dry_run", on).apply()
    }

    fun toJson(rules: List<Rule>): JSONArray {
        val a = JSONArray()
        for (r in rules) {
            a.put(JSONObject().put("category", r.category).put("action", "trash").put("min_conf", r.minConf))
        }
        return a
    }

    fun fromJson(a: JSONArray): List<Rule> {
        val out = ArrayList<Rule>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val cat = o.optString("category")
            if (cat in TRASHABLE && o.optString("action") == "trash") {
                out.add(Rule(cat, o.optDouble("min_conf", 0.9).coerceIn(MIN_CONF_FLOOR, 1.0)))
            }
        }
        return out
    }

    /** The photo's main cleanable kind: the trashable kind the AI scored highest. */
    fun mainKind(scores: Map<String, Double>): String =
        TRASHABLE.keys.maxByOrNull { scores[it] ?: 0.0 } ?: "other"

    /**
     * The rule category that sends this image to trash, or null to keep it.
     * Each photo has one main kind, so it is counted (and cleaned) under one switch only:
     * the counts on Home add up to "Ready to clean".
     */
    fun match(label: LabelStore.Label, rules: List<Rule>, folder: String? = null): String? {
        if (folder == CAMERA) return null
        if (PROTECTED.any { (label.scores[it] ?: 0.0) >= PROTECT_AT }) return null
        if (folder == SCREENSHOT) return if (rules.any { it.category == SCREENSHOT }) SCREENSHOT else null
        val kind = mainKind(label.scores)
        val rule = rules.firstOrNull { it.category == kind } ?: return null
        return if ((label.scores[kind] ?: 0.0) >= maxOf(rule.minConf, MIN_CONF_FLOOR)) kind else null
    }
}
