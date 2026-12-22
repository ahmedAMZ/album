package com.album.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlin.math.max

/**
 * EXIF orientation helpers. Camera apps with "Mirror front camera" save the picture un-mirrored and store the
 * mirroring only as an EXIF flip flag (orientation 2/4/5/7). Viewers that ignore the flag show the old,
 * un-mirrored picture, so every decoder in the app must honour it.
 */
object ExifUtil {
    fun orientation(ctx: Context, uri: Uri): Int = try {
        ctx.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Throwable) {
        ExifInterface.ORIENTATION_NORMAL
    }

    fun isFlipped(o: Int) = o == ExifInterface.ORIENTATION_FLIP_HORIZONTAL || o == ExifInterface.ORIENTATION_FLIP_VERTICAL ||
        o == ExifInterface.ORIENTATION_TRANSPOSE || o == ExifInterface.ORIENTATION_TRANSVERSE

    /** Applies rotation AND mirroring for the given EXIF orientation. */
    fun apply(src: Bitmap, o: Int): Bitmap {
        val m = Matrix()
        when (o) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postScale(-1f, 1f); m.postRotate(270f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postScale(-1f, 1f); m.postRotate(90f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> return src
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /** Decodes an image no larger than [maxSide] on its longest side, correctly rotated and mirrored. */
    fun decodeOriented(ctx: Context, uri: Uri, maxSide: Int): Bitmap? = decodeWith(ctx, uri, maxSide, orientation(ctx, uri))

    /** Decodes the raw pixels (no EXIF applied) down to about [maxSide], then applies EXIF orientation [o]. */
    fun decodeWith(ctx: Context, uri: Uri, maxSide: Int, o: Int): Bitmap? {
        val bmp = decodeRaw(ctx, uri, maxSide) ?: return null
        return apply(bmp, o)
    }

    private fun decodeRaw(ctx: Context, uri: Uri, maxSide: Int): Bitmap? {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val longest = max(bmp.width, bmp.height)
        if (longest > maxSide) {
            val f = maxSide.toFloat() / longest
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt().coerceAtLeast(1), (bmp.height * f).toInt().coerceAtLeast(1), true)
        }
        return bmp
    }

    // ---- "show it the way the grid thumbnail shows it" ------------------------------------------------------

    private const val SIG = 24

    private fun signature(src: Bitmap): FloatArray {
        var b = src
        if (b.config == Bitmap.Config.HARDWARE) b = b.copy(Bitmap.Config.ARGB_8888, false)
        val s = Bitmap.createScaledBitmap(b, SIG, SIG, true)
        val px = IntArray(SIG * SIG)
        s.getPixels(px, 0, SIG, 0, 0, SIG, SIG)
        return FloatArray(px.size) { i ->
            val c = px[i]
            0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
        }
    }

    private fun diff(a: FloatArray, b: FloatArray): Float {
        var d = 0f
        for (i in a.indices) d += kotlin.math.abs(a[i] - b[i])
        return d / a.size
    }

    /**
     * Which of the 8 EXIF orientations makes the picture look like [reference] (the thumbnail the grid shows)?
     * The orientation written in the file is kept unless another one is clearly closer to the thumbnail.
     */
    private fun pickOrientation(ctx: Context, uri: Uri, declared: Int, reference: Bitmap?): Int {
        if (reference == null) return declared
        return try {
            val small = decodeRaw(ctx, uri, 96) ?: return declared
            val ref = signature(reference)
            val dec = if (declared in 1..8) declared else 1
            var best = dec
            var bestD = Float.MAX_VALUE
            var decD = Float.MAX_VALUE
            for (o in 1..8) {
                val d = diff(signature(apply(small, o)), ref)
                if (o == dec) decD = d
                if (d < bestD) { bestD = d; best = o }
            }
            if (decD <= bestD * 1.2f + 2f) declared else best
        } catch (_: Throwable) {
            declared
        }
    }

    /**
     * The picture exactly as the grid thumbnail shows it: viewer, editor and "save rotation" all decode through here,
     * so none of them can end up mirrored / turned differently from the thumbnail.
     */
    fun decodeDisplay(ctx: Context, uri: Uri, maxSide: Int): Bitmap? {
        val declared = orientation(ctx, uri)
        val o = pickOrientation(ctx, uri, declared, ThumbFetcher.reference(ctx, uri, 128))
        return decodeWith(ctx, uri, maxSide, o)
    }
}
