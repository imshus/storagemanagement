package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Every photo on the phone, with its kind, confidence, caption and the text the AI read in it (once
 * it has). Filter by kind or search the text. Tap a photo to see it large, swipe it to the left to
 * move it to the trash, tick photos for the buttons below, or move all that are shown.
 */
class PhotosActivity : Activity() {

    companion object {
        const val EXTRA_GROUP = "group"
    }

    private val ink get() = Ui.INK
    private val muted get() = Ui.MUTED
    private val line get() = Ui.LINE
    private val accent get() = Ui.ACCENT
    private val bad get() = Ui.BAD
    private val good get() = Ui.GOOD

    private var all: List<Engine.Pick> = emptyList()
    private var shown: List<Engine.Pick> = emptyList()
    private val selected = HashSet<Long>()
    private var groups: List<String?> = listOf(null)

    private lateinit var status: TextView
    private lateinit var search: EditText
    private lateinit var kindSpinner: Spinner
    private lateinit var list: ListView
    private lateinit var trashBtn: Button
    private lateinit var foreverBtn: Button
    private val adapter = PhotoAdapter()

    private var wantGroup: String? = null
    /** Why the photos could not be read; null when they were. */
    private var problem: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        wantGroup = intent.getStringExtra(EXTRA_GROUP)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        head.addView(Ui.header(this, text("Photos", 24f, ink, bold = true)))
        status = text("Loading…", 13f, muted).also { head.addView(it) }
        status.setOnClickListener { if (problem != null) load() }

        search = EditText(this).apply {
            hint = "Search file name, caption or text in the photo"
            textSize = 14f
            setSingleLine(true)
            background = shape(Ui.CARD, 14, line)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = applyFilter()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        head.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        kindSpinner = Spinner(this)
        head.addView(kindSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })


        val selBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        selBar.addView(button("Select all shown", false) { shown.forEach { if (!it.isCamera) selected.add(it.id) }; selectionChanged() }, weight())
        selBar.addView(button("Clear selection", false) { selected.clear(); selectionChanged() }, weight())
        head.addView(selBar)
        root.addView(head)

        list = ListView(this).apply {
            adapter = this@PhotosActivity.adapter
            divider = null
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
            setBackgroundColor(Ui.CARD)
        }
        trashBtn = button("Move to trash", true) { confirmTrash() }.also { bottom.addView(it, weight()) }
        foreverBtn = button("Delete forever", true) { confirmForever() }.apply {
            background = shape(Ui.BAD_FILL, 16, null)
        }.also { bottom.addView(it, weight()) }
        root.addView(cloudBtn)
        root.addView(bottom)

