package com.sift.clean

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gets an AI label for every gallery image: hash each image (cached), ask the
 * server which hashes it already knows, and upload 512px thumbnails only for the
 * unknown ones. Each label is saved as it arrives, so it is safe to stop and re-run.
 */
object Sync {
    // Upload size per request. Proxies in front of the backend often refuse bodies over
    // 1 MB (nginx default) and time out after 60 s, so stay well under both.
    private const val MAX_ITEMS = 8
    private const val MAX_BYTES = 700_000
    private const val MAX_FAILS_IN_A_ROW = 3
    private val running = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    fun isRunning() = running.get()

    /** Asks a running scan to stop after the upload in progress. Labels saved so far are kept. */
    fun cancel() {
        if (running.get()) cancelled.set(true)
    }

    private fun stopAsked() = cancelled.get()

    private class Outcome {
        var classified = 0
        var failed = 0
        var fatal: String? = null
        var error: String? = null
        /** Hashes worth another try: still with the AI on the server, or the upload timed out. */
        val retry = ArrayList<String>()
    }

    /** Works on any network (Wi-Fi or mobile data); connects to the backend by itself. */
    fun run(
        ctx: Context,
        deadline: Long = Long.MAX_VALUE,
        progress: (String) -> Unit = {},
    ): String {
        if (!running.compareAndSet(false, true)) return "SYNC: already running"
        cancelled.set(false)
        try {
            return doRun(ctx, deadline, progress)
        } finally {
            running.set(false)
        }
    }

