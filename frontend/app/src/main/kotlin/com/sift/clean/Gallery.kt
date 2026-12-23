package com.sift.clean

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Reads the whole image gallery via MediaStore (camera included), makes thumbnails and hashes. */
object Gallery {
    const val THUMB_PX = 512

    class Img(
        val id: Long,
        val bucket: String,
        val size: Long,
        val width: Int,
        val height: Int,
        val rel: String,
        val path: String,
        /** DATE_MODIFIED in seconds; with id and size it tells when a cached hash is stale. */
        val modified: Long,
        /** DATE_ADDED in seconds: when the photo came to this phone (a copied photo keeps its old date in [modified]). */
        val added: Long = modified,
    )

    fun uri(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    fun list(ctx: Context): List<Img> {
        val out = ArrayList<Img>()
        val proj = arrayListOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.DATA,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_ADDED,
        )
        // RELATIVE_PATH exists from Android 10; on older versions it is derived from DATA.
        val hasRel = Build.VERSION.SDK_INT >= 29
        if (hasRel) proj.add(MediaStore.Images.Media.RELATIVE_PATH)
        ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj.toTypedArray(), null, null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(5) ?: ""
                val rel = if (hasRel) c.getString(8) ?: "" else File(path).parent ?: ""
                out.add(
                    Img(
                        c.getLong(0), c.getString(1) ?: "(none)", c.getLong(2),
                        c.getInt(3), c.getInt(4), rel, path, c.getLong(6), c.getLong(7),
                    ),
                )
            }
        }
        return out
    }

    /** 512px JPEG thumbnail: the only image data that ever leaves the phone. */
    fun thumbJpeg(ctx: Context, im: Img): ByteArray {
        var bmp: Bitmap = if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(uri(im.id), Size(THUMB_PX, THUMB_PX), null)
        } else {
            val o = BitmapFactory.Options().apply { inSampleSize = sampleSize(im) }
            BitmapFactory.decodeFile(im.path, o) ?: throw IllegalStateException("decode failed")
        }
        val longSide = maxOf(bmp.width, bmp.height)
        if (longSide > THUMB_PX) {
            val s = THUMB_PX.toFloat() / longSide
            val scaled = Bitmap.createScaledBitmap(
                bmp, maxOf(1, (bmp.width * s).toInt()), maxOf(1, (bmp.height * s).toInt()), true,
            )
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 70, bos)
        bmp.recycle()
        return bos.toByteArray()
    }

    private fun sampleSize(im: Img): Int {
        val longSide = maxOf(im.width, im.height)
        if (longSide <= 0) return 4
        var s = 1
        while (longSide / (s * 2) >= THUMB_PX) s *= 2
        return s
    }

    /** SHA-256 of the original file bytes, as lowercase hex. */
    fun sha256(ctx: Context, im: Img): String {
        val s = ctx.contentResolver.openInputStream(uri(im.id)) ?: throw IllegalStateException("cannot open image")
        return s.use { sha256(it) }
    }

    fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        val sb = StringBuilder(64)
        for (b in md.digest()) sb.append(String.format("%02x", b.toInt() and 0xff))
        return sb.toString()
    }

    fun scanSummary(ctx: Context): String {
        val imgs = list(ctx)
        if (imgs.isEmpty()) return "Gallery: no images found (is the gallery permission granted?)"
        val totalMb = imgs.sumOf { it.size } / 1048576.0
        val byBucket = imgs.groupBy { it.bucket }
            .map { (b, l) -> Triple(b, l.size, l.sumOf { it.size } / 1048576.0) }
            .sortedByDescending { it.second }
        val camera = imgs.count { it.rel.startsWith("DCIM/Camera", true) || it.bucket.equals("Camera", true) }
        // Cheap duplicate guess from metadata alone (same bytes + same dimensions).
        val distinct = imgs.map { Triple(it.size, it.width, it.height) }.toSet().size
        val sb = StringBuilder()
        sb.append("GALLERY: ${imgs.size} images, %.0f MB total\n".format(totalMb))
        sb.append("Camera folder: $camera images\n")
        sb.append("Possible duplicates (same size+dimensions): ${imgs.size - distinct}\n")
        sb.append("Top folders:\n")
        byBucket.take(15).forEach { sb.append("  ${it.first}: ${it.second} images, %.0f MB\n".format(it.third)) }
        return sb.toString()
    }

    /** Thumbnail + SHA-256 timing on an evenly spread sample, extrapolated to the full gallery. */
    fun benchmark(ctx: Context, sample: Int = 60): String {
        val imgs = list(ctx)
        if (imgs.isEmpty()) return "Speed test: gallery empty or permission missing"
        val step = maxOf(1, imgs.size / sample)
        val picks = imgs.filterIndexed { i, _ -> i % step == 0 }.take(sample)

        var thumbMs = 0L; var hashMs = 0L; var thumbBytes = 0L; var origBytes = 0L; var fail = 0
        for (im in picks) {
            try {
                val t0 = System.nanoTime()
                val jpeg = thumbJpeg(ctx, im)
                thumbMs += (System.nanoTime() - t0) / 1_000_000
                thumbBytes += jpeg.size

                val h0 = System.nanoTime()
                sha256(ctx, im)
                hashMs += (System.nanoTime() - h0) / 1_000_000
                origBytes += im.size
            } catch (e: Exception) {
                fail++
            }
        }
        val ok = (picks.size - fail).coerceAtLeast(1)
        val avgThumb = thumbMs.toDouble() / ok
        val avgHash = hashMs.toDouble() / ok
        val avgKb = thumbBytes / 1024.0 / ok
        val avgMb = origBytes / 1048576.0 / ok
        val n = imgs.size
        val mins = n * (avgThumb + avgHash) / 1000.0 / 60.0
        return "SPEED TEST (${picks.size} images, $fail failed)\n" +
            "  thumbnail 512px: %.0f ms/img, %.0f KB/img\n".format(avgThumb, avgKb) +
            "  sha256 of original: %.0f ms/img (avg original %.1f MB)\n".format(avgHash, avgMb) +
            "  Poori gallery ($n images), 1 thread: ~%.1f min on-device\n".format(mins) +
            "  Thumbnails upload total: ~%.0f MB\n".format(n * avgKb / 1024.0)
    }
}
