package com.sift.clean

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** One run of the scheduled clean, whichever way Android lets it start. */
object Cleaner {
    private val busy = AtomicBoolean(false)
    val running: Boolean get() = busy.get()

    /** Called on the main thread when a run has ended. */
    @Volatile var onDone: (() -> Unit)? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clean", Context.MODE_PRIVATE)

    /**
     * Plans the next run and starts this one. From Android 12 on, the service may start in the
     * background only after an exact alarm or with the battery unrestricted; without those the
     * same work runs as a background job.
     */
    fun start(ctx: Context, late: Boolean = false) {
        val now = System.currentTimeMillis()
        // A planned run begins anew; one that was cut off is counted (see RunTimes.cut).
        val tries = if (Scheduler.nextAt(ctx) in 1..now) 1 else prefs(ctx).getInt("run_tries", 0) + 1
        prefs(ctx).edit().putBoolean("missed", late).putLong("run_open", now).putInt("run_tries", tries).apply()
        Scheduler.started(ctx)
        CleanJob.look(ctx)
        try {
            ctx.startForegroundService(Intent(ctx, CleanService::class.java))
        } catch (e: Exception) {
            CleanLog.add("clean: no service from the background (${e.javaClass.simpleName}), running as a job")
            CleanJob.now(ctx)
        }
    }

    private fun known(ctx: Context): Int = LabelStore.get(ctx).let { it.allLabels().size + it.allDocLabels().size }

    private fun said(ctx: Context, t: Engine.Tally): String =
        listOfNotNull(if (t.moved == 0) "nothing to move" else "${Ui.count(t.moved, "file")} moved, ${Ui.size(t.bytes)}", why(ctx, t)).joinToString(". ")

    /** Why files that were meant to go are still there; null when there are none. */
    private fun why(ctx: Context, t: Engine.Tally): String? = when {
        !Engine.mayMove(ctx) -> "Swift needs All files access to clean"
        t.failed > 0 -> "${Ui.count(t.failed, "file")} could not be moved"
        t.waiting > 0 -> "${Ui.count(t.waiting, "file")} stay until the AI has read them"
        else -> null
    }

    /** Do the switches need to know what a document is, and did the user agree that new ones are read? */
    private fun wantsDocs(ctx: Context): Boolean = Rules.docsAtNight(ctx) && (
        Rules.fileKinds(ctx).any { it in Docs.KINDS } || WhatsApp.autoOn(ctx).isNotEmpty() ||
            Stock.rules(ctx).any { it.on && (it.type == AutoRules.DOCS || it.type == AutoRules.WA_DOCS) })

    /**
     * Moves what the switches say, then reads new photos and documents with the AI for at most [readMs]
     * and moves those that turn out to go too. In this order, because reading takes minutes and some
     * phones stop the app before it ends. Not on the main thread.
     */
    fun run(ctx: Context, readMs: Long) {
        if (!busy.compareAndSet(false, true)) return CleanLog.add("clean: already running")
        try {
            val t = Engine.Tally()
            CleanLog.add(Engine.cleanAll(ctx, t))
            prefs(ctx).edit().remove("run_open").remove("run_tries").apply()
            CleanJob.looked(ctx)
            val scanned = t.scanned
            val known = known(ctx)
            // New files, bounded in time, on any network.
            val end = System.currentTimeMillis() + readMs
            val docs = wantsDocs(ctx)
            try {
                CleanLog.add(Sync.run(ctx, if (docs) end - readMs / 3 else end) { CleanLog.add(it) })
            } catch (e: Exception) {
                CleanLog.add("FAIL sync (new photos stay until they are read): ${e.javaClass.simpleName} ${e.message}")
            }
            if (docs) try {
                Docs.sortAll(ctx, end) {}
            } catch (e: Exception) {
                CleanLog.add("FAIL documents (those not read yet stay): ${e.javaClass.simpleName} ${e.message}")
            }
            if (known(ctx) > known) {
                t.waiting = 0
                CleanLog.add(Engine.cleanAll(ctx, t))
                t.scanned = scanned
            }
            val late = prefs(ctx).getBoolean("missed", false)
            val test = Rules.dryRun(ctx)
            prefs(ctx).edit().remove("missed").putLong("last_run_at", System.currentTimeMillis())
                .putString("last_run", if (test) "test mode, nothing moved" else said(ctx, t)).apply()
            fun n(v: Int) = String.format(Locale.US, "%,d", v)
            Feed.add(
                ctx, "clock", "Scheduled cleanup completed",
                if (test) "Test mode: nothing was moved" else listOfNotNull("It could not run at its time and ran later".takeIf { late }, why(ctx, t)).joinToString(". "),
                listOf(n(t.scanned) to "Scanned", n(t.moved) to "Moved", Ui.size(t.bytes) to "To Trash"),
            )
        } catch (e: Exception) {
            CleanLog.add("FAIL clean: ${e.javaClass.simpleName} ${e.message}")
            Feed.add(ctx, "clock", "Scheduled cleanup did not finish", "Details are in Settings, Developer tools")
        } finally {
            busy.set(false)
            Handler(Looper.getMainLooper()).post { onDone?.invoke() }
        }
    }
}

