package com.sift.clean

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gets an AI label for every gallery image: hash each image (cached), ask the
 * server which hashes it already knows, and upload 512px thumbnails only for the
 * unknown ones. Each label is saved as it arrives, so it is safe to stop and re-run.
 */
object Sync {
    private const val BATCH = 16
    private val running = AtomicBoolean(false)

    fun unmetered(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun run(
        ctx: Context,
        deadline: Long = Long.MAX_VALUE,
        wifiOnly: Boolean = true,
        progress: (String) -> Unit = {},
    ): String {
        if (!running.compareAndSet(false, true)) return "SYNC: already running"
        try {
            return doRun(ctx, deadline, wifiOnly, progress)
        } finally {
            running.set(false)
        }
    }

    private fun doRun(ctx: Context, deadline: Long, wifiOnly: Boolean, progress: (String) -> Unit): String {
        if (!Backend.isConnected(ctx)) return "SYNC skipped: backend not connected"
        if (wifiOnly && !unmetered(ctx)) return "SYNC skipped: not on Wi-Fi (untick 'Wi-Fi only' to use mobile data)"
        val store = LabelStore.get(ctx)
        val imgs = Gallery.list(ctx)
        if (imgs.isEmpty()) return "SYNC: gallery empty or permission missing"

        // 1. Content hash per image, cached by MediaStore id + size + modified time.
        val byHash = LinkedHashMap<String, Gallery.Img>()
        var hashed = 0
        var hashFailed = 0
        for (im in imgs) {
            if (System.currentTimeMillis() > deadline) break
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
                if (hashed % 250 == 0) progress("sync: hashed $hashed new images")
                fresh
            }
            if (!byHash.containsKey(h)) byHash[h] = im
        }

        // 2. Labels the server already has (earlier run, or the same image elsewhere).
        val missing = byHash.keys.filter { !store.hasLabel(it) }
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
        if (unknown.isNotEmpty()) progress("sync: ${unknown.size} images need the AI, uploading thumbnails")

        // 3. Thumbnails for the rest, in small batches.
        var classified = 0
        var failed = 0
        var batches = 0
        var stop: String? = null
        for (batch in unknown.chunked(BATCH)) {
            if (System.currentTimeMillis() > deadline) { stop = "time limit"; break }
            if (wifiOnly && !unmetered(ctx)) { stop = "left Wi-Fi"; break }
            val items = ArrayList<Pair<String, Gallery.Img>>()
            val thumbs = HashMap<String, ByteArray>()
            for (h in batch) {
                val im = byHash[h] ?: continue
                try {
                    thumbs[h] = Gallery.thumbJpeg(ctx, im)
                    items.add(h to im)
                } catch (_: Exception) {
                    failed++
                }
            }
            if (items.isEmpty()) continue

            val res = Backend.classify(ctx, items, thumbs)
            val results = res.getJSONArray("results")
            for (i in 0 until results.length()) {
                val r = results.getJSONObject(i)
                store.putLabel(r.getString("hash"), r)
                classified++
            }
            val errors = res.optJSONArray("errors")
            if (errors != null && errors.length() > 0) {
                failed += errors.length()
                val first = errors.getJSONObject(0).optString("error").take(200)
                progress("sync: ${errors.length()} failed in this batch, e.g. $first")
                // Bad API key or unknown model on the server: every later batch would fail too.
                if ((0 until errors.length()).any { errors.getJSONObject(it).optBoolean("fatal", false) }) {
                    stop = "server problem: $first"
                    break
                }
            }
            batches++
            if (batches % 5 == 0) progress("sync: $classified/${unknown.size} classified")
        }

        val left = unknown.size - classified
        return "SYNC: gallery=${imgs.size} unique=${byHash.size} newlyHashed=$hashed hashFailed=$hashFailed " +
            "fromServer=$fromServer classified=$classified failed=$failed left=$left" +
            (if (stop != null) " stopped=($stop)" else "")
    }
}
