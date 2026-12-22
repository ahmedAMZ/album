package com.album.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Persistent, version-aware cache for the exact thumbnails rendered by the gallery. */
object ThumbnailDiskCache {
    private val locks = ConcurrentHashMap<String, Any>()

    // The stamp needs a database query (an IPC call); remembered for a minute so a thumbnail costs none after the first.
    private val stamps = ConcurrentHashMap<String, Pair<Long, String>>()

    /** Forget the remembered stamps of one picture (its file changed). */
    fun forget(id: Long) {
        val tail = "/$id"
        stamps.keys.removeAll { it.endsWith(tail) }
    }

    private fun sourceStamp(ctx: Context, uri: Uri): String {
        val key = uri.toString()
        val now = android.os.SystemClock.elapsedRealtime()
        stamps[key]?.let { if (now - it.first < 60_000L) return it.second }
        val s = queryStamp(ctx, uri)
        if (stamps.size > 20_000) stamps.clear()
        stamps[key] = now to s
        return s
    }

    private fun queryStamp(ctx: Context, uri: Uri): String {
        return try {
            ctx.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) "${c.getLong(0)}:${c.getLong(1)}" else "unknown"
            } ?: "unknown"
        } catch (_: Throwable) { "unknown" }
    }

    private fun fileFor(ctx: Context, uri: Uri, px: Int, version: Int): File {
        // ImageVersion is intentionally not part of this persistent key: it is process-local and resets on restart.
        // Source metadata invalidates edited files; the persisted mirror decision distinguishes corrected pixels.
        val mirror = ExifUtil.peekMirror(ctx, uri) == true
        val raw = "$uri|$px|mirror=$mirror|${sourceStamp(ctx, uri)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val dir = File(ctx.filesDir, "thumbnail_cache")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$digest.jpg")
    }

    /** True when the thumbnail is already on disk. Unlike [read] it does not decode the picture. */
    fun has(ctx: Context, uri: Uri, px: Int, version: Int = 0): Boolean {
        val f = fileFor(ctx.applicationContext, uri, px, version)
        return f.isFile && f.length() > 0L
    }

    fun read(ctx: Context, uri: Uri, px: Int, version: Int = 0): Bitmap? {
        val f = fileFor(ctx.applicationContext, uri, px, version)
        if (!f.isFile || f.length() <= 0L) return null
        return try { BitmapFactory.decodeFile(f.absolutePath) ?: run { f.delete(); null } }
        catch (_: Throwable) { f.delete(); null }
    }

    fun write(ctx: Context, uri: Uri, px: Int, version: Int = 0, bitmap: Bitmap) {
        val f = fileFor(ctx.applicationContext, uri, px, version)
        if (f.isFile && f.length() > 0L) return
        val lock = locks.getOrPut(f.absolutePath) { Any() }
        synchronized(lock) {
            if (f.isFile && f.length() > 0L) return
            val tmp = File(f.parentFile, f.name + ".tmp")
            try {
                val safe = if (bitmap.config == Bitmap.Config.HARDWARE) {
                    bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
                } else bitmap
                tmp.outputStream().buffered().use { out ->
                    safe.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    out.flush()
                }
                if (safe !== bitmap) safe.recycle()
                if (!tmp.renameTo(f)) {
                    f.delete()
                    tmp.renameTo(f)
                }
            } catch (_: Throwable) { tmp.delete() }
        }
    }

    /** Creates the same orientation-corrected thumbnail used by ThumbFetcher, then persists it. */
    suspend fun preload(ctx: Context, uri: Uri, px: Int = THUMB_PX) {
        val app = ctx.applicationContext
        val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull().orEmpty()
        val jpegLike = mime.contains("jpeg", true) || mime.contains("jpg", true) ||
            mime.contains("heic", true) || mime.contains("heif", true)

        // Resolve the mirror decision before checking the cache. Otherwise an old uncorrected thumbnail
        // created before the decision could be mistaken for the final cached version.
        if (jpegLike && ExifUtil.peekMirror(app, uri) == null) {
            runCatching { ExifUtil.needsMirror(app, uri) }
        }
        if (has(app, uri, px)) return

        val lockKey = "$uri|$px"
        val lock = locks.getOrPut(lockKey) { Any() }
        synchronized(lock) {
            if (has(app, uri, px)) return
            val bmp = try {
                val mirror = jpegLike && ExifUtil.peekMirror(app, uri) == true
                if (mime.startsWith("image/", true)) {
                    val orientation = ExifUtil.orientation(app, uri)
                    when {
                        mirror -> ExifUtil.decodeDisplay(app, uri, px)
                        ExifUtil.isFlipped(orientation) -> ExifUtil.decodeOriented(app, uri, px)
                        else -> app.contentResolver.loadThumbnail(uri, Size(px, px), null)
                    }
                } else {
                    app.contentResolver.loadThumbnail(uri, Size(px, px), null)
                }
            } catch (_: Throwable) { null }
            if (bmp != null) {
                write(app, uri, px, bitmap = bmp)
                bmp.recycle()
            }
        }
    }
}
