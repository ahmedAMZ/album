package com.album.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Persistent, bounded cache for the exact thumbnail pixels shown by the gallery. */
object ThumbnailDiskCache {
    private const val MAX_BYTES = 256L * 1024L * 1024L
    private val lock = Any()
    private var writesSinceTrim = 0

    private data class Identity(val size: Long, val modified: Long)

    private fun identity(ctx: Context, uri: Uri): Identity {
        var modified = 0L
        try {
            ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)?.use { c ->
                if (c.moveToFirst()) modified = c.getLong(0)
            }
        } catch (_: Throwable) {}
        val size = try { ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L }
        catch (_: Throwable) { -1L }
        return Identity(size, modified)
    }

    private fun file(ctx: Context, uri: Uri, px: Int, mirror: Boolean?, orientation: Int): File {
        val id = identity(ctx, uri)
        val uriHash = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
        val raw = "${id.size}|${id.modified}|${px}|${mirror?.toString() ?: "unknown"}|${orientation}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(File(ctx.applicationContext.filesDir, "thumbnail-cache"), "${uriHash}_$digest.webp")
    }

    /** Returns an existing adjusted thumbnail, or creates and persists it. Unknown mirror decisions are not cached. */
    suspend fun getOrCreate(ctx: Context, uri: Uri, px: Int, detectMirror: Boolean = false): Bitmap? =
        withContext(Dispatchers.IO) {
            val app = ctx.applicationContext
            val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
            val isImage = mime.startsWith("image/")
            val mirrorEligible = mime == "image/jpeg" || mime == "image/jpg" || mime == "image/heic" || mime == "image/heif"
            val mirror = if (mirrorEligible) {
                ExifUtil.peekMirror(app, uri) ?: if (detectMirror) ExifUtil.needsMirror(app, uri) else null
            } else if (isImage) false else false
            val orientation = if (isImage) ExifUtil.orientation(app, uri) else 1
            val target = if (mirror != null) file(app, uri, px, mirror, orientation) else null
            if (target != null && target.isFile && target.length() > 0L) {
                BitmapFactory.decodeFile(target.absolutePath)?.let { return@withContext it }
            }

            val bitmap = try {
                when {
                    isImage && mirror == true -> ExifUtil.decodeDisplay(app, uri, px)
                    isImage && ExifUtil.isFlipped(orientation) -> ExifUtil.decodeOriented(app, uri, px)
                    else -> app.contentResolver.loadThumbnail(uri, Size(px, px), null)
                }
            } catch (_: Throwable) { null } ?: return@withContext null

            if (target != null) {
                runCatching {
                    synchronized(lock) {
                        target.parentFile?.mkdirs()
                        val tmp = File(target.parentFile, target.name + ".tmp")
                        tmp.outputStream().use { out ->
                            bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 88, out)
                            out.flush()
                        }
                        if (!tmp.renameTo(target)) {
                            target.delete()
                            tmp.renameTo(target)
                        }
                        writesSinceTrim++
                        if (writesSinceTrim >= 64) {
                            writesSinceTrim = 0
                            trim(target.parentFile)
                        }
                    }
                }
            }
            bitmap
        }

    /** Remove all cached sizes/versions for a media item after the app rewrites its pixels. */
    fun invalidate(ctx: Context, uri: Uri) {
        val uriHash = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
        synchronized(lock) {
            File(ctx.applicationContext.filesDir, "thumbnail-cache").listFiles()
                ?.filter { it.name.startsWith("${uriHash}_") }
                ?.forEach { it.delete() }
        }
    }

    private fun trim(dir: File?) {
        if (dir == null || !dir.isDirectory) return
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_BYTES) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }
}