    private fun doRun(ctx: Context, deadline: Long, progress: (String) -> Unit): String {
        Backend.ensureConnected(ctx)
        val store = LabelStore.get(ctx)
        val imgs = Gallery.list(ctx)
        if (imgs.isEmpty()) return "SYNC: gallery empty or permission missing"

        // 1. Content hash per image, cached by MediaStore id + size + modified time.
        val byHash = LinkedHashMap<String, Gallery.Img>()
        var hashed = 0
        var hashFailed = 0
        for (im in imgs) {
            if (System.currentTimeMillis() > deadline) break
            if (stopAsked()) return "SYNC: stopped by you while reading photos ($hashed new read; nothing is lost, the next scan carries on)"
            val cached = store.cachedHash(im.id, im.size, im.modified)
            val h: String = if (cached != null) {
                cached
            } else {
                val fresh = try { Gallery.sha256(ctx, im) } catch (_: Exception) { null }
                if (fresh == null) {
                    hashFailed++
                    continue
                }
                store.putHash(im.id, im.size, im.modified, fresh)
                hashed++
                if (hashed % 250 == 0) progress("sync: step 1/2, reading photos: ${byHash.size + 1} of ${imgs.size}")
                fresh
            }
            if (!byHash.containsKey(h)) byHash[h] = im
        }

        // Tell the server which photos are on this phone (for its summary and photo list).
        // Only hashes are sent. A failure here does not stop the scan.
        if (System.currentTimeMillis() <= deadline) {
            try {
                progress("sync: ${ServerSync.sendInventory(ctx, byHash.keys)}")
            } catch (e: Exception) {
                progress("sync: photo list not sent to the server: ${e.message?.take(150)}")
            }
        }

        // 2. Labels the server already has (earlier run, or the same image elsewhere).
        val broken = Rules.unreadable(ctx)
        val missing = byHash.keys.filter { !store.hasLabel(it) && it !in broken }
        val unknown = ArrayList<String>()
        var fromServer = 0
        for (chunk in missing.chunked(1000)) {
            val res = Backend.lookup(ctx, chunk)
            val known = res.getJSONObject("known")
            for (h in known.keys()) {
                store.putLabel(h, known.getJSONObject(h))
                fromServer++
            }
            val unk = res.getJSONArray("unknown")
            for (i in 0 until unk.length()) unknown.add(unk.getString(i))
        }
        progress(
            "sync: ${byHash.size - missing.size} already labeled on this phone, $fromServer reused from the server " +
                "(MongoDB, no upload, no AI tokens), ${unknown.size} new for the AI",
        )
        if (unknown.isNotEmpty()) progress("sync: uploading thumbnails for ${unknown.size} new images")

        // 3. Thumbnails for the rest, in uploads of at most MAX_ITEMS images / MAX_BYTES.
        var classified = 0
        var failed = 0
        var batches = 0
        var failsInRow = 0
        var stop: String? = null
        val items = ArrayList<Pair<String, Gallery.Img>>()
        val thumbs = HashMap<String, ByteArray>()
        var bytes = 0
        val retry = LinkedHashSet<String>()
        // Photos no program can open: listed as such, and not tried again every night.
        val noPicture = ArrayList<String>()
        val whyFailed = HashMap<String, Int>()

        fun flush(): String? {
            if (items.isEmpty()) return null
            val o = upload(ctx, items.toList(), thumbs, store, progress)
            items.clear()
            thumbs.clear()
            bytes = 0
            classified += o.classified
            failed += o.failed
            retry.addAll(o.retry)
            batches++
            val fatal = o.fatal
            if (fatal != null) return "server problem: $fatal"
            val err = o.error
            if (o.classified == 0 && err != null) {
                failsInRow++
                progress("sync: upload failed ($failsInRow/$MAX_FAILS_IN_A_ROW in a row): ${err.take(200)}")
                if (failsInRow >= MAX_FAILS_IN_A_ROW) return "$MAX_FAILS_IN_A_ROW uploads failed in a row: ${err.take(200)}"
            } else {
                failsInRow = 0
                if (err != null) progress("sync: part of an upload failed: ${err.take(200)}")
            }
            progress("sync: step 2/2, AI labeled $classified of ${unknown.size} new photos")
            return null
        }

        for (h in unknown) {
            if (System.currentTimeMillis() > deadline) { stop = "time limit"; break }
            if (stopAsked()) { stop = "stopped by you"; break }
            val im = byHash[h] ?: continue
            val t = try {
                Gallery.thumbJpeg(ctx, im)
            } catch (e: Throwable) { // also a photo too large for the memory: the rest goes on
                failed++
                if (e is Gallery.Unreadable) noPicture.add(h)
                whyFailed[e.javaClass.simpleName] = (whyFailed[e.javaClass.simpleName] ?: 0) + 1
                continue
            }
            if (items.isNotEmpty() && (items.size >= MAX_ITEMS || bytes + t.size > MAX_BYTES)) {
                stop = flush()
                if (stop != null) break
            }
            items.add(h to im)
            thumbs[h] = t
            bytes += t.size
        }
        if (stop == null) stop = flush()
        if (whyFailed.isNotEmpty()) progress("sync: no small picture for ${whyFailed.values.sum()} photos: $whyFailed")
        Rules.addUnreadable(ctx, noPicture)

        // 4. Images the server was still working on, or whose upload timed out: the server
        //    usually finished them, so first just ask for their labels (no upload, no tokens),
        //    then upload whatever is still missing one more time.
        if (stop == null && retry.isNotEmpty()) {
            progress("sync: collecting ${retry.size} labels the server finished after replying")
            var recovered = 0
            for (round in 1..3) {
                if (retry.isEmpty() || System.currentTimeMillis() > deadline || stopAsked()) break
                // Wait in short steps so Stop scan answers quickly.
                val until = System.currentTimeMillis() + (if (round == 1) 20_000L else 30_000L)
                while (System.currentTimeMillis() < until && !stopAsked()) {
                    try { Thread.sleep(500) } catch (_: InterruptedException) { break }
                }
                if (stopAsked()) break
                try {
                    for (chunk in retry.toList().chunked(1000)) {
                        val known = Backend.lookup(ctx, chunk).getJSONObject("known")
                        for (h in known.keys()) {
                            store.putLabel(h, known.getJSONObject(h))
                            retry.remove(h)
                            recovered++
                        }
                    }
                } catch (e: Exception) {
                    progress("sync: could not collect labels yet: ${e.message?.take(150)}")
                }
            }
            classified += recovered
            failed = (failed - recovered).coerceAtLeast(0)
            if (retry.isNotEmpty() && System.currentTimeMillis() <= deadline && !stopAsked()) {
                progress("sync: uploading ${retry.size} again")
                val again = retry.toList()
                retry.clear()
                // Their first failure is uncounted; the re-upload counts each one again.
                failed = (failed - again.size).coerceAtLeast(0)
                val before = classified
                for (h in again) {
                    val im = byHash[h]
                    val t = if (im == null) null else try { Gallery.thumbJpeg(ctx, im) } catch (_: Throwable) { null }
                    if (im == null || t == null) { failed++; continue }
                    if (items.isNotEmpty() && (items.size >= MAX_ITEMS || bytes + t.size > MAX_BYTES)) {
                        stop = flush()
                        if (stop != null) break
                    }
                    items.add(h to im)
                    thumbs[h] = t
                    bytes += t.size
                }
                if (stop == null) stop = flush()
                recovered += classified - before
            }
            progress("sync: recovered $recovered labels; ${retry.size} still waiting (the next scan picks them up)")
        }

        val left = unknown.size - classified
        ServerSync.report(ctx, "scan", classified, failed = failed)
        return "SYNC: gallery=${imgs.size} unique=${byHash.size} newlyHashed=$hashed hashFailed=$hashFailed " +
            "fromServer=$fromServer classified=$classified failed=$failed left=$left" +
            (if (stop != null) " stopped=($stop)" else "") +
            (if (stopAsked()) "\nScan stopped by you. Labels so far are saved; Scan photos carries on from here."
            else "\nScan done. See Home and the photo list to choose what to remove.")
    }

