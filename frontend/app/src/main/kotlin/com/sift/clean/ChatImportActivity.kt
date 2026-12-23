package com.sift.clean

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Adds sender names from an exported WhatsApp chat. In WhatsApp: chat, ⋮, More, Export chat,
 * Include media, then pick Swift (or save the file and choose it here). No special permission:
 * only the chat's text file is read, and only file name, chat and sender are kept.
 */
class ChatImportActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var seeBtn: Button
    private var chat: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        box.addView(Ui.header(this, text("Add names from a WhatsApp chat", 22f, Ui.INK, bold = true)))
        status = text(HOW, 14f, Ui.MUTED).apply { setPadding(0, dp(10), 0, dp(10)) }
        box.addView(status)
        result = text("", 15f, Ui.INK).apply {
            background = Ui.shape(this@ChatImportActivity, Ui.SOFT, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = android.view.View.GONE
        }
        box.addView(result, LinearLayout.LayoutParams(MATCH, WRAP))
        seeBtn = button("See this chat's files", true) {
            val i = Intent(this, WhatsAppActivity::class.java)
            chat?.let { i.putExtra(WhatsAppActivity.EXTRA_CHAT, it) }
            startActivity(i)
            finish()
        }.apply { visibility = android.view.View.GONE }
        box.addView(seeBtn, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
        box.addView(button("Open WhatsApp to export a chat", false) {
            val i = packageManager.getLaunchIntentForPackage("com.whatsapp") ?: packageManager.getLaunchIntentForPackage("com.whatsapp.w4b")
            if (i != null) startActivity(i) else toast("WhatsApp is not installed")
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        box.addView(button("Choose an exported chat file", false) { choose() }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        box.addView(button("Done", false) { finish() }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); fitsSystemWindows = true; addView(box) })

        val uris = incoming(intent)
        if (uris.isNotEmpty()) run(uris)
    }

    @Suppress("DEPRECATION")
    private fun incoming(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        else -> listOfNotNull(i.data)
    }

    private fun choose() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "text/plain"))
        }
        try { startActivityForResult(i, PICK) } catch (_: Exception) { toast("No file picker on this phone") }
    }

    @Deprecated("Picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK && resultCode == RESULT_OK) data?.data?.let { run(listOf(it)) }
    }

    private fun run(uris: List<Uri>) {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            status.text = "Swift needs 'All files access' to find the WhatsApp files. Allow it, then share the chat again."
            try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
            return
        }
        status.text = "Reading the chat…"
        result.visibility = android.view.View.GONE
        seeBtn.visibility = android.view.View.GONE
        Thread {
            val msg = try {
                val (text, name) = readChat(uris) ?: throw IllegalStateException("no chat text")
                val r = WhatsApp.importChat(this, text, name)
                CleanLog.add("WHATSAPP IMPORT: ${r.named} named, ${r.missing} missing, group=${r.isGroup}")
                runOnUiThread { show(r) }
                null
            } catch (e: Exception) {
                CleanLog.add("WHATSAPP IMPORT: ${e.javaClass.simpleName}: ${e.message}")
                "This is not an exported WhatsApp chat, or it could not be read.\n\n$HOW"
            }
            if (msg != null) runOnUiThread { status.text = msg }
        }.start()
    }

    /** The chat text and its file name, from a .txt or a .zip (Export chat with media). */
    private fun readChat(uris: List<Uri>): Pair<String, String?>? {
        val named = uris.map { it to displayName(it) }
        val ordered = named.sortedBy { (_, n) -> if (n?.endsWith(".txt", true) == true) 0 else if (n?.endsWith(".zip", true) == true) 1 else 2 }
        for ((uri, name) in ordered) {
            val type = contentResolver.getType(uri) ?: ""
            if (name?.endsWith(".zip", true) == true || type.contains("zip")) {
                contentResolver.openInputStream(uri)?.use { input ->
                    ZipInputStream(input).use { zip ->
                        while (true) {
                            val e = zip.nextEntry ?: break
                            if (!e.isDirectory && e.name.endsWith(".txt", true)) {
                                return String(zip.readBytes(), Charsets.UTF_8) to e.name.substringAfterLast('/')
                            }
                        }
                    }
                }
            } else if (name?.endsWith(".txt", true) == true || type.startsWith("text/")) {
                contentResolver.openInputStream(uri)?.use { return String(it.readBytes(), Charsets.UTF_8) to name }
            }
        }
        return null
    }

    private fun displayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment
    } catch (_: Exception) { uri.lastPathSegment }

    private fun show(r: WhatsApp.ImportResult) {
        chat = r.chat
        val sb = StringBuilder()
        sb.append(r.chat).append(if (r.isGroup) "  (group)" else "  (person)").append("\n\n")
        when {
            r.named > 0 -> {
                sb.append(Ui.count(r.named, "file")).append(" now show who sent them:\n")
                sb.append(r.bySender.entries.sortedByDescending { it.value }.joinToString("\n") { "• ${it.key}: ${it.value}" })
                if (r.missing > 0) sb.append("\n\n").append(Ui.count(r.missing, "file")).append(" in this chat are no longer on the phone.")
            }
            r.omitted > 0 -> sb.append("This chat was exported without media, so it has no file names.\n\nExport it again and choose Include media.")
            r.missing > 0 -> sb.append("The ${Ui.count(r.missing, "file")} in this chat are no longer on the phone.")
            r.lines > 0 -> sb.append("No photos, videos, voice notes or documents were found in this chat.")
            else -> sb.append("This does not look like an exported WhatsApp chat.\n\n").append(HOW)
        }
        status.text = if (r.named > 0) "Done. The chat text was not saved; only file names and senders." else "Nothing to add."
        result.text = sb.toString()
        result.visibility = android.view.View.VISIBLE
        seeBtn.visibility = if (r.named > 0) android.view.View.VISIBLE else android.view.View.GONE
    }

    // -------------------------------------------------------------- UI bits

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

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
        background = if (primary) Ui.primary(this@ChatImportActivity) else Ui.shape(this@ChatImportActivity, Ui.CARD, 16, Ui.LINE)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    companion object {
        private const val PICK = 7
        val HOW = "In WhatsApp, open a chat (a person or a group), tap ⋮ › More › Export chat › Include media, " +
            "then choose Swift.\n\nSwift reads who sent each photo, video, voice note and document, and shows the name " +
            "on those files. Old files work too. No special permission is needed; the chat text is not saved or uploaded."
    }
}
