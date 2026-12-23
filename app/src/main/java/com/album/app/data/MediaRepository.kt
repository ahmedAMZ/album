package com.album.app.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns as F
import android.provider.MediaStore.MediaColumns as M
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class MediaRepository(private val ctx: Context) {

    private class Raw(
        val id: Long, val video: Boolean, val name: String, val durationMs: Long, val taken: Long,
        val addedSec: Long, val modifiedSec: Long, val size: Long, val width: Int, val height: Int,
        val bucketId: Long, val bucketName: String, val path: String, val mime: String, val fav: Boolean,
        val uri: android.net.Uri,
    ) {
        val cacheKey get() = "$id:$size:$modifiedSec"
    }

    /** Persistent cache of "real" capture dates read from EXIF / video metadata (0 = none found). */
    // Lazy on purpose: reading this file (thousands of entries) used to happen in the constructor, i.e. on the main
    // thread during start-up. Now the first use is inside load(), which always runs on Dispatchers.IO.
    private val prefs by lazy { ctx.getSharedPreferences("capture_dates", Context.MODE_PRIVATE) }
    private val cache by lazy {
        ConcurrentHashMap<String, Long>().also { m -> prefs.all.forEach { (k, v) -> if (v is Long) m[k] = v } }
    }

    /**
     * Loads every image and video. [trashed] = true returns only the system trash.
     * [deep] = true also reads EXIF / video metadata for items not cached yet (slower, done in a second pass).
     * The capture date is, in order: EXIF/video creation time, date in the file name, DATE_TAKEN,
     * file modified time, date added. This keeps the ORIGINAL date even for files that were moved or copied.
     */
    private fun query(trashed: Boolean): ArrayList<Raw> {
        val raws = ArrayList<Raw>()
        val projection = arrayOf(
            F._ID, F.MEDIA_TYPE, M.DISPLAY_NAME, M.DURATION, M.DATE_TAKEN, M.DATE_ADDED, M.DATE_MODIFIED, M.SIZE,
            M.WIDTH, M.HEIGHT, M.BUCKET_ID, M.BUCKET_DISPLAY_NAME, M.DATA, M.MIME_TYPE, M.IS_FAVORITE,
        )
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${F.MEDIA_TYPE} IN (?,?)")
            putStringArray(
                ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(F.MEDIA_TYPE_IMAGE.toString(), F.MEDIA_TYPE_VIDEO.toString()),
            )
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${M.DATE_ADDED} DESC")
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
        }
        val imagesUri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val videosUri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        try {
            ctx.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), projection, args, null)?.use { c ->
                val iId = c.getColumnIndexOrThrow(F._ID)
                val iType = c.getColumnIndexOrThrow(F.MEDIA_TYPE)
                val iName = c.getColumnIndexOrThrow(M.DISPLAY_NAME)
                val iDur = c.getColumnIndexOrThrow(M.DURATION)
                val iTaken = c.getColumnIndexOrThrow(M.DATE_TAKEN)
                val iAdded = c.getColumnIndexOrThrow(M.DATE_ADDED)
                val iMod = c.getColumnIndexOrThrow(M.DATE_MODIFIED)
                val iSize = c.getColumnIndexOrThrow(M.SIZE)
                val iW = c.getColumnIndexOrThrow(M.WIDTH)
                val iH = c.getColumnIndexOrThrow(M.HEIGHT)
                val iBid = c.getColumnIndexOrThrow(M.BUCKET_ID)
                val iBname = c.getColumnIndexOrThrow(M.BUCKET_DISPLAY_NAME)
                val iData = c.getColumnIndexOrThrow(M.DATA)
                val iMime = c.getColumnIndexOrThrow(M.MIME_TYPE)
                val iFav = c.getColumnIndexOrThrow(M.IS_FAVORITE)
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val video = c.getInt(iType) == F.MEDIA_TYPE_VIDEO
                    raws += Raw(
                        id = id, video = video,
                        name = c.getString(iName) ?: "",
                        durationMs = if (video) c.getLong(iDur) else 0L,
                        taken = c.getLong(iTaken), addedSec = c.getLong(iAdded), modifiedSec = c.getLong(iMod),
                        size = c.getLong(iSize), width = c.getInt(iW), height = c.getInt(iH),
                        bucketId = c.getLong(iBid), bucketName = c.getString(iBname) ?: "Unknown",
                        path = c.getString(iData) ?: "",
                        mime = c.getString(iMime) ?: (if (video) "video/*" else "image/*"),
                        fav = c.getInt(iFav) == 1,
                        uri = ContentUris.withAppendedId(if (video) videosUri else imagesUri, id),
                    )
                }
            }
        } catch (_: SecurityException) {
            // permission not granted yet
        }

        return raws
    }

    private fun build(raws: List<Raw>): List<Media> {
        return raws.map { r ->
            Media(
                id = r.id, uri = r.uri, name = r.name, isVideo = r.video, durationMs = r.durationMs,
                dateTaken = resolveDate(r), size = r.size, width = r.width, height = r.height,
                bucketId = r.bucketId, bucketName = r.bucketName, path = r.path, mime = r.mime, isFavorite = r.fav, modified = r.modifiedSec,
            )
        }
    }

    /** Reads EXIF / video metadata for items not cached yet. Returns true if anything new was read. */
    private suspend fun deepRead(raws: List<Raw>): Boolean = withContext(Dispatchers.IO) {
        val todo = raws.filter { !cache.containsKey(it.cacheKey) }
        if (todo.isEmpty()) return@withContext false
        val sem = Semaphore(8)
        coroutineScope {
            todo.map { r -> async { sem.withPermit { cache[r.cacheKey] = readEmbeddedDate(r) } } }.awaitAll()
        }
        prefs.edit().apply { todo.forEach { putLong(it.cacheKey, cache[it.cacheKey] ?: 0L) } }.apply()
        true
    }

    suspend fun load(trashed: Boolean, deep: Boolean = false): List<Media> = withContext(Dispatchers.IO) {
        val raws = query(trashed)
        if (deep) deepRead(raws)
        build(raws)
    }

    /**
     * One query, two steps: [onFast] gets the list straight away (cached dates), then metadata is read for items that
     * are new. The refined list is returned only when something was really read; null means "nothing changed",
     * so the caller does not publish (and re-sort everything) a second time for nothing.
     */
    suspend fun loadProgressive(trashed: Boolean, onFast: suspend (List<Media>) -> Unit): List<Media>? = withContext(Dispatchers.IO) {
        val raws = query(trashed)
        onFast(build(raws))
        if (deepRead(raws)) build(raws) else null
    }

    private fun resolveDate(r: Raw): Long {
        val embedded = cache[r.cacheKey] ?: 0L
        if (embedded > 0) return embedded
        val fromName = dateFromName(r.name, r.modifiedSec)
        if (fromName != null) return fromName
        if (r.taken > 0) return r.taken
        if (r.modifiedSec > 0) return r.modifiedSec * 1000
        return r.addedSec * 1000
    }

    private fun readEmbeddedDate(r: Raw): Long = try {
        if (r.video) readVideoDate(r) else readExifDate(r)
    } catch (_: Throwable) {
        0L
    }

    private fun readExifDate(r: Raw): Long {
        val stream = ctx.contentResolver.openInputStream(r.uri) ?: return 0L
        val v = stream.use { st ->
            val exif = ExifInterface(st)
            exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
        } ?: return 0L
        val fmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply { isLenient = false }
        val t = fmt.parse(v.trim())?.time ?: return 0L
        return if (plausible(t)) t else 0L
    }

    private fun readVideoDate(r: Raw): Long {
        val mmr = MediaMetadataRetriever()
        val v: String? = try {
            mmr.setDataSource(ctx, r.uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
        } finally {
            mmr.release()
        }
        if (v == null) return 0L
        // e.g. 20240131T142530.000Z (UTC)
        val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val t = fmt.parse(v.take(15))?.time ?: return 0L
        return if (plausible(t)) t else 0L
    }

    private fun plausible(t: Long) = t > 788918400000L /* 1995-01-01 */ && t < System.currentTimeMillis() + 86_400_000L

    private val nameDate = Regex("(?<!\\d)((?:19|20)\\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\\d|3[01])(?:[-_ T]?([01]\\d|2[0-3])([0-5]\\d)([0-5]\\d))?(?!\\d)")

    /** Date from names like IMG_20240131_142530.jpg, VID-20240131-WA0001.mp4, Screenshot_2024-01-31-14-25-30.png */
    private fun dateFromName(name: String, modifiedSec: Long): Long? {
        val m = nameDate.find(name) ?: return null
        val g = m.groupValues
        return try {
            val zone = ZoneId.systemDefault()
            val date = LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt())
            val dt = if (g[4].isNotEmpty()) {
                LocalDateTime.of(date, java.time.LocalTime.of(g[4].toInt(), g[5].toInt(), g[6].toInt()))
            } else {
                // date only (e.g. WhatsApp): borrow the time of day from the file time if it is the same day
                val mod = if (modifiedSec > 0) java.time.Instant.ofEpochSecond(modifiedSec).atZone(zone).toLocalDateTime() else null
                if (mod != null && mod.toLocalDate() == date) mod else date.atStartOfDay()
            }
            val t = dt.atZone(zone).toInstant().toEpochMilli()
            if (plausible(t)) t else null
        } catch (_: Exception) {
            null
        }
    }
}
