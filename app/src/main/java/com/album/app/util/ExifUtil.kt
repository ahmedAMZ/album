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
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, false)   // pure flip/rotation: no filtering needed
    }

    /** Decodes an image no larger than [maxSide] on its longest side, correctly rotated and mirrored. */
    fun decodeOriented(ctx: Context, uri: Uri, maxSide: Int): Bitmap? = decodeWith(ctx, uri, maxSide, orientation(ctx, uri))

    /** Decodes the raw pixels (no EXIF applied) down to about [maxSide], then applies EXIF orientation [o]. */
    fun decodeWith(ctx: Context, uri: Uri, maxSide: Int, o: Int, relaxed: Boolean = false): Bitmap? {
        val bmp = decodeRaw(ctx, uri, maxSide, relaxed) ?: return null
        val out = apply(bmp, o)
        if (out !== bmp) bmp.recycle()
        return out
    }

    /**
     * [relaxed] (used for the big viewer picture): the sample size may land slightly under [maxSide] instead of
     * decoding up to twice as many pixels and shrinking them again - far less memory and time on a weak phone.
     */
    private fun decodeRaw(ctx: Context, uri: Uri, maxSide: Int, relaxed: Boolean = false): Bitmap? {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val longestSrc = max(bounds.outWidth, bounds.outHeight)
        val need = if (relaxed) maxSide * 0.7f else maxSide.toFloat()
        var sample = 1
        while (longestSrc / (sample * 2f) >= need) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val longest = max(bmp.width, bmp.height)
        val limit = if (relaxed) maxSide * 1.3f else maxSide.toFloat()
        if (longest > limit) {
            val f = maxSide.toFloat() / longest
            val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt().coerceAtLeast(1), (bmp.height * f).toInt().coerceAtLeast(1), true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        return bmp
    }

    /**
     * The picture the way the grid thumbnail shows it: the grid thumbnail and the viewer / editor / "save rotation"
     * all apply the orientation stored in the file (rotation AND mirroring), read once, so they always agree.
     */
    fun decodeDisplay(ctx: Context, uri: Uri, maxSide: Int): Bitmap? =
        decodeWith(ctx, uri, maxSide, orientation(ctx, uri), relaxed = maxSide in 1..4096)
}