    /**
     * Sends one upload and saves the labels it returns. A 413 (body too large for a proxy)
     * splits the upload in half and retries; other failures are reported, not thrown,
     * so one bad upload does not end the whole sync.
     */
    private fun upload(
        ctx: Context,
        items: List<Pair<String, Gallery.Img>>,
        thumbs: Map<String, ByteArray>,
        store: LabelStore,
        progress: (String) -> Unit,
    ): Outcome {
        val o = Outcome()
        try {
            val res = Backend.classify(ctx, items, thumbs)
            val results = res.getJSONArray("results")
            for (i in 0 until results.length()) {
                val r = results.getJSONObject(i)
                store.putLabel(r.getString("hash"), r)
                o.classified++
            }
            val errors = res.optJSONArray("errors")
            if (errors != null && errors.length() > 0) {
                o.failed += errors.length()
                for (i in 0 until errors.length()) {
                    val e = errors.getJSONObject(i)
                    if (e.optBoolean("retryable", false)) o.retry.add(e.optString("hash"))
                }
                val pending = (0 until errors.length()).count { errors.getJSONObject(it).optBoolean("pending", false) }
                val first = errors.getJSONObject(0).optString("error").take(200)
                if (pending == errors.length()) {
                    progress("sync: $pending still with the AI on the server, collected at the end")
                } else {
                    progress("sync: ${errors.length()} failed in this upload, e.g. $first")
                }
                // Bad API key or unknown model on the server: every later upload would fail too.
                if ((0 until errors.length()).any { errors.getJSONObject(it).optBoolean("fatal", false) }) {
                    o.fatal = first
                }
            }
        } catch (e: Backend.ApiException) {
            if (e.code == 413 && items.size > 1) {
                val half = items.size / 2
                for (part in listOf(items.subList(0, half), items.subList(half, items.size))) {
                    val p = upload(ctx, part, thumbs, store, progress)
                    o.classified += p.classified
                    o.failed += p.failed
                    o.retry.addAll(p.retry)
                    if (p.error != null) o.error = p.error
                    if (p.fatal != null) {
                        o.fatal = p.fatal
                        break
                    }
                }
            } else {
                o.failed += items.size
                o.error = e.message
                if (e.code == 401) o.fatal = "device token refused; the app registers again on the next scan"
                // Proxy timeouts and server hiccups (502/503/504): the server may still finish these.
                if (e.code == 408 || e.code == 429 || e.code >= 500) o.retry.addAll(items.map { it.first })
            }
        } catch (e: Exception) {
            // Timeouts and dropped connections: report and let the next upload try.
            o.failed += items.size
            o.error = e.message ?: e.javaClass.simpleName
            o.retry.addAll(items.map { it.first })
        }
        return o
    }
}
