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
    fun apply(src: Bitmap, o: Int, mirror: Boolean = false): Bitmap {
        val m = Matrix()
        when (o) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postScale(-1f, 1f); m.postRotate(270f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postScale(-1f, 1f); m.postRotate(90f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> if (!mirror) return src
        }
        if (mirror) m.postScale(-1f, 1f)          // extra left-right mirroring on top of the EXIF orientation
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, false)   // pure flip/rotation: no filtering needed
    }

    /** Decodes an image no larger than [maxSide] on its longest side, correctly rotated and mirrored. */
    fun decodeOriented(ctx: Context, uri: Uri, maxSide: Int): Bitmap? = decodeWith(ctx, uri, maxSide, orientation(ctx, uri))

    /** Decodes the raw pixels (no EXIF applied) down to about [maxSide], then applies EXIF orientation [o]. */
    fun decodeWith(ctx: Context, uri: Uri, maxSide: Int, o: Int, relaxed: Boolean = false, mirror: Boolean = false): Bitmap? {
        val bmp = decodeRaw(ctx, uri, maxSide, relaxed) ?: return null
        val out = apply(bmp, o, mirror)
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

    // ---- "show it the way the grid thumbnail shows it" ------------------------------------------------------
    // Some camera apps ("mirror front camera") leave the pixels un-mirrored and the EXIF orientation at "normal",
    // while the thumbnail the system makes is mirrored. So the viewer compares the picture with that thumbnail and
    // mirrors it when that is what makes them look alike. Rotation is never touched, only the mirroring is decided.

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

    private fun pickMirror(ctx: Context, uri: Uri, declared: Int, reference: Bitmap?): Boolean {
        if (reference == null) return false
        return try {
            val small = decodeRaw(ctx, uri, 96) ?: return false
            val ref = signature(reference)
            val dPlain = diff(signature(apply(small, declared)), ref)
            val dMirror = diff(signature(apply(small, declared, mirror = true)), ref)
            dMirror * 1.2f + 2f < dPlain
        } catch (_: Throwable) {
            false
        }
    }

    // The decision is made once per file (it costs a thumbnail lookup) and remembered, also across app restarts.
    private val choice = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** [size] is the file length the caller already knows (Media.size): then no file has to be opened to build the key. */
    private fun choiceKey(ctx: Context, uri: Uri, size: Long = -1L): String {
        val len = if (size >= 0L) size else try {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        } catch (_: Throwable) {
            -1L
        }
        return "$uri|$len"
    }

    private fun choicePrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("mirror_choice", Context.MODE_PRIVATE)

    /** True when this picture has to be shown mirrored to look like its thumbnail. Cheap after the first call. */
    fun needsMirror(ctx: Context, uri: Uri, size: Long = -1L): Boolean {
        val key = choiceKey(ctx, uri, size)
        choice[key]?.let { return it }
        val prefs = choicePrefs(ctx)
        if (prefs.contains(key)) return prefs.getBoolean(key, false).also { choice[key] = it }
        val v = pickMirror(ctx, uri, orientation(ctx, uri), ThumbFetcher.reference(ctx, uri, 128))
        choice[key] = v
        prefs.edit().putBoolean(key, v).apply()
        // The picture has just been found to need a correction: every copy of it that was cached BEFORE this decision
        // (thumbnail, preview, full size) is stale. A new version number makes all of them reload with the correction,
        // so the viewer never shows the old copy for a moment and then swaps to the corrected one.
        if (v) try { ImageVersion.bump(android.content.ContentUris.parseId(uri)) } catch (_: Throwable) {}
        return v
    }

    /** The remembered decision, or null if this picture has not been examined yet. Never does any decoding. */
    fun peekMirror(ctx: Context, uri: Uri, size: Long = -1L): Boolean? {
        val key = choiceKey(ctx, uri, size)
        choice[key]?.let { return it }
        val prefs = choicePrefs(ctx)
        return if (prefs.contains(key)) prefs.getBoolean(key, false).also { choice[key] = it } else null
    }

    /** After the app itself rewrote the file (pixels baked in) the new file needs no extra mirroring. */
    fun forgetMirror(ctx: Context, uri: Uri) {
        val key = choiceKey(ctx, uri)
        choice[key] = false
        choicePrefs(ctx).edit().putBoolean(key, false).apply()
    }

    /**
     * The picture exactly as the grid thumbnail shows it: viewer, editor and "save rotation" all decode through here,
     * so none of them can end up mirrored differently from the thumbnail.
     */
    fun decodeDisplay(ctx: Context, uri: Uri, maxSide: Int): Bitmap? =
        decodeWith(ctx, uri, maxSide, orientation(ctx, uri), relaxed = maxSide in 1..4096, mirror = needsMirror(ctx, uri))
}
