package com.sift.clean

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** Small pictures of photos, videos and stickers for the lists and grids. */
object Thumbs {
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "thumbs").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val IMAGE = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp", "avif")
    private val VIDEO = setOf("mp4", "3gp", "mkv", "webm", "mov", "avi", "m4v")

    private fun ext(path: String) = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
    fun isVideo(path: String) = ext(path) in VIDEO
    fun has(path: String) = ext(path) in IMAGE || isVideo(path)

    /** Puts the picture of [path] into [img] now or a moment later; [ready] is told if there is one. */
    fun into(ctx: Context, img: ImageView, path: String, id: Long, px: Int, ready: (Boolean) -> Unit) {
        img.tag = path
        if (!has(path)) { img.setImageDrawable(null); return ready(false) }
        val key = "$path@$px"
        cache.get(key)?.let { img.setImageBitmap(it); return ready(true) }
        img.setImageDrawable(null)
        ready(false)
        val app = ctx.applicationContext
        pool.execute {
            if (img.tag != path) return@execute // scrolled away
            val b = make(app, path, id, px) ?: return@execute
            cache.put(key, b)
            img.post { if (img.tag == path) { img.setImageBitmap(b); ready(true) } }
        }
    }

    private fun make(ctx: Context, path: String, id: Long, px: Int): Bitmap? = try {
        val size = Size(px, px)
        when {
            isVideo(path) && Build.VERSION.SDK_INT >= 29 ->
                if (id >= 0) ctx.contentResolver.loadThumbnail(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id), size, null)
                else ThumbnailUtils.createVideoThumbnail(File(path), size, null)
            isVideo(path) -> @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND)
            id >= 0 && Build.VERSION.SDK_INT >= 29 -> ctx.contentResolver.loadThumbnail(Gallery.uri(id), size, null)
            else -> decode(path, px)
        }
    } catch (_: Exception) {
        if (isVideo(path)) null else decode(path, px)
    }

    private fun decode(path: String, px: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var s = 1
        while (minOf(o.outWidth, o.outHeight) / (s * 2) >= px) s *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (_: Throwable) { null }
}
