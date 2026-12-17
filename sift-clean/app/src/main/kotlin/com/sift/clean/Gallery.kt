package com.sift.clean

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Reads the whole image gallery via MediaStore (camera included) and measures speed. */
object Gallery {

    class Img(
        val id: Long,
        val bucket: String,
        val size: Long,
        val width: Int,
        val height: Int,
        val rel: String,
        val path: String,
    )

    fun list(ctx: Context): List<Img> {
        val out = ArrayList<Img>()
        val proj = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATA,
        )
        ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, null, null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                out.add(
                    Img(
                        c.getLong(0), c.getString(1) ?: "(none)", c.getLong(2),
                        c.getInt(3), c.getInt(4), c.getString(5) ?: "", c.getString(6) ?: "",
                    ),
                )
            }
        }
        return out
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
        val md = MessageDigest.getInstance("SHA-256")
        for (im in picks) {
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, im.id)
            try {
                val t0 = System.nanoTime()
                val bmp: Bitmap = if (Build.VERSION.SDK_INT >= 29) {
                    ctx.contentResolver.loadThumbnail(uri, Size(512, 512), null)
                } else {
                    val o = BitmapFactory.Options().apply { inSampleSize = 4 }
                    BitmapFactory.decodeFile(im.path, o) ?: throw Exception("decode null")
                }
                val bos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                thumbMs += (System.nanoTime() - t0) / 1_000_000
                thumbBytes += bos.size()

                val h0 = System.nanoTime()
                md.reset()
                ctx.contentResolver.openInputStream(uri)?.use { s ->
                    val buf = ByteArray(65536)
                    while (true) { val n = s.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
                }
                md.digest()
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
