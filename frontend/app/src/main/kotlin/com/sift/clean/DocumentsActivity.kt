package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Documents on the phone, sorted by the AI from the words inside them: bank, bills, IDs, tax,
 * medical, study, forwards... Search title, summary or file name; open, see what the AI says,
 * tick and remove. "Sort with AI" reads the files not sorted yet.
 */
class DocumentsActivity : Activity() {

    companion object {
        const val EXTRA_KIND = "kind"
        const val EXTRA_SORT = "sort"
    }

    private var all: List<Docs.Item> = emptyList()
    private var shown: List<Docs.Item> = emptyList()
    private val selected = HashSet<String>()
    private var kinds: List<String?> = listOf(null)
    private var wantKind: String? = null
    private var progress: String? = null

    private lateinit var status: TextView
    private lateinit var sortBtn: Button
    private lateinit var search: EditText
    private lateinit var kindSpinner: Spinner
    private lateinit var sortSpinner: Spinner
    private var sortMode = 0
    private val sorts = listOf("Newest first", "Oldest first", "Biggest first", "Smallest first", "Name A to Z", "Name Z to A", "Safe to delete first")
    private lateinit var list: ListView
    private lateinit var emptyText: TextView
    private lateinit var trashBtn: Button
    private lateinit var foreverBtn: Button
    private val adapter = DocAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        wantKind = intent.getStringExtra(EXTRA_KIND)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(Ui.header(this, text("Documents", 24f, Ui.INK, bold = true)), LinearLayout.LayoutParams(0, WRAP, 1f))
        sortBtn = button("Sort with AI", true) { sortNow() }
        titleRow.addView(sortBtn)
        head.addView(titleRow)
        status = text("Looking for documents…", 13f, Ui.MUTED).also { head.addView(it) }
        search = EditText(this).apply {
            hint = "Search title, summary or file name"
            textSize = 14f
            setSingleLine(true)
            background = Ui.shape(this@DocumentsActivity, Ui.CARD, 14, Ui.LINE)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = applyFilter()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        head.addView(search, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        kindSpinner = Spinner(this)
        head.addView(kindSpinner, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        sortMode = getSharedPreferences("clean", Context.MODE_PRIVATE).getInt("doc_order", 2).coerceIn(0, sorts.size - 1)
        sortSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@DocumentsActivity, android.R.layout.simple_spinner_dropdown_item, sorts.map { "Sort: $it" })
            setSelection(sortMode, false)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    sortMode = pos
                    getSharedPreferences("clean", Context.MODE_PRIVATE).edit().putInt("doc_order", pos).apply()
                    applyFilter()
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        head.addView(sortSpinner, LinearLayout.LayoutParams(MATCH, WRAP))
        val selBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        selBar.addView(button("Select all shown", false) { shown.forEach { selected.add(it.doc.path) }; selectionChanged() }, weight())
        selBar.addView(button("Clear selection", false) { selected.clear(); selectionChanged() }, weight())
        head.addView(selBar)
        root.addView(head)

        emptyText = text("", 14f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(32), dp(24), dp(32))
            visibility = View.GONE
        }
        root.addView(emptyText, LinearLayout.LayoutParams(MATCH, WRAP))
        list = ListView(this).apply {
            adapter = this@DocumentsActivity.adapter
            divider = null
        }
        root.addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
            setBackgroundColor(Ui.CARD)
        }
        trashBtn = button("Move to trash", true) { confirmTrash() }.also { bottom.addView(it, weight()) }
        foreverBtn = button("Delete forever", true) { confirmForever() }.apply {
            background = Ui.shape(this@DocumentsActivity, Ui.BAD_FILL, 16)
        }.also { bottom.addView(it, weight()) }
        root.addView(cloudBtn)
        root.addView(bottom)

