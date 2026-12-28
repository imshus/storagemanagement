package com.sift.clean

import android.app.AlertDialog
import android.view.View

/**
 * "Auto delete" at the top of a page: what the scheduled clean does with this part (Photos, WhatsApp
 * videos) or this category (Downloads, one chat), and a way to change it.
 */
class AutoRow(private val host: MainActivity) : Kit(host) {
    private val box = column()
    val view: View get() = box
    private val toggle = Toggle(ctx)
    private val row: Row
    private var key = ""
    private var group: String? = null

    init {
        val l = list(box)
        toggle.contentDescription = "Auto delete"
        toggle.onChange = { on -> if (on) { toggle.checked = false; choose() } else off() }
        row = rowView(badge(R.drawable.ic_clock, Ui.ACCENT, Ui.SOFT), "Auto delete", "", listOf(toggle)) { choose() }
        l.addView(row.root)
        ripple(row.root)
    }

    /** What to do after a change that was made on another page. */
    private var then: () -> Unit = {}

    /** Asks for the age and switches on, for all of one part. */
    fun ask(key: String, done: () -> Unit) { then = done; show(key, null); choose() }
    fun off(key: String, done: () -> Unit) { then = done; show(key, null); save(null) }

    /** The AI kind of the open category, when it is one ("kind:food" is food). */
    private val kind: String? get() = group?.takeIf { it.startsWith("${Groups.KIND}:") }?.substringAfter(':')

    fun show(key: String, group: String?) {
        this.key = key
        this.group = group
        box.visibility = if (possible()) View.VISIBLE else View.GONE
        val s = state()
        toggle.checked = s.rule != null || s.all != null || s.own
        val what = when {
            s.rule != null -> age(s.rule.days)
            s.all != null -> "On for all ${Stock.inText(key)}: ${age(s.all.days).lowercase()}"
            s.own -> "On, at every cleanup"
            else -> return run { row.sub.text = "Off. Tap to clean this by schedule" }
        }
        val next = Scheduler.nextAt(ctx)
        row.sub.text = "$what · " + if (Scheduler.freq(ctx) == Scheduler.Freq.OFF || next <= 0) "Schedule is off" else "next run ${time(next)}"
        row.sub.maxLines = 2
    }

    /** Some categories never go by themselves, so a switch would promise too much. */
    private fun possible(): Boolean {
        val g = group ?: return key in AutoRules.NAMES
        if (key !in AutoRules.NAMES || g == Groups.CARD || g == "${Groups.CHAT}:me" || g == "${Groups.CHAT}:?" || g == "${Groups.FOLDER}:Camera") return false
        return kind.let { it == null || it !in Rules.PROTECTED && it != Rules.CAMERA && it != Engine.UNREAD && it != Engine.UNREADABLE && it != Docs.UNSORTED }
    }

    private class State(val rule: AutoRules.Rule?, /** The rule of the whole part. */ val all: AutoRules.Rule?, /** The switch of this kind on Home or on "by kind". */ val own: Boolean)

    private fun state(): State {
        val rules = Stock.rules(ctx)
        val own = when (key) {
            Stock.PHOTOS -> kind != null && Rules.load(ctx).any { it.category == kind }
            Stock.DOCS -> kind != null && kind in Rules.fileKinds(ctx)
            Stock.CALLS -> "call_recording" in Rules.fileKinds(ctx)
            else -> false
        }
        return State(AutoRules.of(rules, key, group), if (group == null) null else AutoRules.of(rules, key, null), own)
    }

    private fun age(days: Int) = if (days == 0) "As soon as a day old" else "Older than $days days"
    private fun name() = group?.let { "${Stock.fullName(key)}, ${Groups.nameOf(it)}" } ?: Stock.fullName(key)

    private fun choose() {
        val s = host.snap
        val now = state()
        if (now.all != null) {
            AlertDialog.Builder(ctx)
                .setTitle("On for all ${Stock.inText(key)}")
                .setMessage("Auto delete is on for the whole part (${age(now.all.days).lowercase()}), so this category goes too.")
                .setPositiveButton("Keep it on", null)
                .setNegativeButton("Switch off for all") { _, _ -> save(null, whole = true) }.show()
            return
        }
        lateinit var d: AlertDialog
        val body = column().apply { setPadding(dp(24), dp(8), dp(24), 0) }
        for (days in AutoRules.AGES) {
            val go = if (s == null) null else Stock.going(s, key, days, group)
            row(body, null, age(days), if (go == null) null else if (go.isEmpty()) "Nothing that old yet" else "${Ui.count(go.size, "file")} · ${Ui.size(go.sumOf { it.size })} would go now", if (now.rule?.days == days) listOf(icon(R.drawable.ic_check, Ui.ACCENT)) else emptyList()) {
                d.dismiss()
                host.docsAtNight(listOf(key), { save(days) })
            }
        }
        body.addView(text("Always kept: camera files, files you sent, photos of people, ID cards and important papers, and photos or documents the AI has not read yet. Moved files stay in the Trash for 7 days.", 12f, Ui.MUTED), lp(t = 8))
        d = AlertDialog.Builder(ctx).setTitle("Auto delete: ${name()}").setView(android.widget.ScrollView(ctx).apply { addView(body) }).setNegativeButton("Cancel", null)
            .apply { if (now.rule != null || now.own) setNeutralButton("Switch off") { _, _ -> save(null) } }.show()
    }

    private fun off() { if (state().let { it.rule == null && it.all != null }) { toggle.checked = true; choose() } else save(null) }

    /** [days] null = off. [whole]: for all of this part and not only the open category. */
    private fun save(days: Int?, whole: Boolean = false) {
        Stock.saveRules(ctx, AutoRules.choose(Stock.rules(ctx), key, if (whole) null else group, days))
        if (days == null && !whole) {
            val k = kind
            if (key == Stock.PHOTOS && k != null && Rules.load(ctx).any { it.category == k }) host.setKind(k, false)
            if (key == Stock.DOCS && k != null) Rules.setFileKind(ctx, k, false)
            if (key == Stock.CALLS) Rules.setFileKind(ctx, "call_recording", false)
        }
        // The log can be shared, and a category can be the name of a chat.
        CleanLog.add("auto rule: $key${if (group != null && !whole) " (one category)" else ""} ${days?.let { "> $it days" } ?: "off"}")
        Feed.add(ctx, "gear", if (days == null) "Auto delete switched off" else "Auto delete switched on", name() + (days?.let { ", ${age(it).lowercase()}" } ?: ""))
        show(key, group)
        host.home.showCats()
        host.replan()
        then()
        if (days != null) host.needSchedule { show(key, group); then() }
    }
}
