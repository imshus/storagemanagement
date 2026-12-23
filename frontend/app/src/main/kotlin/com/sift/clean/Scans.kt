package com.sift.clean

import android.content.Context
import android.os.Handler
import android.os.Looper

/** The two AI scans started by hand. They go on when the screen is rebuilt (for example after switching to dark). */
object Scans {
    /** What the scan is doing or how the last one ended; null before the first. */
    @Volatile var photoText: String? = null
        private set
    @Volatile var docText: String? = null
        private set
    /** Called on the main thread; true when a scan has just ended and the numbers changed. */
    @Volatile var onChange: ((Boolean) -> Unit)? = null

    @Volatile private var photoBusy = false
    @Volatile private var docBusy = false
    val photosRunning: Boolean get() = photoBusy || Sync.isRunning()
    val docsRunning: Boolean get() = docBusy || Docs.isRunning()

    private val main = Handler(Looper.getMainLooper())
    private fun tell(ended: Boolean) { main.post { onChange?.invoke(ended) } }

    /** Starts the photo scan, or stops the one that runs. */
    fun photos(context: Context) {
        val ctx = context.applicationContext
        if (photosRunning) {
            Sync.cancel()
            photoText = "Stopping after the upload in progress…"
            return tell(false)
        }
        photoText = "Starting…"
        photoBusy = true
        Thread {
            val result = try {
                Sync.run(ctx) { msg -> CleanLog.add(msg); photoText = msg.removePrefix("sync: ").take(160); tell(false) }
            } catch (e: Exception) { "Could not scan: ${e.message}" }
            CleanLog.add(result)
            val why = Regex("""stopped=\((.*)\)""").find(result)?.groupValues?.get(1)
            photoText = if (why != null) "Stopped: $why".take(160) else if (result.startsWith("SYNC: gallery")) null else result.lineSequence().last().take(160)
            photoBusy = false
            tell(true)
        }.start()
        tell(false)
    }

    /** Finds documents, reads their words on the phone and has the AI sort them; again to stop. */
    fun docs(context: Context) {
        val ctx = context.applicationContext
        if (docsRunning) {
            Docs.cancel()
            docText = "Stopping after the upload in progress…"
            return tell(false)
        }
        docText = "Starting…"
        docBusy = true
        Thread {
            val r = try { Docs.sortAll(ctx) { msg -> docText = msg; tell(false) } }
            catch (e: Exception) { Docs.SortResult(0, 0, 0, 0, false, "${e.javaClass.simpleName}: ${e.message}") }
            docText = if (r.error != null) "Could not sort: ${r.error}".take(160) else null
            docBusy = false
            if (r.sorted > 0) Feed.add(ctx, "scan", "${Ui.count(r.sorted, "document")} sorted by the AI")
            tell(true)
        }.start()
        tell(false)
    }
}
