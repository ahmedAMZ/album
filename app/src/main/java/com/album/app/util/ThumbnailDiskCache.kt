package com.album.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Size
import com.album.app.data.Media
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent cache of the thumbnails the gallery shows.
 *
 * A thumbnail's file name is made only from facts the app already has in its [Media] object:
 * `id-size-modified-px.jpg` (`...-px-m.jpg` when the picture has to be shown mirrored). Finding out whether a thumbnail exists is therefore one `File.isFile` call:
 * no file is opened, MediaStore is not asked anything and nothing is hashed. An edited picture has a new size / modified
 * time, so it automatically gets a new file; the old one is deleted by [prune].
 */
object ThumbnailDiskCache {
    private val locks = ConcurrentHashMap<String, Any>()
    @Volatile private var dirCache: File? = null

    private fun dir(ctx: Context): File =
        dirCache ?: File(ctx.applicationContext.filesDir, "thumbnail_cache").also { it.mkdirs(); dirCache = it }

    /**
     * [v] is the in-process "picture was just changed" counter ([ImageVersion]); it is only part of the name while it is
     * above 0, i.e. between a change made by the app and the moment MediaStore reports the new modified time.
     */
    private fun fileFor(ctx: Context, id: Long, size: Long, modified: Long, px: Int, v: Int, mirror: Boolean): File {
        val m = if (mirror) "-m" else ""
        val ver = if (v > 0) "-v$v" else ""
        return File(dir(ctx), "$id-$size-$modified-$px$m$ver.jpg")
    }

    /** True when the thumbnail is already on disk. Does not decode (or even open) anything. */
    fun has(ctx: Context, id: Long, size: Long, modified: Long, px: Int, v: Int = 0, mirror: Boolean = false): Boolean {
        val f = fileFor(ctx, id, size, modified, px, v, mirror)
        return f.isFile && f.length() > 0L
    }

    /**
     * Decodes the stored thumbnail. [sample] = 2 gives half the size straight from the JPEG decoder (the 128 px tier is
     * cut from the stored 256 px file this way: no extra scaled copy). The result lives in GPU memory when possible:
     * half the Java heap use, less garbage collection and no upload to the GPU at draw time.
     */
    fun read(ctx: Context, id: Long, size: Long, modified: Long, px: Int, v: Int = 0, sample: Int = 1, mirror: Boolean = false): Bitmap? {
        val f = fileFor(ctx, id, size, modified, px, v, mirror)
        if (!f.isFile || f.length() <= 0L) return null
        return try {
            val hw = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.HARDWARE }
            BitmapFactory.decodeFile(f.absolutePath, hw)
                ?: BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: run { f.delete(); null }
        } catch (_: Throwable) {
            try {
                BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            } catch (_: Throwable) { f.delete(); null }
        }
    }

    fun write(ctx: Context, id: Long, size: Long, modified: Long, px: Int, v: Int = 0, bitmap: Bitmap, mirror: Boolean = false) {
        val f = fileFor(ctx, id, size, modified, px, v, mirror)
        if (f.isFile && f.length() > 0L) return
        val lock = locks.getOrPut(f.name) { Any() }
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

    /**
     * Deletes thumbnails of pictures that no longer exist or were edited (their id-size-modified is not in [items]),
     * temporary "-v" files and the hash-named files of the previous cache format. Run in the background worker.
     */
    fun prune(ctx: Context, items: List<Media>) {
        val valid = HashSet<String>(items.size * 2)
        for (m in items) valid += "${m.id}-${m.size}-${m.modified}"
        val old = System.currentTimeMillis() - 3_600_000L
        dir(ctx).listFiles()?.forEach { f ->
            val n = f.name
            val keep = if (n.endsWith(".jpg")) {
                val parts = n.removeSuffix(".jpg").removeSuffix("-m").split('-')
                parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } } &&
                    "${parts[0]}-${parts[1]}-${parts[2]}" in valid
            } else {
                n.endsWith(".tmp") && f.lastModified() > old
            }
            if (!keep) f.delete()
        }
    }

    /** Creates the same orientation-corrected thumbnail used by ThumbFetcher, then persists it. */
    suspend fun preload(ctx: Context, m: Media, px: Int = THUMB_PX) {
        val app = ctx.applicationContext
        val uri = m.uri
        val jpegLike = m.mime.contains("jpeg", true) || m.mime.contains("jpg", true) ||
            m.mime.contains("heic", true) || m.mime.contains("heif", true)

        // Settle the mirror decision first so the thumbnail is made the same way the grid would make it.
        if (jpegLike && ExifUtil.peekMirror(app, uri, m.size) == null) {
            runCatching { ExifUtil.needsMirror(app, uri, m.size) }
        }
        val mirror = jpegLike && ExifUtil.peekMirror(app, uri, m.size) == true
        if (has(app, m.id, m.size, m.modified, px, mirror = mirror)) return

        val lock = locks.getOrPut("p${m.id}-$px") { Any() }
        synchronized(lock) {
            if (has(app, m.id, m.size, m.modified, px, mirror = mirror)) return
            val bmp = try {
                if (m.mime.startsWith("image/", true)) {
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
                write(app, m.id, m.size, m.modified, px, 0, bmp, mirror)
                bmp.recycle()
            }
        }
    }
}
