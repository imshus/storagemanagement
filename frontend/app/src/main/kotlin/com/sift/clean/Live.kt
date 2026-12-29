package com.sift.clean

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Notices by itself what changes on the phone while a page is on screen: a new photo, a file that WhatsApp has saved,
 * something deleted in another app. [files] reads the lists again; [space] gets the free space every few seconds when
 * it is another. [busy]: Swift itself is moving files, and the lists are read when that is done.
 */
class Live(private val ctx: Context, private val space: (Long) -> Unit = {}, private val busy: () -> Boolean = { false }, /** The page reads its files itself each time it comes back. */ private val fresh: Boolean = false, private val files: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var on = false
    /** The phone's own number for the state of its list of files, from when this page was left. */
    private var state = -1L
    private var free = -1L
    /** The free space when the files were read last. */
    private var readFree = -1L
    private var readAt = 0L
    private var since = 0L

    private val read: Runnable = object : Runnable {
        override fun run() {
            if (!on) return
            if (busy()) { main.postDelayed(this, 1500); return }
            since = 0
            readAt = System.currentTimeMillis()
            readFree = free
            files()
        }
    }

    private val eye = object : ContentObserver(main) { override fun onChange(self: Boolean, uri: Uri?) = changed(GAP) }

    /** Something is different: read when it has been quiet for a moment, but not more often than every [gap], and not later than [MOST] when it goes on and on. */
    private fun changed(gap: Long) {
        val now = System.currentTimeMillis()
        if (since == 0L) since = now
        main.removeCallbacks(read)
        main.postDelayed(read, maxOf(minOf(QUIET, since + MOST - now), readAt + gap - now, 0L))
    }

    private val look: Runnable = object : Runnable {
        override fun run() {
            if (!on) return
            pool.execute {
                val f = Stock.free(ctx)
                main.post {
                    if (!on) return@post
                    if (free < 0) { free = f; readFree = f }
                    if (abs(f - free) >= STEP) { free = f; space(f) }
                    // Files that Android's list does not know of, such as documents in WhatsApp's own folders.
                    // What Android has told about already comes sooner.
                    if (since == 0L && abs(f - readFree) >= 8 * STEP) changed(SLOW)
                }
            }
            main.postDelayed(this, EVERY)
        }
    }

    fun start() {
        if (on) return
        on = true
        try { ctx.contentResolver.registerContentObserver(MEDIA, true, eye) } catch (e: Exception) { CleanLog.add("LIVE: ${e.javaClass.simpleName}") }
        readAt = System.currentTimeMillis()
        val was = state
        if (was >= 0 && !fresh) pool.execute { val now = state(ctx); if (now != was) main.post { if (on) changed(0) } }
        main.post(look)
    }

    fun stop() {
        if (!on) return
        on = false
        since = 0
        ctx.contentResolver.unregisterContentObserver(eye)
        main.removeCallbacks(read)
        main.removeCallbacks(look)
        pool.execute { val now = state(ctx); main.post { if (!on) state = now } }
    }

    private fun state(ctx: Context): Long = try { if (Build.VERSION.SDK_INT >= 30) MediaStore.getGeneration(ctx, MediaStore.VOLUME_EXTERNAL) else 0L } catch (_: Exception) { -1L }

    private companion object {
        /** Everything in the phone's list of files. Android 8 and 9 know the address, but not its name MediaStore.AUTHORITY_URI. */
        val MEDIA: Uri = Uri.parse("content://media")
        const val QUIET = 1200L
        const val MOST = 5000L
        /** Reading everything takes a few seconds, so there is some time between two readings. */
        const val GAP = 6000L
        const val SLOW = 20_000L
        const val EVERY = 3000L
        const val STEP = 1_000_000L
        val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "live").apply { isDaemon = true } }
    }
}
