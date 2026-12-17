package com.sift.clean

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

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

    /** If the AI thinks an image might be one of these, it is never moved, whatever the rules say. */
    val PROTECTED = listOf("id_card", "document", "person_photo")
    val PROTECTED_NAMES = mapOf("id_card" to "ID cards", "document" to "Documents", "person_photo" to "Personal photos")
    const val PROTECT_AT = 0.5

    /** No rule can move an image the AI is less sure about than this. */
    const val MIN_CONF_FLOOR = 0.7

    private val DEFAULT = listOf(Rule("wishes_greeting", 0.9), Rule("god_religious", 0.9))

    data class Rule(val category: String, val minConf: Double)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)

    fun load(ctx: Context): List<Rule> {
        val s = prefs(ctx).getString("rules_json", null) ?: return DEFAULT
        return try { fromJson(JSONArray(s)) } catch (_: Exception) { DEFAULT }
    }

    fun save(ctx: Context, rules: List<Rule>) {
        prefs(ctx).edit().putString("rules_json", toJson(rules).toString()).apply()
    }

    /** Dry run is on until the user has checked the AI's choices in the log. */
    fun dryRun(ctx: Context): Boolean = prefs(ctx).getBoolean("dry_run", true)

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
    fun match(label: LabelStore.Label, rules: List<Rule>): String? {
        if (PROTECTED.any { (label.scores[it] ?: 0.0) >= PROTECT_AT }) return null
        val kind = mainKind(label.scores)
        val rule = rules.firstOrNull { it.category == kind } ?: return null
        return if ((label.scores[kind] ?: 0.0) >= maxOf(rule.minConf, MIN_CONF_FLOOR)) kind else null
    }
}
