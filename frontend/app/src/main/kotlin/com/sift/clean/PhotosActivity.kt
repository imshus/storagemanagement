package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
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
import java.util.concurrent.Executors

/**
 * Every photo the AI labeled, with thumbnail, kind, confidence, caption and the text it read
 * in the image. Filter by kind or search the text, tick photos, then move them to trash or
 * delete them for good.
 */
class PhotosActivity : Activity() {

    companion object {
        const val EXTRA_GROUP = "group"
        const val EXTRA_MIN_PCT = "min_pct"
        /** Show only the photos the current clean rules would remove ("Review before cleaning"). */
        const val EXTRA_RULES = "rules"
    }

    private val ink get() = Ui.INK
    private val muted get() = Ui.MUTED
    private val line get() = Ui.LINE
    private val accent get() = Ui.ACCENT
    private val bad get() = Ui.BAD
    private val good get() = Ui.GOOD
    private var rulesMode = false

    private var all: List<Engine.Pick> = emptyList()
    private var shown: List<Engine.Pick> = emptyList()
    private val selected = HashSet<Long>()
    private var groups: List<String?> = listOf(null)

    private lateinit var status: TextView
    private lateinit var search: EditText
    private lateinit var kindSpinner: Spinner
    /**
     * Opened from a What to clean row on Home: a kind then lists exactly the photos counted
     * on that row (main kind, AI at least the set confidence). From All photos: every photo.
     */
    private val sureMode: Boolean get() = minPct > 0 && !rulesMode
    private lateinit var list: ListView
    private lateinit var trashBtn: Button
    private lateinit var foreverBtn: Button
    private val adapter = PhotoAdapter()

    private var minPct = 0
    private var wantGroup: String? = null

