package com.sift.clean

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.text.Html
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The large files of Drive, the mails with large files or the old promotions: tick them, or delete one with its trash can. And the trash of Drive: back from there, or gone for good. */
class GoogleTab(private val host: MainActivity) : Kit(host), Tab {
    var part = Google.Part.FILES
        private set
    override val title: String get() = part.title

    private val picked = HashSet<String>()
    /** Also the mails that are not on the page yet. */
    private var whole = false
    private var sort = 0
    private var reading = false
    private val trash: Boolean get() = part == Google.Part.TRASH

    private class Row(val swipe: SwipeRow, val root: View, val box: FrameLayout, val icon: ImageView, val name: TextView, val sub: TextView, val check: CheckDot, val tick: View, val back: View)

    private var meta: Pair<String, String>? = null
    override fun meta() = meta
    private val order = Seg(ctx, listOf("Largest", "Newest", "Oldest")) { sort = it; update(); list.view.setSelection(0) }
    private val all = CheckDot(ctx)
    private val allNote = text("", 12f, Ui.MUTED)
    private val allRow = selectAll(all, "Select all shown") {
        val l = can()
        if (whole || l.all { it.id in picked }) picked.clear() else l.forEach { picked.add(it.id) }
        whole = false
        changed()
    }
    private val take = pill("") { whole = true; changed() }
    private val further = button("Show more") { more() }
    private val emptyAll = button("Empty the Trash of Drive", Style.DANGER) { empty() }
    private val list: CardList<GoogleApi.Item, Row> = CardList(this, ::make, ::bind)
    override val view: View

    init {
        val head = column()
        head.addView(order, lp(b = 4))
        allRow.addView(allNote, lp(0, WRAP, 1f, l = 10))
        allRow.addView(take)
        head.addView(allRow)
        list.header(head)
        list.footer(column().apply { addView(further, lp()); addView(emptyAll, lp()) })
        list.start()
        view = list.view
    }

    fun open(p: Google.Part) {
        part = p
        picked.clear()
        whole = false
        // Promotions are small: there the date says more.
        sort = if (p == Google.Part.PROMOS) 1 else 0
        order.choose(sort)
        update()
        list.view.setSelection(0)
    }

    override fun shown() { Google.load(ctx); update() }

    private fun can() = list.items.filter { it.canTrash }

    override fun update() {
        val f = Google.found(part)
        val l = f?.items.orEmpty()
        val n = f?.ids?.size ?: 0
        picked.retainAll(l.mapTo(HashSet()) { it.id })
        if (l.size >= n) whole = false
        meta = if (f == null) null else Ui.googleSize(f.bytes) to if (l.size < n) "${fmt(l.size)} of ${fmt(n)}${if (f.more) "+" else ""} ${part.unit}s read" else Ui.count(n, part.unit)
        emptyAll.visibility = if (trash && l.isNotEmpty()) View.VISIBLE else View.GONE
        order.visibility = if (l.size > 1) View.VISIBLE else View.GONE
        list.show(
            when (sort) { 0 -> l.sortedByDescending { it.bytes }; 1 -> l.sortedByDescending { it.at }; else -> l.sortedBy { it.at } },
            if (Google.loading && f == null) "Reading your Google account…" else if (f == null) Google.problem ?: "Not read yet" else if (trash) "The Trash of Drive is empty" else "Nothing to clean here",
        )
        further.visibility = if (f != null && l.size < n && !Google.loading) View.VISIBLE else View.GONE
        further.text = if (reading) "Reading…" else "Show more"
        changed()
        if (host.page == MainActivity.Page.GOOGLE) host.metaChanged()
    }

    private fun changed() {
        val f = Google.found(part)
        val l = can()
        val rest = (f?.ids?.size ?: 0) - list.items.size
        allRow.visibility = if (l.size > 1) View.VISIBLE else View.GONE
        all.checked = whole || l.isNotEmpty() && l.all { it.id in picked }
        allNote.text = if (rest <= 0) "" else if (whole) "and those not shown" else "${fmt(rest)} more not shown"
        take.visibility = if (rest > 0 && !whole && all.checked) View.VISIBLE else View.GONE
        take.text = "Take all ${fmt(list.items.size + rest)}"
        list.notifyDataSetChanged()
        host.dockChanged()
    }

    override fun dock(): List<Pill> {
        val f = Google.found(part) ?: return emptyList()
        if (trash) {
            val l = f.items.filter { it.id in picked }
            return if (l.isEmpty()) emptyList() else listOf(
                Pill("Restore · ${fmt(l.size)}", R.drawable.ic_restore) { restore(l) },
                Pill("Delete · ${fmt(l.size)}", R.drawable.ic_trash, red = true) { forever(l) },
            )
        }
        if (whole) return listOf(Pill("Delete all ${Ui.count(f.ids.size, part.unit)}", R.drawable.ic_trash, red = true) { delete(f.ids) })
        val l = f.items.filter { it.id in picked }
        return if (l.isEmpty()) emptyList() else listOf(Pill("Delete · ${fmt(l.size)} · ${Ui.googleSize(l.sumOf { it.bytes })}", R.drawable.ic_trash, red = true) { delete(l.map { it.id }) })
    }

