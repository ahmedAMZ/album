package com.album.app.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns as F
import android.provider.MediaStore.MediaColumns as M
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaRepository(private val ctx: Context) {

    /** Loads every image and video on the device. [trashed] = true returns only items in the system trash. */
    suspend fun load(trashed: Boolean): List<Media> = withContext(Dispatchers.IO) {
        val out = ArrayList<Media>()
        val projection = arrayOf(
            F._ID, F.MEDIA_TYPE, M.DISPLAY_NAME, M.DURATION, M.DATE_TAKEN, M.DATE_ADDED, M.SIZE,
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
                    val taken = c.getLong(iTaken).takeIf { it > 0 } ?: (c.getLong(iAdded) * 1000)
                    out += Media(
                        id = id,
                        uri = ContentUris.withAppendedId(if (video) videosUri else imagesUri, id),
                        name = c.getString(iName) ?: "",
                        isVideo = video,
                        durationMs = if (video) c.getLong(iDur) else 0L,
                        dateTaken = taken,
                        size = c.getLong(iSize),
                        width = c.getInt(iW),
                        height = c.getInt(iH),
                        bucketId = c.getLong(iBid),
                        bucketName = c.getString(iBname) ?: "Unknown",
                        path = c.getString(iData) ?: "",
                        mime = c.getString(iMime) ?: (if (video) "video/*" else "image/*"),
                        isFavorite = c.getInt(iFav) == 1,
                    )
                }
            }
        } catch (_: SecurityException) {
            // permission not granted yet
        }
        out
    }
}
