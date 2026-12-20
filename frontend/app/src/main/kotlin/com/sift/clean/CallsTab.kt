package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The Audio tab from the design (sift-clean/preview): call recordings by person. Search by name,
 * a total card, "Most recordings" / "Largest" chips, one ranked row per person with a switch to
 * pick all their recordings, and a person screen listing each recording (date, length, size)
 * with its own switch. Picked recordings go to the trash (or are deleted) from the bar below.
 */
class CallsTab(private val act: Activity) {

    class Person(val key: String, val clips: List<Audio.Clip>) {
        val name: String = if (key == UNKNOWN) "Unknown caller" else key
        val bytes: Long = clips.sumOf { it.size }
    }

    private var people: List<Person> = emptyList()
    private var open: String? = null
    private var query = ""
    private var sortBySize = false
    private val selected = HashSet<String>()
    private var loaded = false

    private lateinit var scroll: ScrollView
    private lateinit var listPage: LinearLayout
    private lateinit var detailPage: LinearLayout
    private lateinit var search: EditText
    private lateinit var sum: TextView
    private lateinit var countChip: TextView
    private lateinit var sizeChip: TextView
    private lateinit var list: LinearLayout
    private lateinit var detailName: TextView
    private lateinit var detailSum: TextView
    private lateinit var detailList: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var barText: TextView