    private fun more() {
        if (reading) return
        reading = true
        further.text = "Reading…"
        val p = part
        host.google({ Google.readMore(ctx, p) }, quiet = true, always = { reading = false; if (host.page == MainActivity.Page.GOOGLE) update() }) {}
    }

    /** To Google's own Trash at once, with Undo. */
    private fun delete(ids: List<String>) {
        val p = part
        val before = Google.snapshot()
        val sizes = Google.found(p)?.items.orEmpty().associate { it.id to it.bytes }
        val where = if (p == Google.Part.FILES) "Drive" else "Gmail"
        // The page changes at once; Google follows in the background.
        var done = false
        whole = false
        picked.removeAll(ids.toSet())
        Google.gone(p, ids.toSet())
        host.google({ Google.trash(ctx, p, ids, on = true) }, quiet = true, always = { if (!done) before() }) { r ->
            done = true
            if (r.failed > 0) { before(); Google.gone(p, r.ids) }
            val what = Ui.count(r.ids.size, p.unit)
            Feed.add(ctx, "google", "$what moved to the Trash of $where", Ui.googleSize(r.ids.sumOf { sizes[it] ?: 0L }))
            host.toast("$what moved to the Trash of $where" + if (r.failed > 0) ", ${fmt(r.failed)} could not be" else "", "Undo") {
                host.google({ Google.trash(ctx, p, r.ids, on = false) }) { b ->
                    if (b.failed == 0) before() else Google.load(ctx, now = true)
                    host.toast("${Ui.count(b.ids.size, p.unit)} restored" + if (b.failed > 0) ", ${fmt(b.failed)} could not be" else "")
                }
            }
        }
    }

    // -------------------------------------------------------- trash of Drive

    private fun restore(l: List<GoogleApi.Item>) = host.google({ Google.trash(ctx, Google.Part.TRASH, l.map { it.id }, on = false) }) { r ->
        picked.removeAll(r.ids)
        Google.leftTrash(r.ids, back = true)
        val what = Ui.count(r.ids.size, "file")
        Feed.add(ctx, "google", "$what restored in Drive", Ui.googleSize(l.filter { it.id in r.ids }.sumOf { it.bytes }))
        host.toast("$what back in Drive" + if (r.failed > 0) ", ${fmt(r.failed)} could not be" else "")
    }

