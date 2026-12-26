package com.sift.clean

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.File

/** Reads a photo from its file, upright, and the pages of a PDF. */
object Pictures {
    /**
     * At most [px] on its long side; null when the file is no picture this phone can read. A photo
     * that is cut off is given as far as it goes. [screen]: only to be shown, so it may stay in the
     * graphics memory.
     */
    fun load(path: String, px: Int, screen: Boolean = false): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) try {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { d, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val long = maxOf(w, h)
                if (long > px) d.setTargetSize(maxOf(1, (w.toLong() * px / long).toInt()), maxOf(1, (h.toLong() * px / long).toInt()))
                if (!screen) d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.setOnPartialImageListener { true }
            }
        } catch (_: Exception) {}
        return try { old(path, px) } catch (_: Exception) { null }
    }

    /** One page of a PDF, [px] on its long side; null when there is no such page. [count] is told how many there are. */
    fun pdf(f: File, page: Int, px: Int, count: (Int) -> Unit = {}): Bitmap? =
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                count(r.pageCount)
                if (page >= r.pageCount) null else r.openPage(page).use { p ->
                    val k = px.toFloat() / maxOf(1, p.width, p.height)
                    val b = Bitmap.createBitmap(maxOf(1, (p.width * k).toInt()), maxOf(1, (p.height * k).toInt()), Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    b
                }
            }
        }

    private fun old(path: String, px: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / s > px) s *= 2
        val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val turn = when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f }
        return if (turn == 0f) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(turn) }, true)
    }
}