    fun build(): View {
        // Read here, not in the constructor: the activity has no context before onCreate.
        sortBySize = act.getSharedPreferences("clean", Context.MODE_PRIVATE).getString("calls_sort", "count") == "size"
        val root = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(act)
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(16)) }
        scroll.addView(col)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // ---- list of people
        listPage = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        search = EditText(act).apply {
            hint = "Search name"
            textSize = 14f
            setSingleLine(true)
            setTextColor(Ui.INK)
            background = Ui.shape(act, Color.WHITE, 12, Ui.LINE)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnFocusChangeListener { v, f -> v.background = Ui.shape(act, Color.WHITE, 12, if (f) Ui.ACCENT else Ui.LINE) }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { query = s.toString().trim().lowercase(Locale.ROOT); renderList() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        listPage.addView(search, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
        val sumCard = card(listPage)
        sumCard.addView(text("Call recordings", 13f, Ui.MUTED))
        sum = text("Reading recordings…", 22f, Ui.INK, bold = true).apply { setPadding(0, dp(2), 0, 0) }
        sumCard.addView(sum)
        val chips = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(12)) }
        countChip = chip("Most recordings") { setSort(false) }
        sizeChip = chip("Largest") { setSort(true) }
        chips.addView(countChip)
        chips.addView(sizeChip, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) })
        listPage.addView(chips)
        list = card(listPage).apply { setPadding(dp(14), dp(4), dp(14), dp(4)) }
        listPage.addView(Button(act).apply {
            text = "All audio, name folders and more"
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.INK)
            background = Ui.shape(act, Color.WHITE, 12, Ui.LINE)
            stateListAnimator = null
            setOnClickListener {
                act.startActivity(Intent(act, AudioActivity::class.java).putExtra(AudioActivity.EXTRA_KIND, "call_recording"))
            }
        })
        col.addView(listPage)

        // ---- one person
        detailPage = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val devbar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(10)) }
        devbar.addView(text("←", 20f, Ui.INK).apply {
            setPadding(dp(4), dp(4), dp(12), dp(4))
            contentDescription = "Back"
            setOnClickListener { back() }
        })
        detailName = text("", 16f, Ui.INK, bold = true)
        devbar.addView(detailName)
        detailPage.addView(devbar)
        detailSum = text("", 22f, Ui.INK, bold = true)
        card(detailPage).addView(detailSum)
        detailList = card(detailPage).apply { setPadding(dp(16), dp(4), dp(16), dp(4)) }
        col.addView(detailPage)

        // ---- picked recordings
        bar = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(14), dp(8), dp(14), dp(10))
            visibility = View.GONE
        }
        barText = text("", 13f, Ui.MUTED)
        bar.addView(barText)
        val btns = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(barButton("Move to trash", true) { confirm(forever = false) }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(4) })
        btns.addView(barButton("Delete forever", false) { confirm(forever = true) }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(4) })
        bar.addView(btns, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        root.addView(View(act).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(MATCH, 1))
        root.addView(bar)
        paintChips()
        return root
    }

    /** Called when the tab is shown: reads call recordings (on the first visit, or again with force). */
    fun load(force: Boolean = false) {
        if (loaded && !force) return
        loaded = true
        if (people.isEmpty()) sum.text = "Reading recordings…"
        Thread {
            val clips = try { Audio.scan(act).clips.filter { it.kind == "call_recording" } } catch (_: Exception) { emptyList() }
            act.runOnUiThread { show(clips) }
        }.start()
    }

    /** Back closes a person's screen first. True when it did. */
    fun back(): Boolean {
        if (open == null) return false
        open = null
        detailPage.visibility = View.GONE
        listPage.visibility = View.VISIBLE
        renderList()
        scroll.scrollTo(0, 0)
        return true
    }

    // --------------------------------------------------------------- data

    private fun show(clips: List<Audio.Clip>) {
        // One person per contact; a number seen with a name anywhere joins that name.
        val nameOf = HashMap<String, String>()
        for (c in clips) if (c.number != null && c.contact != null) nameOf.putIfAbsent(c.number, c.contact)
        people = clips.groupBy { c -> c.contact ?: c.number?.let { nameOf[it] ?: it } ?: UNKNOWN }
            .map { (k, v) -> Person(k, v.sortedByDescending { it.at }) }
        selected.retainAll(clips.map { it.path }.toSet())
        sum.text = "${Ui.count(clips.size, "recording")}, ${Ui.size(clips.sumOf { it.size })}"
        if (open != null && people.none { it.key == open }) back()
        if (open != null) openPerson(open!!) else renderList()
        barChanged()
    }

    private fun setSort(size: Boolean) {
        sortBySize = size
        act.getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putString("calls_sort", if (size) "size" else "count").apply()
        paintChips()
        renderList()
    }

    private fun paintChips() {
        for ((c, on) in listOf(countChip to !sortBySize, sizeChip to sortBySize)) {
            c.background = Ui.shape(act, if (on) Ui.SOFT else Color.WHITE, 999, if (on) Ui.ACCENT else Ui.LINE)
            c.setTextColor(if (on) Ui.ACCENT else Ui.INK)
            c.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    // ---------------------------------------------------------------- list

    private fun renderList() {
        list.removeAllViews()
        val rows = people.filter { query.isEmpty() || it.name.lowercase(Locale.ROOT).contains(query) || it.clips.any { c -> c.number?.contains(query) == true } }
            .sortedWith(if (sortBySize) compareByDescending<Person> { it.bytes }.thenByDescending { it.clips.size } else compareByDescending<Person> { it.clips.size }.thenByDescending { it.bytes })
        if (rows.isEmpty()) {
            list.addView(text(
                when {
                    query.isNotEmpty() -> "No match"
                    people.isEmpty() && sum.text.startsWith("Reading") -> "…"
                    else -> "No call recordings on this phone.\nTurn on call recording in the Phone app; new recordings show up here."
                }, 14f, Ui.MUTED,
            ).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, dp(18)) }, LinearLayout.LayoutParams(MATCH, WRAP))
            return
        }
        rows.forEachIndexed { i, p ->
            if (i > 0) list.addView(View(act).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(MATCH, 1))
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(12))
                setOnClickListener { openPerson(p.key) }
            }
            row.addView(text("${i + 1}", 12f, Ui.ACCENT, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.shape(act, Ui.SOFT, 999)
            }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(10) })
            row.addView(text(p.name, 14f, Ui.INK, bold = true).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                fontFeatureSettings = "tnum"
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            val meta = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
            meta.addView(text(Ui.size(p.bytes), 14f, Ui.INK, bold = true).apply { gravity = Gravity.END })
            meta.addView(text(Ui.count(p.clips.size, "recording"), 13f, Ui.MUTED).apply { gravity = Gravity.END })
            row.addView(meta, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(10); rightMargin = dp(10) })
            val sw = Toggle(act).apply {
                checked = p.clips.all { it.path in selected }
                contentDescription = "Clean ${p.name}"
                onChange = { on ->
                    if (on) p.clips.forEach { selected.add(it.path) } else p.clips.forEach { selected.remove(it.path) }
                    barChanged()
                }
            }
            row.addView(sw)
            list.addView(row)
        }
    }

    // -------------------------------------------------------------- person

    private fun openPerson(key: String) {
        val p = people.firstOrNull { it.key == key } ?: return
        open = key
        detailName.text = p.name
        detailSum.text = "${Ui.count(p.clips.size, "recording")}, ${Ui.size(p.bytes)}"
        detailList.removeAllViews()
        val fmt = SimpleDateFormat("MMM d, h:mm a", Locale.US)
        p.clips.forEachIndexed { i, c ->
            if (i > 0) detailList.addView(View(act).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(MATCH, 1))
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(12))
            }
            val t = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            t.addView(text(fmt.format(Date(c.at)), 14f, Ui.INK).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            val extra = listOfNotNull(Audio.duration(c.durationMs), c.direction, c.number?.takeIf { p.name != it })
            t.addView(text(extra.joinToString("  •  "), 12f, Ui.MUTED).apply { fontFeatureSettings = "tnum" })
            row.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
            row.addView(text(Ui.size(c.size), 14f, Ui.INK, bold = true), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(10); rightMargin = dp(10) })
            val sw = Toggle(act).apply {
                checked = c.path in selected
                contentDescription = "Select recording"
                onChange = { on -> if (on) selected.add(c.path) else selected.remove(c.path); barChanged() }
            }
            row.addView(sw)
            // Tap the row to listen.
            t.setOnClickListener { play(c) }
            detailList.addView(row)
        }
        listPage.visibility = View.GONE
        detailPage.visibility = View.VISIBLE
        scroll.scrollTo(0, 0)
    }

    private fun play(c: Audio.Clip) {
        val uri = Audio.uri(c) ?: run { toast("Open it from the Files app: ${c.name}"); return }
        try {
            act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) { toast("No app to play this recording") }
    }

    // ------------------------------------------------------------ remove

    private fun picked(): List<Audio.Clip> = people.flatMap { it.clips }.filter { it.path in selected }

    private fun barChanged() {
        val sel = picked()
        bar.visibility = if (sel.isEmpty()) View.GONE else View.VISIBLE
        barText.text = "${Ui.count(sel.size, "recording")} picked  •  ${Ui.size(sel.sumOf { it.size })}"
    }

    private fun confirm(forever: Boolean) {
        val sel = picked()
        if (sel.isEmpty()) return
        val size = Ui.size(sel.sumOf { it.size })
        AlertDialog.Builder(act)
            .setTitle(if (forever) "Delete ${Ui.count(sel.size, "recording")} forever?" else "Move ${Ui.count(sel.size, "recording")} to trash?")
            .setMessage(if (forever) "$size will be deleted from the phone. This cannot be undone." else "$size goes to the Trash tab, where it can be brought back for 7 days.")
            .setPositiveButton(if (forever) "Delete forever" else "Move to trash") { _, _ ->
                Thread {
                    val msg = try { if (forever) Audio.deleteForever(act, sel) else Audio.moveToTrash(act, sel) } catch (e: Exception) { "ERROR ${e.message}" }
                    CleanLog.add(msg)
                    act.runOnUiThread {
                        toast(msg.substringAfter(": "))
                        selected.clear()
                        barChanged()
                        load(force = true)
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------- UI bits

    private fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.shape(act, Ui.CARD, 18, Ui.LINE)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        parent.addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
        return c
    }

    private fun chip(label: String, onClick: () -> Unit) = text(label, 13f, Ui.INK).apply {
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
    }

    private fun barButton(label: String, primary: Boolean, action: () -> Unit) = Button(act).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.WHITE else Ui.BAD)
        background = if (primary) Ui.shape(act, Ui.ACCENT, 12) else Ui.shape(act, Color.WHITE, 12, Ui.LINE)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(act).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(v: Int) = Ui.dp(act, v)
    private fun toast(msg: String) = Toast.makeText(act, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val UNKNOWN = "\u0000unknown"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