        setContentView(root)
        bin.tip()
        load()
        if (intent.getBooleanExtra(EXTRA_SORT, false) && !Docs.isRunning()) sortNow()
    }

    override fun onResume() {
        super.onResume()
        val gone = ViewerActivity.takeGone()
        if (gone.isEmpty()) return
        show(all.filter { it.doc.path !in gone })
        list.postDelayed({ if (!isDestroyed) load() }, 1500)
    }

    private val bin by lazy { Bin.on(this) }

    /** Swiped away: to the trash, with Undo. */
    private fun remove(d: Docs.Item) {
        if (Docs.isRunning()) { adapter.notifyDataSetChanged(); return toast("Wait until sorting is done, or tap Stop") }
        val before = all
        bin.delete(Stock.ofDoc(d), "Documents", gone = { selected.remove(d.doc.path); show(all.filter { it.doc.path != d.doc.path }) }, back = { show(Bin.with(all, before, d) { it.doc.path }) })
    }

    /** The document on the whole screen; swipe goes through the documents shown here. */
    private fun view(it: Docs.Item) = ViewerActivity.open(this, shown.map { d -> Stock.ofDoc(d) }, shown.indexOf(it), "Documents")

    // ------------------------------------------------------------- data

    private fun load() {
        Thread {
            val items = try { Docs.items(this, Docs.scan(this)).filter { it.doc.file.isFile } } catch (e: Exception) { CleanLog.add("DOCS: ${e.javaClass.simpleName}: ${e.message}"); all }
            runOnUiThread { if (!isDestroyed) show(items) }
        }.start()
    }

    private fun show(items: List<Docs.Item>) {
        all = items
        selected.retainAll(all.map { it.doc.path }.toSet())
        val sizes = all.groupBy { it.kind }.mapValues { (_, l) -> l.sumOf { it.doc.size } }
        // Only kinds with files, the most storage first; the one that was opened stays even when it is empty now.
        val ordered = (Docs.KINDS.keys + Docs.UNSORTED).filter { it in sizes || it == wantKind }.sortedByDescending { if (it == Docs.UNSORTED) -1L else sizes[it] ?: 0L }
        kinds = listOf<String?>(null) + ordered
        val labels = listOf("All documents (${Ui.size(all.sumOf { it.doc.size })})") +
            ordered.map { "${if (it == Docs.UNSORTED) "Not sorted yet" else Docs.KINDS[it]} (${Ui.size(sizes[it] ?: 0L)})" }
        kindSpinner.onItemSelectedListener = null
        kindSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        kindSpinner.setSelection(kinds.indexOf(wantKind).coerceAtLeast(0), false)
        kindSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                wantKind = kinds[pos]
                applyFilter()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        applyFilter()
    }

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase(Locale.ROOT)
        shown = sorted(all).filter { it ->
            (wantKind == null || it.kind == wantKind) &&
                (q.isEmpty() || it.doc.name.lowercase(Locale.ROOT).contains(q) ||
                    it.title.lowercase(Locale.ROOT).contains(q) ||
                    (it.label?.summary?.lowercase(Locale.ROOT)?.contains(q) ?: false))
        }
        emptyText.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        val unsorted = all.count { it.label == null }
        emptyText.text = when {
            q.isNotEmpty() -> "Nothing matches \"$q\"."
            all.isEmpty() -> "No documents found. Allow 'All files access' in Settings."
            wantKind == Docs.UNSORTED -> "Every document is sorted."
            wantKind != null && unsorted > 0 -> "None yet. $unsorted documents are not sorted: tap Sort with AI."
            wantKind != null -> "No ${Docs.KINDS[wantKind]?.lowercase(Locale.ROOT)} on this phone."
            else -> "No documents."
        }
        adapter.notifyDataSetChanged()
        selectionChanged()
    }

    private fun sorted(l: List<Docs.Item>): List<Docs.Item> = when (sortMode) {
        1 -> l.sortedBy { it.doc.modified }
        2 -> l.sortedByDescending { it.doc.size }
        3 -> l.sortedBy { it.doc.size }
        4 -> l.sortedBy { it.title.lowercase(Locale.ROOT) }
        5 -> l.sortedByDescending { it.title.lowercase(Locale.ROOT) }
        6 -> l.sortedByDescending { it.label?.junk ?: -1.0 }
        else -> l.sortedByDescending { it.doc.modified }
    }

    private fun selectedItems() = all.filter { it.doc.path in selected }

    /** The ticked documents, or all that are shown when none is ticked. */
    private fun forTrash() = selectedItems().ifEmpty { shown.filter { !FileGroups.onCard(it.doc.path) } }

    private fun toggle(it: Docs.Item) {
        if (!selected.remove(it.doc.path)) selected.add(it.doc.path)
        selectionChanged()
    }

    private val cloudBtn by lazy { Cloud.Button(this, { all.filter { it.doc.path in selected }.map { Stock.ofDoc(it) } }) { load() } }

    private fun selectionChanged() {
        val sel = selectedItems()
        val unsorted = all.count { it.label == null }
        status.text = progress ?: (
            "${Ui.count(shown.size, "file")}  •  ${Ui.size(shown.sumOf { it.doc.size })}" +
                (if (unsorted > 0) "  •  $unsorted not sorted" else "") +
                "  •  selected ${sel.size} (${Ui.size(sel.sumOf { it.doc.size })})"
            )
        val move = forTrash()
        trashBtn.text = if (sel.isEmpty()) "Move all to trash (${move.size})" else "Move to trash (${sel.size})"
        foreverBtn.text = "Delete forever (${sel.size})"
        cloudBtn.update()
        val on = sel.isNotEmpty() && !Docs.isRunning()
        trashBtn.isEnabled = move.isNotEmpty() && !Docs.isRunning()
        foreverBtn.isEnabled = on
        trashBtn.alpha = if (trashBtn.isEnabled) 1f else 0.5f
        foreverBtn.alpha = if (on) 1f else 0.5f
        sortBtn.text = if (Docs.isRunning()) "Stop" else "Sort with AI"
        sortBtn.background = if (Docs.isRunning()) Ui.shape(this, Ui.BAD_FILL, 16) else Ui.primary(this)
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------- sort

    private fun sortNow() {
        if (Docs.isRunning()) {
            Docs.cancel()
            progress = "Stopping after the upload in progress…"
            selectionChanged()
            return
        }
        progress = "Starting…"
        Thread {
            val r = try {
                Docs.sortAll(this) { msg -> runOnUiThread { progress = msg; selectionChanged() } }
            } catch (e: Exception) {
                Docs.SortResult(0, 0, 0, 0, false, "${e.javaClass.simpleName}: ${e.message}")
            }
            val items = try { Docs.items(this, Docs.scan(this)) } catch (_: Exception) { all }
            runOnUiThread {
                progress = null
                show(items)
                toast(
                    when {
                        r.error != null -> "Could not sort: ${r.error}"
                        r.stopped -> "Stopped. ${r.sorted} sorted this time."
                        else -> "Done: ${r.sorted} sorted now, ${r.fromCache} already known" + if (r.failed > 0) ", ${r.failed} failed" else ""
                    },
                )
            }
        }.start()
        selectionChanged()
    }

    // ------------------------------------------------------------ details

    private fun details(it: Docs.Item) {
        val d = it.doc
        val l = it.label
        val sb = StringBuilder()
        if (l != null) {
            sb.append("Kind: ").append(Docs.KINDS[l.kind]).append(" (${(l.confidence * 100).toInt()}% sure)\n")
            if (l.summary.isNotBlank()) sb.append('\n').append(l.summary).append("\n\n")
            if (l.language.isNotBlank()) sb.append("Language: ").append(l.language).append('\n')
            sb.append("Important record: ").append(if (l.important) "yes" else "no").append('\n')
            sb.append("Private details inside: ").append(if (l.sensitive) "yes" else "no").append('\n')
            sb.append("Safe to delete: ").append("${(l.junk * 100).toInt()}%").append('\n')
            sb.append("AI read: ").append(
                when (l.source) {
                    "text" -> "the words in the file"
                    "image" -> "a picture of page 1 (scanned)"
                    "name" -> "only the file name"
                    else -> l.source
                },
            ).append('\n')
        } else {
            sb.append("Not sorted by the AI yet. Tap Sort with AI.\n")
        }
        sb.append("\nFile: ").append(d.name).append('\n')
        sb.append("Size: ").append(Ui.size(d.size)).append("  •  ").append(d.ext.uppercase(Locale.ROOT)).append('\n')
        sb.append("Date: ").append(whenText(d.modified)).append('\n')
        sb.append("\n").append(d.path)
        AlertDialog.Builder(this)
            .setTitle(it.title)
            .setMessage(sb.toString())
            .setPositiveButton("Open") { _, _ -> view(it) }
            .setNegativeButton("Close", null)
            .show()
    }

    // ------------------------------------------------------------- remove

    private fun warning(sel: List<Docs.Item>): String {
        val important = sel.count { it.label?.important == true }
        val sensitive = sel.count { it.label?.sensitive == true }
        val parts = ArrayList<String>()
        if (important > 0) parts.add("$important look like important records (ID, bank, tax, medical…)")
        if (sensitive > 0) parts.add("$sensitive have private details")
        val unread = sel.count { it.label == null }
        if (unread > 0) parts.add("the AI has not read $unread of them, so they may be important")
        return if (parts.isEmpty()) "" else "\n\nCareful: " + parts.joinToString("; ") + "."
    }

    private fun confirmTrash() {
        val sel = forTrash()
        if (sel.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Move ${Ui.count(sel.size, "file")} to trash?")
            .setMessage("${Ui.size(sel.sumOf { it.doc.size })} goes to the Trash. You can restore it for 7 days." + warning(sel))
            .setPositiveButton("Move to trash") { _, _ -> runRemove(sel, forever = false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmForever() {
        val sel = selectedItems()
        if (sel.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Delete ${Ui.count(sel.size, "file")} forever?")
            .setMessage("${Ui.size(sel.sumOf { it.doc.size })} will be deleted from the phone. This cannot be undone." + warning(sel))
            .setPositiveButton("Delete forever") { _, _ -> runRemove(sel, forever = true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runRemove(sel: List<Docs.Item>, forever: Boolean) {
        status.text = "Removing ${Ui.count(sel.size, "file")}…"
        trashBtn.isEnabled = false
        foreverBtn.isEnabled = false
        Thread {
            val msg = try {
                if (forever) Docs.deleteForever(this, sel) else Docs.moveToTrash(this, sel)
            } catch (e: Exception) {
                "ERROR ${e.javaClass.simpleName}: ${e.message}"
            }
            CleanLog.add(msg)
            runOnUiThread {
                toast(msg)
                selected.removeAll(sel.map { it.doc.path }.toSet())
                list.postDelayed({ load() }, 1200)
            }
        }.start()
    }

    // ------------------------------------------------------------- list

    private class Holder(val check: CheckBox, val badge: TextView, val img: ImageView, val title: TextView, val sub: TextView, val third: TextView)

    private inner class DocAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? SwipeRow ?: makeRow()
            val h = row.tag as Holder
            val item = shown[position]
            val d = item.doc
            row.bind(d.path, d.name, Cloud.button(this@DocumentsActivity, Stock.ofDoc(item)), if (FileGroups.onCard(d.path)) null else ({ remove(item) }))
            row.front.setOnClickListener { view(item) }
            row.front.setOnLongClickListener { details(item); true }
            h.check.isChecked = d.path in selected
            h.check.setOnClickListener { toggle(item) }
            h.check.contentDescription = "Select ${d.name}"
            h.badge.text = d.ext.uppercase(Locale.ROOT).take(4)
            h.badge.background = Ui.shape(this@DocumentsActivity, badgeColor(d.ext), 10)
            // Page 1 of a PDF as a small picture; the file type for the others.
            Thumbs.into(this@DocumentsActivity, h.img, d.path, d.id, dp(48)) { there -> h.img.visibility = if (there) View.VISIBLE else View.INVISIBLE }
            h.title.text = item.title
            h.sub.text = "${whenText(d.modified)}  •  ${Ui.size(d.size)}  •  ${d.name}"
            val l = item.label
            h.third.text = if (l == null) "Not sorted yet" else listOfNotNull(
                Docs.KINDS[l.kind],
                "Important".takeIf { l.important },
                "Private".takeIf { l.sensitive },
                "Can delete".takeIf { l.junk >= 0.7 },
            ).joinToString("  •  ")
            h.third.setTextColor(if (l == null) Ui.MUTED else if (l.junk >= 0.7) Ui.BAD else Ui.ACCENT)
            return row
        }

        private fun makeRow(): SwipeRow {
            val r = LinearLayout(this@DocumentsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(12), dp(8))
                setBackgroundColor(Ui.CARD)
            }
            val check = CheckBox(this@DocumentsActivity).apply { isFocusable = false } // focusable, it would stop taps on the row
            r.addView(check)
            val badge = text("", 11f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                isFocusable = false
            }
            val img = ImageView(this@DocumentsActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = Ui.shape(context, Color.WHITE, 8, Ui.LINE)
                clipToOutline = true
            }
            r.addView(FrameLayout(this@DocumentsActivity).apply { addView(badge, FrameLayout.LayoutParams(MATCH, MATCH)); addView(img, FrameLayout.LayoutParams(MATCH, MATCH)) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(12) })
            val texts = LinearLayout(this@DocumentsActivity).apply { orientation = LinearLayout.VERTICAL }
            val title = text("", 15f, Ui.INK).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setSingleLine(true)
            }
            val sub = text("", 12f, Ui.MUTED).apply { setSingleLine(true) }
            val third = text("", 12f, Ui.ACCENT).apply { setSingleLine(true) }
            texts.addView(title)
            texts.addView(sub)
            texts.addView(third)
            r.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            return SwipeRow(this@DocumentsActivity, r).apply { tag = Holder(check, badge, img, title, sub, third) }
        }
    }

    private fun badgeColor(ext: String) = Color.parseColor(
        when (ext) {
            "pdf" -> "#DC2626"
            "doc", "docx", "odt", "rtf" -> "#2563EB"
            "xls", "xlsx", "ods", "csv", "tsv" -> "#16A34A"
            "ppt", "pptx", "odp" -> "#EA580C"
            else -> "#64748B"
        },
    )

    // -------------------------------------------------------------- UI bits

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun whenText(ms: Long) = SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(ms))
    private fun dp(v: Int) = Ui.dp(this, v)
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    private fun weight() = LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(3), dp(4), dp(3), 0) }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, primary: Boolean, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.WHITE else Ui.INK)
        background = if (primary) Ui.primary(this@DocumentsActivity) else Ui.shape(this@DocumentsActivity, Ui.CARD, 16, Ui.LINE)
        stateListAnimator = null
        setOnClickListener { action() }
    }
}
