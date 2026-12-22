package com.album.app.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/**
 * Move / copy photos and videos to ANY folder (internal storage or memory card).
 * Needs the "All files access" permission (MANAGE_EXTERNAL_STORAGE).
 * File times are preserved and the original capture date is written back to MediaStore.
 */
object FileOps {
    fun hasAccess(): Boolean = Environment.isExternalStorageManager()

    /** Opens the system screen where the user grants "All files access" to this app. */
    fun openAccessSettings(ctx: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
        try {
            ctx.startActivity(intent)
        } catch (_: Exception) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    class Vol(val label: String, val dir: File, val primary: Boolean)

    fun volumes(ctx: Context): List<Vol> {
        val sm = ctx.getSystemService(StorageManager::class.java) ?: return emptyList()
        return sm.storageVolumes.mapNotNull { v ->
            val d = v.directory ?: return@mapNotNull null
            if (v.state != Environment.MEDIA_MOUNTED) null else Vol(v.getDescription(ctx), d, v.isPrimary)
        }
    }

    /** True for files on a memory card / USB drive rather than the phone's own storage. */
    fun isRemovablePath(path: String): Boolean =
        path.startsWith("/storage/") && !path.startsWith("/storage/emulated/") && !path.startsWith("/storage/self/")

    class Result(val ok: Int, val failed: Int)

    suspend fun transfer(
        ctx: Context, items: List<Media>, dest: File, move: Boolean, onProgress: (done: Int) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        var ok = 0
        var failed = 0
        dest.mkdirs()
        items.forEachIndexed { i, m ->
            try {
                val src = File(m.path)
                if (!src.exists()) throw IllegalStateException("missing")
                if (move && src.parentFile?.canonicalPath == dest.canonicalPath) {
                    ok++ // already there
                } else {
                    val target = uniqueFile(dest, src.name)
                    if (move) {
                        if (!src.renameTo(target)) {           // different volume -> copy, then delete the source
                            copyFile(src, target)
                            if (!src.delete()) throw IllegalStateException("cannot delete source")
                        }
                        try { ctx.contentResolver.delete(m.uri, null, null) } catch (_: Exception) {} // drop the old row
                    } else {
                        copyFile(src, target)
                    }
                    scan(ctx, target.path, m.dateTaken)
                    ok++
                }
            } catch (_: Exception) {
                failed++
            }
            onProgress(i + 1)
        }
        Result(ok, failed)
    }

    /** Renames the file on disk (keeps its dates) and re-registers it in MediaStore. */
    suspend fun rename(ctx: Context, m: Media, newName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val clean = newName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
            if (clean.isEmpty()) return@withContext false
            val src = File(m.path)
            val dst = File(src.parentFile, clean)
            if (dst.exists() || !src.renameTo(dst)) return@withContext false
            try { ctx.contentResolver.delete(m.uri, null, null) } catch (_: Exception) {}
            scan(ctx, dst.path, m.dateTaken)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Renames the folder that holds [items] (all of its pictures/videos) and re-registers them in MediaStore. */
    suspend fun renameFolder(ctx: Context, items: List<Media>, newName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val clean = newName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
            if (clean.isEmpty() || items.isEmpty()) return@withContext false
            val src = File(items.first().path).parentFile ?: return@withContext false
            val dst = File(src.parentFile, clean)
            if (dst.exists() || !src.renameTo(dst)) return@withContext false
            items.forEach { m -> scan(ctx, File(dst, File(m.path).name).path, m.dateTaken) }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Rotates the pixels of an image file in place (JPEG/PNG/WebP), keeping EXIF dates/GPS and file time. */
    suspend fun rotateImage(ctx: Context, m: Media, degrees: Int): Boolean = withContext(Dispatchers.IO) {
        var tmp: File? = null
        try {
            val file = File(m.path)
            val bmp = com.album.app.util.ExifUtil.decodeDisplay(ctx, m.uri, 100000) ?: return@withContext false
            val mx = android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }
            val out = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mx, true)
            val jpeg = m.mime.contains("jpeg") || m.mime.contains("jpg")
            val fmt = when {
                m.mime.contains("png") -> android.graphics.Bitmap.CompressFormat.PNG
                m.mime.contains("webp") -> android.graphics.Bitmap.CompressFormat.WEBP_LOSSY
                else -> android.graphics.Bitmap.CompressFormat.JPEG
            }
            val t = File(file.parentFile, ".rot_" + file.name)
            tmp = t
            t.outputStream().use { out.compress(fmt, 95, it) }
            if (jpeg) {
                try {
                    val old = android.media.ExifInterface(file.path)
                    val neu = android.media.ExifInterface(t.path)
                    listOf(
                        android.media.ExifInterface.TAG_DATETIME_ORIGINAL, android.media.ExifInterface.TAG_DATETIME,
                        android.media.ExifInterface.TAG_DATETIME_DIGITIZED, android.media.ExifInterface.TAG_MAKE,
                        android.media.ExifInterface.TAG_MODEL, android.media.ExifInterface.TAG_GPS_LATITUDE,
                        android.media.ExifInterface.TAG_GPS_LATITUDE_REF, android.media.ExifInterface.TAG_GPS_LONGITUDE,
                        android.media.ExifInterface.TAG_GPS_LONGITUDE_REF,
                    ).forEach { tag -> old.getAttribute(tag)?.let { neu.setAttribute(tag, it) } }
                    neu.saveAttributes()
                } catch (_: Exception) {
                }
            }
            val modified = file.lastModified()
            if (!t.renameTo(file)) return@withContext false
            file.setLastModified(modified)
            scan(ctx, file.path, m.dateTaken)
            com.album.app.util.ExifUtil.forgetMirror(ctx, m.uri)   // the new file has the mirroring baked in
            com.album.app.util.ThumbnailDiskCache.invalidate(ctx, m.uri)
            true
        } catch (_: Throwable) {
            tmp?.delete()
            false
        }
    }

    private fun copyFile(src: File, dst: File) {
        src.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
        dst.setLastModified(src.lastModified())
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var n = 1
        while (true) {
            f = File(dir, if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext")
            if (!f.exists()) return f
            n++
        }
    }

    /** Adds the new file to MediaStore and stamps it with the ORIGINAL capture date. */
    private suspend fun scan(ctx: Context, path: String, taken: Long) {
        val uri = withTimeoutOrNull(5000) {
            suspendCancellableCoroutine<Uri?> { cont ->
                MediaScannerConnection.scanFile(ctx, arrayOf(path), null) { _, u -> if (cont.isActive) cont.resume(u) }
            }
        }
        if (uri != null && taken > 0) {
            try {
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DATE_TAKEN, taken) }, null, null)
            } catch (_: Exception) {
            }
        }
    }
}