    private val pool = Executors.newFixedThreadPool(3)
    private val cache = object : LruCache<Long, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        wantGroup = intent.getStringExtra(EXTRA_GROUP)
        minPct = intent.getIntExtra(EXTRA_MIN_PCT, 0)
        rulesMode = intent.getBooleanExtra(EXTRA_RULES, false)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        head.addView(Ui.header(this, text(if (rulesMode) "Ready to clean" else "All photos", 24f, ink, bold = true)))
        status = text("Loading…", 13f, muted).also { head.addView(it) }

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
            setOnItemClickListener { _, _, pos, _ -> toggle(shown[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> details(shown[pos]); true }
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
        root.addView(bottom)

        setContentView(root)
        load()
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------- data

    private fun load() {
        status.text = "Loading…"
        Thread {
            val (total, everything) = try { Engine.catalog(this) } catch (e: Exception) { 0 to emptyList() }
            val items = if (rulesMode) {
                val rules = Rules.load(this)
                everything.filter { it.matches(rules) != null }
            } else {
                everything
            }
            runOnUiThread {
                all = items
                selected.retainAll(items.map { it.id }.toSet())
                // Every kind stays listed (even with 0 photos) so the kind tapped on Home is the
                // one selected; sizes match what the list shows for that kind.
                val sizes = (listOf(Rules.CAMERA, Rules.SCREENSHOT) + (Rules.TRASHABLE.keys - Rules.SCREENSHOT) + Rules.PROTECTED).distinct().associateWith { k -> items.filter { inKind(it, k) }.sumOf { it.size } }
                // The kind that takes the most space first.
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
                status.tag = "$total"
                applyFilter()
            }
        }.start()
    }

    private fun floor() = (if (minPct > 0) minPct else 90) / 100.0

    /**
     * Is this photo in kind [k]? Opened from a What to clean row, a cleanable kind
     * means "this switch would clean it" (the count shown on Home); otherwise its main kind.
     */
    private fun inKind(p: Engine.Pick, k: String): Boolean =
        if (sureMode && k in Rules.TRASHABLE) p.wouldClean(k, floor()) else p.group == k

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase(Locale.ROOT)
        val kind = wantGroup
        shown = all.filter { p ->
            (kind == null || inKind(p, kind)) &&
                (q.isEmpty() || p.name.lowercase(Locale.ROOT).contains(q) ||
                    p.caption.lowercase(Locale.ROOT).contains(q) || p.ocr.lowercase(Locale.ROOT).contains(q))
        }.sortedByDescending { it.size }
        adapter.notifyDataSetChanged()
        selectionChanged()
    }

    private fun selectedPicks() = all.filter { it.id in selected }

    private fun toggle(p: Engine.Pick) {
        if (p.isCamera) {
            Toast.makeText(this, "Camera photos are always kept. Swift never deletes them.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!selected.remove(p.id)) selected.add(p.id)
        selectionChanged()
    }

    private fun selectionChanged() {
        val sel = selectedPicks()
        val total = status.tag as? String ?: "?"
        status.text = (if (rulesMode) "${Ui.count(all.size, "photo")} the clean would remove" else "${String.format(Locale.US, "%,d", all.count { it.labeled })} of ${Ui.count(total.toIntOrNull() ?: 0, "photo")} labeled by the AI") + "  •  showing ${shown.size}  •  selected ${sel.size} (${mb(sel.sumOf { it.size })})"
        trashBtn.text = "Move to trash (${sel.size})"
        foreverBtn.text = "Delete forever (${sel.size})"
        val on = sel.isNotEmpty()
        trashBtn.isEnabled = on
        foreverBtn.isEnabled = on
        trashBtn.alpha = if (on) 1f else 0.5f
        foreverBtn.alpha = if (on) 1f else 0.5f
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------ delete

    private fun warning(sel: List<Engine.Pick>): String {
        val prot = sel.count { it.isProtected }
        return if (prot == 0) "" else "\n\nWarning: $prot of them look like ID cards, documents or personal photos."
    }

    private fun confirmTrash() {
        val sel = selectedPicks()
        if (sel.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Move ${Ui.count(sel.size, "photo")} to trash?")
            .setMessage("${mb(sel.sumOf { it.size })} leaves the gallery and goes to /SiftTrash. 'Restore last clean' on the main screen brings it back for 7 days.${warning(sel)}")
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
            .setNeutralButton("Open photo") { _, _ -> openPhoto(p) }
            .show()
    }

    private fun openPhoto(p: Engine.Pick) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(Gallery.uri(p.id), "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        } catch (e: Exception) {
            Toast.makeText(this, "No app to open photos", Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------- list

    private class Holder(val check: CheckBox, val img: ImageView, val title: TextView, val sub: TextView, val ocr: TextView) {
        var id = -1L
    }

    private inner class PhotoAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = shown[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView ?: makeRow()
            val h = row.tag as Holder
            val p = shown[position]
            h.id = p.id
            h.check.isChecked = p.id in selected
            h.check.visibility = if (p.isCamera) View.INVISIBLE else View.VISIBLE
            h.title.text = p.name
            h.sub.text = String.format(Locale.US, "%s  •  %s%s",
                if (p.isCamera) "Camera, always kept" else if (p.folder != null) Engine.kindName(p.group) else String.format(Locale.US, "%s %.0f%%", Engine.kindName(p.group), p.conf * 100),
                mb(p.size),
                if (p.caption.isNotBlank()) "\n${p.caption}" else "")
            h.sub.setTextColor(if (p.isProtected) good else muted)
            h.ocr.visibility = if (p.ocr.isBlank()) View.GONE else View.VISIBLE
            h.ocr.text = "“${p.ocr}”"
            h.img.setOnClickListener { openPhoto(p) }
            val bmp = cache.get(p.id)
            if (bmp != null) {
                h.img.setImageBitmap(bmp)
            } else {
                h.img.setImageDrawable(null)
                val want = p.id
                pool.execute {
                    val b = thumb(p) ?: return@execute
                    cache.put(want, b)
                    runOnUiThread { if (h.id == want) h.img.setImageBitmap(b) }
                }
            }
            return row
        }

        private fun makeRow(): View {
            val r = LinearLayout(this@PhotosActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(10), dp(6))
                background = shape(Ui.CARD, 0, null)
            }
            val check = CheckBox(this@PhotosActivity).apply { isClickable = false; isFocusable = false }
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
            r.tag = Holder(check, img, title, sub, ocr)
            return r
        }
    }

    private fun thumb(p: Engine.Pick): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            contentResolver.loadThumbnail(Gallery.uri(p.id), Size(dp(72), dp(72)), null)
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(p.path, bounds)
            var s = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (s * 2) >= dp(72)) s *= 2
            BitmapFactory.decodeFile(p.path, BitmapFactory.Options().apply { inSampleSize = s })
        }
    } catch (_: Exception) {
        null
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
