package com.sift.clean

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.widget.ImageView
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** Small pictures of photos, videos, stickers, PDFs (page 1) and the first words of other documents, for the lists and grids. */
object Thumbs {
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "thumbs").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
    /** Room for about four screens of the grid. */
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).coerceIn(24L shl 20, 64L shl 20).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val sizes = java.util.concurrent.CopyOnWriteArraySet<Int>()
    private val IMAGE = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp", "avif")
    private val VIDEO = setOf("mp4", "3gp", "3g2", "mkv", "webm", "mov", "avi", "m4v", "mpg", "mpeg", "ts", "mts", "m2ts", "flv", "wmv")

    /** Documents that are drawn as a small white page with their first words. */
    private val WORDS = setOf("doc", "docx", "docm", "dotx", "dot", "rtf", "odt", "txt", "md", "xlsx", "xlsm", "xls", "ods", "csv", "ppt", "pptx", "odp")

    /** By its name; a file without an ending by its content, once somebody has looked. */
    private fun ext(path: String) = FileType.ending(path).ifEmpty { FileSign.known(path) }
    fun isVideo(path: String) = ext(path) in VIDEO
    fun isImage(path: String) = ext(path) in IMAGE
    private fun isPdf(path: String) = ext(path) == "pdf"
    fun has(path: String) = ext(path).let { it in IMAGE || it in VIDEO || it == "pdf" || it in WORDS }

    /** Puts the picture of [path] into [img] now or a moment later; [ready] is told if there is one. */
    fun into(ctx: Context, img: ImageView, path: String, id: Long, px: Int, ready: (Boolean) -> Unit) {
        img.tag = path
        // A play mark tells a video from a photo.
        img.foreground = if (isVideo(path)) ctx.getDrawable(R.drawable.ic_play_mark) else null
        img.foregroundGravity = Gravity.CENTER
        if (!has(path)) { img.setImageDrawable(null); return ready(false) }
        val key = "$path@$px"
        sizes.add(px)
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
            // The top of the page: the middle of most papers looks the same.
            ext(path) in WORDS -> Docs.preview(File(path), ext(path))?.takeIf { it.isNotBlank() }?.let { page(it, px) }
            isPdf(path) -> Pictures.pdf(File(path), 0, px * 3 / 2)?.let { b -> Bitmap.createBitmap(b, 0, 0, b.width, minOf(b.width, b.height)) }
            isVideo(path) && Build.VERSION.SDK_INT >= 29 ->
                if (id >= 0) ctx.contentResolver.loadThumbnail(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id), size, null)
                else ThumbnailUtils.createVideoThumbnail(File(path), size, null)
            isVideo(path) -> @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND)
            id >= 0 && Build.VERSION.SDK_INT >= 29 -> ctx.contentResolver.loadThumbnail(Gallery.uri(id), size, null)
            else -> decode(path, px)
        }
    } catch (_: Throwable) {
        if (ext(path) !in IMAGE) null else decode(path, px)
    }

    /** The first words of a document on a white page. */
    private fun page(text: String, px: Int): Bitmap {
        val t = text.replace(Regex("[ \\t\u00A0]+"), " ").replace(Regex("\\s*\\n\\s*"), "\n").trim().take(1200)
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.RGB_565)
        val c = android.graphics.Canvas(b)
        c.drawColor(android.graphics.Color.WHITE)
        val ink = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2B3040.toInt(); textSize = px / 16f }
        c.translate(px * .09f, px * .2f) // below the check box
        android.text.StaticLayout.Builder.obtain(t, 0, t.length, ink, (px * .84f).toInt()).setMaxLines(16).setLineSpacing(0f, 1.1f).build().draw(c)
        return b
    }

    // Larger than asked: the small pictures are cut to a square, and this is the long side here.
    private fun decode(path: String, px: Int): Bitmap? = try { Pictures.load(path, px * 3 / 2) } catch (_: Throwable) { null }

    /** One picture of a video for the whole screen. Reads the file: not on the main thread. */
    fun large(ctx: Context, path: String, id: Long, px: Int): Bitmap? = make(ctx, path, id, px)

    /** The small picture if it is there already, to show until the large one is read. */
    fun ready(path: String): Bitmap? = sizes.firstNotNullOfOrNull { cache.get("$path@$it") }
}