    /** This cannot be undone, so it asks. */
    private fun forever(l: List<GoogleApi.Item>) {
        AlertDialog.Builder(ctx)
            .setTitle(if (l.size == 1) "Delete forever?" else "Delete ${Ui.count(l.size, "file")} forever?")
            .setMessage((if (l.size == 1) "${l[0].name}, ${Ui.googleSize(l[0].bytes)}," else Ui.googleSize(l.sumOf { it.bytes })) + " will be deleted from Google Drive for good. This cannot be undone.")
            .setPositiveButton("Delete forever") { _, _ ->
                host.google({ Google.deleteForever(ctx, l.map { it.id }) }) { r ->
                    picked.removeAll(r.ids)
                    Google.leftTrash(r.ids, back = false)
                    val free = Ui.googleSize(l.filter { it.id in r.ids }.sumOf { it.bytes })
                    Feed.add(ctx, "google", "${Ui.count(r.ids.size, "file")} deleted from Drive for good", "$free free in Google")
                    host.toast("${Ui.count(r.ids.size, "file")} deleted for good, $free free" + if (r.failed > 0) ". ${fmt(r.failed)} could not be deleted" else "")
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun empty() {
        val f = Google.found(Google.Part.TRASH)?.takeIf { it.items.isNotEmpty() } ?: return host.toast("The Trash of Drive is empty")
        AlertDialog.Builder(ctx)
            .setTitle("Empty the Trash of Drive?")
            .setMessage("Everything in it, ${Ui.count(f.items.size, "file")} with ${Ui.googleSize(f.bytes)}, is deleted for good, also what you deleted in Drive itself. This cannot be undone.")
            .setPositiveButton("Delete forever") { _, _ ->
                host.google({ Google.emptyTrash(ctx) }) {
                    picked.clear()
                    Feed.add(ctx, "google", "Trash of Drive emptied", "${Ui.googleSize(f.bytes)} free in Google")
                    host.toast("${Ui.googleSize(f.bytes)} free in Google")
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ----------------------------------------------------------------- rows

    private fun make(card: LinearLayout): Row {
        val r = rowView(FrameLayout(ctx), "", "")
        val box = r.root.getChildAt(0) as FrameLayout
        val pic = icon(R.drawable.ic_doc, Ui.ACCENT, 18)
        box.addView(pic)
        r.sub.oneLine()
        val check = CheckDot(ctx)
        // A finger-sized area around the tick; the rest of the row opens the file.
        val tick = hit(check)
        r.root.addView(tick, 0)
        val back = mini(R.drawable.ic_restore) {}
        r.root.addView(back)
        val swipe = SwipeRow(ctx, r.root)
        card.addView(swipe)
        return Row(swipe, r.root, box, pic, r.title, r.sub, check, tick, back)
    }

    private fun bind(h: Row, f: GoogleApi.Item) {
        h.swipe.bind(f.id, f.name, null, if (trash) ({ forever(listOf(f)) }) else if (f.canTrash) ({ delete(listOf(f.id)) }) else null)
        h.back.visibility = if (trash && f.canTrash) View.VISIBLE else View.GONE
        h.back.contentDescription = "Restore ${f.name}"
        h.back.setOnClickListener { restore(listOf(f)) }
        val (pic, color) = look(f.type)
        h.box.background = Ui.shape(ctx, Ui.tint(color), 10)
        h.icon.setImageResource(pic)
        h.icon.setColorFilter(color)
        h.name.text = f.name
        val date = if (f.at > 0) day(f.at) else null
        h.sub.text = if (part.access == GoogleApi.DRIVE_ACCESS) lead(Ui.googleSize(f.bytes), if (f.type == GoogleApi.FOLDER_TYPE) "folder" else date, if (f.shared) "shared" else null) else lead(Ui.googleSize(f.bytes), f.from, date)
        val on = whole || f.id in picked
        h.check.checked = on
        h.tick.visibility = if (f.canTrash) View.VISIBLE else View.INVISIBLE
        h.tick.contentDescription = if (on) "${f.name}, selected" else "Select ${f.name}"
        h.tick.setOnClickListener {
            h.check.pop = true
            if (whole) { whole = false; can().forEach { picked.add(it.id) } }
            if (!picked.remove(f.id)) picked.add(f.id)
            changed()
        }
        h.root.setOnClickListener { look(f) }
    }

    private fun look(type: String): Pair<Int, Int> = when {
        type == GoogleApi.MAIL_TYPE -> R.drawable.ic_mail to part.color
        type == GoogleApi.FOLDER_TYPE -> R.drawable.ic_drive to Ui.AUDIO
        type.startsWith("video/") -> R.drawable.ic_video to Ui.VIDEOS
        type.startsWith("image/") -> R.drawable.ic_photo to Ui.PHOTOS
        type.startsWith("audio/") -> R.drawable.ic_audio to Ui.AUDIO
        type.contains("zip") || type.contains("rar") || type.contains("compressed") || type.contains("tar") -> R.drawable.ic_drive to Ui.OTHER
        type.contains("android") -> R.drawable.ic_apps to Ui.SKY
        else -> R.drawable.ic_doc to Ui.DOCS
    }

    /** A file opens in Drive; of a mail the first words are shown here. */
    private fun look(f: GoogleApi.Item) {
        if (trash) return AlertDialog.Builder(ctx)
            .setTitle(f.name)
            .setMessage("${Ui.googleSize(f.bytes)}, in the Trash of Drive. Google deletes what lies there for 30 days.")
            .setPositiveButton("Restore") { _, _ -> restore(listOf(f)) }
            .setNeutralButton("Delete forever") { _, _ -> forever(listOf(f)) }
            .setNegativeButton("Close", null).show().let {}
        if (f.link != null) {
            try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(f.link))) } catch (_: Exception) { host.toast("Open Google Drive on your phone") }
            return
        }
        if (f.type != GoogleApi.MAIL_TYPE) return host.toast("Open Google Drive on your phone")
        val words = Html.fromHtml(f.words, Html.FROM_HTML_MODE_LEGACY).toString().trim()
        AlertDialog.Builder(ctx)
            .setTitle(f.name)
            .setMessage("${f.from}\n${if (f.at > 0) time(f.at) + ", " else ""}${Ui.googleSize(f.bytes)}" + if (words.isEmpty()) "" else "\n\n$words…")
            .setPositiveButton("Delete") { _, _ -> delete(listOf(f.id)) }
            .setNeutralButton("Open Gmail") { _, _ ->
                val i = ctx.packageManager.getLaunchIntentForPackage("com.google.android.gm")
                if (i != null) ctx.startActivity(i) else host.toast("Gmail is not on this phone")
            }
            .setNegativeButton("Close", null).show()
    }
}
