package com.sift.clean

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Set up once: the 64-digit key of WhatsApp's end-to-end encrypted backup. After that Swift reads
 * each new backup by itself. The screen cannot be captured, and the key is never shown again.
 */
class WaBackupActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var setup: LinearLayout
    private lateinit var ready: LinearLayout
    private lateinit var key: EditText
    private lateinit var saveBtn: Button
    private lateinit var readBtn: Button
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var checking = false
    private var note: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.start(this)
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        box.addView(Ui.header(this, text("Names from WhatsApp backup", 22f, Ui.INK, bold = true)))
        box.addView(text(
            "WhatsApp saves your chats on this phone every night. With your key, Swift reads from that backup who sent each file, " +
                "in every chat and group, old files too. People show by their saved name once you allow Contacts on the WhatsApp screen.\n\nIt all happens on this phone: only file name, chat and sender are kept. " +
                "No messages are saved, and nothing is uploaded.",
            14f, Ui.MUTED,
        ).apply { setPadding(0, dp(10), 0, dp(10)) })
        status = text("", 14f, Ui.INK).apply {
            background = Ui.shape(this@WaBackupActivity, Ui.SOFT, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.addView(status, row(4))

        setup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setup.addView(text(
            "1.  WhatsApp › Settings › Chats › Chat backup › End-to-end encrypted backup › Turn on\n" +
                "2.  Choose the 64-digit key, not a password or passkey\n" +
                "3.  Write the key down and keep it safe. If you lose it, nobody can restore that backup\n" +
                "4.  Tap Back up and wait until it finishes\n" +
                "5.  Type the key here",
            14f, Ui.INK,
        ).apply { setLineSpacing(dp(4).toFloat(), 1f) }, row(12))
        setup.addView(button("Open WhatsApp", false) {
            val i = packageManager.getLaunchIntentForPackage("com.whatsapp") ?: packageManager.getLaunchIntentForPackage("com.whatsapp.w4b")
            if (i != null) startActivity(i) else toast("WhatsApp is not installed")
        }, row(10))
        key = EditText(this).apply {
            hint = "64-digit key"
            textSize = 16f
            typeface = Typeface.MONOSPACE
            // No suggestions, no learning by the keyboard, no autofill, not kept when the screen is rebuilt.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            minLines = 2
            background = Ui.shape(this@WaBackupActivity, Ui.CARD, 14, Ui.LINE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        setup.addView(key, row(10))
        saveBtn = button("Check and save the key", true) { save() }
        setup.addView(saveBtn, row(10))
        box.addView(setup, row(0))

        ready = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        readBtn = button("Read the backup now", true) { readNow() }
        ready.addView(readBtn, row(12))
        ready.addView(button("Remove the key from Swift", false) { confirmForget() }.apply { setTextColor(Ui.BAD) }, row(8))
        box.addView(ready, row(0))
        box.addView(button("Done", false) { finish() }, row(8))
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); fitsSystemWindows = true; addView(box) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onPause() {
        ui.removeCallbacksAndMessages(null)
        super.onPause()
    }

    /** Shows the current state, and again every half second while a backup is being read. */
    private fun refresh() {
        ui.removeCallbacksAndMessages(null)
        val has = WaBackup.hasKey(this)
        val busy = WaBackup.running || checking
        setup.visibility = if (has) View.GONE else View.VISIBLE
        ready.visibility = if (has) View.VISIBLE else View.GONE
        saveBtn.isEnabled = !busy
        readBtn.isEnabled = !busy
        val last = WaBackup.lastText(this)
        status.text = when {
            checking && !WaBackup.running -> "Checking the key…"
            busy -> WaBackup.progress.ifEmpty { "Reading the backup…" }
            note != null -> note
            !has -> "Not set up yet."
            last != null -> "✓ On. New backups are read automatically.\n\nLast read: $last"
            else -> "✓ The key is saved. New backups are read automatically."
        }
        if (busy) ui.postDelayed({ refresh() }, 500)
    }

    private fun save() {
        val typed = key.text.toString()
        note = null
        work {
            note = WaBackup.trySaveKey(applicationContext, typed)
            if (note == null) {
                runOnUiThread { key.text.clear() }
                WaBackup.run(applicationContext, force = true)
            }
        }
    }

    private fun readNow() {
        note = null
        work { WaBackup.run(applicationContext, force = true)?.let { if (!it.ok) note = it.text } }
    }

    private fun work(job: () -> Unit) {
        if (checking) return
        checking = true
        Thread {
            try {
                job()
            } catch (e: Exception) {
                CleanLog.add("WHATSAPP BACKUP: ${e.javaClass.simpleName}")
                note = "Something went wrong while reading the backup. Try again."
            }
            checking = false
        }.start()
        refresh()
    }

    private fun confirmForget() {
        AlertDialog.Builder(this)
            .setTitle("Remove the key from Swift?")
            .setMessage("Swift stops reading the backup. Names it already found stay. Your WhatsApp backup and its key do not change.")
            .setPositiveButton("Remove") { _, _ -> WaBackup.forgetKey(this); note = null; refresh() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // -------------------------------------------------------------- UI bits

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun row(top: Int) = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(top) }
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
        background = if (primary) Ui.primary(this@WaBackupActivity) else Ui.shape(this@WaBackupActivity, Ui.CARD, 16, Ui.LINE)
        stateListAnimator = null
        setOnClickListener { action() }
    }
}