/**
 * The second way to the clean. BACKUP runs a while after the planned time and does the work when
 * the alarm never came; NOW does it when the alarm came but the service was not allowed to start.
 */
class CleanJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        CleanLog.init(this)
        if (params.jobId == TIDY || params.jobId == LOOK) {
            // Once a day, and a while after a run began: was it cut off, is the alarm still there?
            if (Scheduler.ensure(this)) {
                CleanLog.add("clean: a run was missed or cut off, starting it now")
                Cleaner.start(this, late = true)
            }
            if (params.jobId == LOOK) return false
            val app = applicationContext
            Thread { Engine.purge(app); jobFinished(params, false) }.start()
            return true
        }
        if (params.jobId == BACKUP) {
            if (Scheduler.freq(this) == Scheduler.Freq.OFF || !RunTimes.missed(Scheduler.nextAt(this), System.currentTimeMillis())) return false
            CleanLog.add("clean: the alarm did not come, the background job starts it")
            // Planning the next run replaces this very job, which stops it: so the work itself runs elsewhere.
            Cleaner.start(this, late = true)
            return false
        }
        val app = applicationContext
        Thread {
            Cleaner.run(app, READ_MS)
            jobFinished(params, false)
        }.start()
        return true
    }

    /** Android wants the time back: stop reading photos; what is moved so far is already written down. */
    override fun onStopJob(params: JobParameters): Boolean {
        if (params.jobId != NOW) return false
        Sync.cancel()
        Docs.cancel()
        return false // if nothing was moved yet, LOOK starts it again
    }

    companion object {
        private const val BACKUP = 51
        private const val NOW = 52
        /** Looks whether the run that began was finished. */
        private const val LOOK = 53
        /** Once a day, also with the schedule off: the Trash is emptied after its 7 days. */
        private const val TIDY = 54
        /** A job gets a few minutes only, so most of them are kept for the moving. */
        private const val READ_MS = 2L * 60_000

        private fun builder(ctx: Context, id: Int) = JobInfo.Builder(id, ComponentName(ctx, CleanJob::class.java))

        fun backup(ctx: Context, at: Long) {
            val wait = at - System.currentTimeMillis() + 20L * 60_000
            try {
                ctx.getSystemService(JobScheduler::class.java).schedule(
                    builder(ctx, BACKUP).setMinimumLatency(wait).setOverrideDeadline(wait + 2L * 3600_000).setPersisted(true).build(),
                )
            } catch (e: Exception) { CleanLog.add("clean: no backup job (${e.javaClass.simpleName})") }
        }

        fun now(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 31 && js.schedule(builder(ctx, NOW).setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS) return
                js.schedule(builder(ctx, NOW).setOverrideDeadline(0).build())
            } catch (e: Exception) { CleanLog.add("FAIL start job: ${e.javaClass.simpleName} ${e.message}") }
        }

        /** A run has begun: looks after it in half an hour. */
        fun look(ctx: Context) {
            try {
                ctx.getSystemService(JobScheduler::class.java).schedule(builder(ctx, LOOK).setMinimumLatency(30L * 60_000).setOverrideDeadline(90L * 60_000).setPersisted(true).build())
            } catch (e: Exception) { CleanLog.add("clean: no job to look after the run (${e.javaClass.simpleName})") }
        }

        fun looked(ctx: Context) = ctx.getSystemService(JobScheduler::class.java).cancel(LOOK)

        /** Sets the daily job, once: setting it again would start its day anew. */
        fun tidy(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            try {
                if (js.getPendingJob(TIDY) == null) js.schedule(builder(ctx, TIDY).setPeriodic(24L * 3600_000).setPersisted(true).build())
            } catch (e: Exception) { CleanLog.add("clean: no daily job (${e.javaClass.simpleName})") }
        }

        fun cancel(ctx: Context) = ctx.getSystemService(JobScheduler::class.java).cancel(BACKUP)
    }
}
