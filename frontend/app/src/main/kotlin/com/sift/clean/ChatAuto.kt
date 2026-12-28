package com.sift.clean

import android.app.Activity
import android.app.AlertDialog

/** Switches the auto delete of one WhatsApp chat (a person, a number or a group) on and off. */
class ChatAuto(private val act: Activity, private val kit: Kit) {

    /** [auto] is the chat as WaAuto names it. The name itself never goes to the log, which can be shared. */
    fun set(auto: String, on: Boolean, done: () -> Unit = {}) {
        val app = act.applicationContext
        Thread { WhatsApp.setAuto(app, auto, on); act.runOnUiThread { if (!act.isDestroyed) done() } }.start()
        CleanLog.add("auto delete ${if (on) "on" else "off"}: one WhatsApp ${if (auto.startsWith("g:")) "group" else "person"}")
    }

    /** Switching on asks first, with what would go now and what stays. [yes] when it is to be switched on, else [no]. */
    fun ask(name: String, auto: String, files: List<WhatsApp.WaFile>, no: (problem: String?) -> Unit, yes: () -> Unit) {
        Thread {
            val plan = try { WhatsApp.autoPlan(act, files, setOf(auto)) } catch (e: Exception) { CleanLog.add("WHATSAPP: ${e.javaClass.simpleName}"); null }
            val off = Scheduler.freq(act) == Scheduler.Freq.OFF
            val test = Rules.dryRun(act)
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                if (plan == null) return@runOnUiThread no("Could not check this chat. Try again")
                val unread = plan.counts[WaAuto.Verdict.NOT_READ] ?: 0
                val docs = files.any { it.kind == "document" }
                AlertDialog.Builder(act)
                    .setTitle("Auto delete: $name?")
                    .setMessage(
                        "Every automatic clean moves the files you received in this ${if (auto.startsWith("g:")) "group" else "chat"} to the trash once they are more than 1 day old: " +
                            "photos of people too, videos, voice notes, audio, documents and stickers. You can restore them for 7 days; then they are deleted for good.\n\n" +
                            "Ready to go now: ${Ui.count(plan.go.size, "file")} (${Ui.size(plan.go.sumOf { it.size })})" +
                            (if (unread > 0) "\nWaiting until the AI has read them: $unread" else "") +
                            "\n\nAlways stay: files you sent, ID cards and photos of documents, documents marked Important, and files you restored. " +
                            "Your WhatsApp messages are not touched." +
                            (if (docs) "\n\n" + MainActivity.DOCS_AT_NIGHT else "") +
                            (if (off) "\n\nThe schedule is off now. It is switched on too: every day at ${kit.clock(Scheduler.minute(act))}." else "") +
                            (if (test) "\n\nTest mode is on (Settings), so nothing is moved until you switch it off." else ""),
                    )
                    .setPositiveButton("Turn on") { _, _ ->
                        if (docs) Rules.setDocsAtNight(act)
                        if (off) {
                            Scheduler.plan(act, Scheduler.Freq.DAILY)
                            Feed.add(act, "clock", "Schedule changed", "Next run ${kit.time(Scheduler.nextAt(act))}")
                            ServerSync.pushSettings(act)
                        }
                        yes()
                    }
                    .setNegativeButton("Cancel") { _, _ -> no(null) }
                    .setOnCancelListener { no(null) }
                    .show()
            }
        }.start()
    }
}