        setContentView(root)
        bin.tip()
        load()
    }

    override fun onResume() {
        super.onResume()
        val gone = ViewerActivity.takeGone()
        if (gone.isEmpty()) return
        all = all.filter { it.path !in gone }
        applyFilter()
        list.postDelayed({ if (!isDestroyed) load() }, 1500)
    }

    private val bin by lazy { Bin.on(this) }

    /** Swiped away: to the trash, with Undo. */
    private fun remove(p: Engine.Pick) {
        val before = all
        bin.delete(Stock.ofPhoto(p), "Photos", gone = { selected.remove(p.id); all = all.filter { it.path != p.path }; applyFilter() }, back = { all = Bin.with(all, before, p) { it.path }; applyFilter() })
    }

    /** The photo on the whole screen; swipe goes through the photos shown here. */
    private fun view(p: Engine.Pick) = ViewerActivity.open(this, shown.map { Stock.ofPhoto(it) }, shown.indexOf(p), "Photos")

    // ------------------------------------------------------------- data

    private fun load() {
        status.text = "Loading…"
        Thread {
            var error: String? = null
            val items = try { Engine.catalog(this).second } catch (e: Exception) {
                CleanLog.add("PHOTOS: ${e.javaClass.simpleName}: ${e.message}")
                error = "The photos could not be read (${e.message ?: e.javaClass.simpleName}). Tap here to try again."
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                problem = error
                if (error != null && all.isNotEmpty()) return@runOnUiThread selectionChanged() // keep what is on screen
                all = items
                selected.retainAll(items.map { it.id }.toSet())
                // Only kinds with photos, the most space first; the one that was opened stays even when it is empty now.
                val sizes = HashMap(items.groupBy { it.group }.mapValues { (_, l) -> l.sumOf { it.size } })
                wantGroup?.let { sizes.putIfAbsent(it, 0L) }
                val kinds = sizes.keys.sortedByDescending { sizes[it] }
                groups = listOf<String?>(null) + kinds
                val names = listOf("All kinds (${Ui.size(items.sumOf { it.size })})") + kinds.map { k -> "${Engine.kindName(k)} (${Ui.size(sizes[k] ?: 0L)})" }
                kindSpinner.onItemSelectedListener = null
                kindSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
                kindSpinner.setSelection(groups.indexOf(wantGroup).coerceAtLeast(0), false)
                kindSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        wantGroup = groups[pos]
                        applyFilter()
                    }
                    override fun onNothingSelected(p: AdapterView<*>?) {}
                }
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase(Locale.ROOT)
        val kind = wantGroup
        shown = all.filter { p ->
            (kind == null || p.group == kind) &&
                (q.isEmpty() || p.name.lowercase(Locale.ROOT).contains(q) ||
                    p.caption.lowercase(Locale.ROOT).contains(q) || p.ocr.lowercase(Locale.ROOT).contains(q))
        }.sortedByDescending { it.size }
        adapter.notifyDataSetChanged()
        selectionChanged()
    }

    private fun selectedPicks() = all.filter { it.id in selected }

    /** The ticked photos, or all that are shown when none is ticked. Camera photos stay. */
    private fun forTrash() = selectedPicks().ifEmpty { shown.filter { !it.isCamera } }

    private fun toggle(p: Engine.Pick) {
        if (p.isCamera) {
            Toast.makeText(this, "Camera photos are always kept. Swift never deletes them.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!selected.remove(p.id)) selected.add(p.id)
        selectionChanged()
    }

    private val cloudBtn by lazy { Cloud.Button(this, { selectedPicks().map { Stock.ofPhoto(it) } }) { load() } }

    private fun selectionChanged() {
        val sel = selectedPicks()
        status.text = problem ?: ("${Ui.count(shown.size, "photo")} (${mb(shown.sumOf { it.size })})  •  the AI has read ${String.format(Locale.US, "%,d", all.count { it.labeled })} of ${String.format(Locale.US, "%,d", all.size)}" +
            if (sel.isEmpty()) "" else "  •  selected ${sel.size} (${mb(sel.sumOf { it.size })})")
        val move = forTrash()
        trashBtn.text = if (sel.isEmpty()) "Move all to trash (${move.size})" else "Move to trash (${sel.size})"
        foreverBtn.text = "Delete forever (${sel.size})"
        cloudBtn.update()
        val on = sel.isNotEmpty()
        trashBtn.isEnabled = move.isNotEmpty()
        foreverBtn.isEnabled = on
        trashBtn.alpha = if (move.isNotEmpty()) 1f else 0.5f
        foreverBtn.alpha = if (on) 1f else 0.5f
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------ delete

    private fun warning(sel: List<Engine.Pick>): String {
        val prot = sel.count { it.isProtected }
        val unread = sel.count { !it.labeled }
        return (if (prot == 0) "" else "\n\nWarning: $prot of them look like ID cards, documents or personal photos.") +
            if (unread == 0) "" else "\n\nThe AI has not read $unread of them yet, so Swift cannot tell if they are important."
    }

    private fun confirmTrash() {
        val sel = forTrash()
        if (sel.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Move ${Ui.count(sel.size, "photo")} to trash?")
            .setMessage("${mb(sel.sumOf { it.size })} leaves the gallery. You can restore it from the Trash for 7 days.${warning(sel)}")
            .setPositiveButton("Move to trash") { _, _ -> runDelete(sel, forever = false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmForever() {
        val sel = selectedPicks()
        if (sel.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Delete ${Ui.count(sel.size, "photo")} forever?")
            .setMessage("${mb(sel.sumOf { it.size })} will be deleted from the phone permanently. This cannot be undone.${warning(sel)}")
            .setPositiveButton("Delete forever") { _, _ -> runDelete(sel, forever = true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runDelete(sel: List<Engine.Pick>, forever: Boolean) {
        status.text = "Deleting ${Ui.count(sel.size, "photo")}…"
        trashBtn.isEnabled = false
        foreverBtn.isEnabled = false
        Thread {
            val msg = try {
                if (forever) Engine.deleteForever(this, sel) else Engine.moveToTrash(this, sel)
            } catch (e: Exception) {
                "ERROR ${e.javaClass.simpleName}: ${e.message}"
            }
            CleanLog.add(msg)
            runOnUiThread {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                selected.removeAll(sel.map { it.id }.toSet())
                // MediaStore needs a moment to drop the removed files.
                list.postDelayed({ load() }, 1500)
            }
        }.start()
    }

    private fun details(p: Engine.Pick) {
        val sb = StringBuilder()
        sb.append(p.path).append("\n\n")
        sb.append(String.format(Locale.US, "%s  %.0f%%  •  %s\n", Engine.kindName(p.group), p.conf * 100, mb(p.size)))
        if (p.caption.isNotBlank()) sb.append("\nAI: ").append(p.caption).append('\n')
        sb.append("\nText in photo:\n").append(p.ocr.ifBlank { "(none)" })
        AlertDialog.Builder(this)
            .setTitle(p.name)
            .setMessage(sb.toString())
            .setPositiveButton("Close", null)
            .setNeutralButton("Open photo") { _, _ -> view(p) }
            .show()
    }

    // ------------------------------------------------------------- list

    private class Holder(val check: CheckBox, val img: ImageView, val title: TextView, val sub: TextView, val ocr: TextView)

    private inner class PhotoAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = shown[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? SwipeRow ?: makeRow()
            val h = row.tag as Holder
            val p = shown[position]
            row.bind(p.path, "this photo", Cloud.button(this@PhotosActivity, Stock.ofPhoto(p)), if (p.isCamera || FileGroups.onCard(p.path)) null else ({ remove(p) }))
            row.front.setOnClickListener { view(p) }
            row.front.setOnLongClickListener { details(p); true }
            h.check.isChecked = p.id in selected
            h.check.setOnClickListener { toggle(p) }
            h.check.contentDescription = "Select ${p.name}"
            h.check.visibility = if (p.isCamera) View.INVISIBLE else View.VISIBLE
            h.title.text = p.name
            h.sub.text = String.format(Locale.US, "%s  •  %s%s",
                if (p.isCamera) "Camera, always kept" else if (p.folder != null || !p.labeled) Engine.kindName(p.group) else String.format(Locale.US, "%s %.0f%%", Engine.kindName(p.group), p.conf * 100),
                mb(p.size),
                if (p.caption.isNotBlank()) "\n${p.caption}" else "")
            h.sub.setTextColor(if (p.isProtected) good else muted)
            h.ocr.visibility = if (p.ocr.isBlank()) View.GONE else View.VISIBLE
            h.ocr.text = "“${p.ocr}”"
            Thumbs.into(this@PhotosActivity, h.img, p.path, p.id, dp(72)) {}
            return row
        }

        private fun makeRow(): SwipeRow {
            val r = LinearLayout(this@PhotosActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(10), dp(6))
                background = shape(Ui.CARD, 0, null)
            }
            val check = CheckBox(this@PhotosActivity).apply { isFocusable = false } // focusable, it would stop taps on the row
            r.addView(check)
            val img = ImageView(this@PhotosActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(line)
            }
            r.addView(img, LinearLayout.LayoutParams(dp(72), dp(72)).apply { rightMargin = dp(10) })
            val texts = LinearLayout(this@PhotosActivity).apply { orientation = LinearLayout.VERTICAL }
            val title = text("", 13f, ink, bold = true).apply { setSingleLine(true) }
            val sub = text("", 12f, muted).apply { maxLines = 3 }
            val ocr = text("", 12f, accent).apply { maxLines = 2; setTypeface(typeface, Typeface.ITALIC) }
            texts.addView(title)
            texts.addView(sub)
            texts.addView(ocr)
            r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return SwipeRow(this@PhotosActivity, r).apply { tag = Holder(check, img, title, sub, ocr) }
        }
    }

    // -------------------------------------------------------------- UI bits

    private fun mb(bytes: Long) = Ui.size(bytes)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun weight() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        setMargins(dp(3), dp(4), dp(3), 0)
    }

    private fun shape(fill: Int, radiusDp: Int, stroke: Int?) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, primary: Boolean, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(if (primary) Color.WHITE else ink)
        background = if (primary) Ui.primary(this@PhotosActivity) else shape(Ui.CARD, 16, line)
        stateListAnimator = null
        setOnClickListener { action() }
    }
}
