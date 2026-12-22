package com.album.app.work

import android.content.Context
import android.provider.MediaStore
import android.util.Size
import androidx.work.*
import com.album.app.data.MediaRepository
import com.album.app.util.THUMB_PX
import com.album.app.util.hasMediaPermission
import java.util.concurrent.TimeUnit

/** Pre-builds thumbnails in the background (periodically, and whenever new media appears), even when the app is closed. */
class ThumbnailPreloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        if (applicationContext.hasMediaPermission()) {
            val items = MediaRepository(applicationContext).load(false).take(4000)
            for (m in items) {
                if (isStopped) break
                runCatching {
                    applicationContext.contentResolver
                        .loadThumbnail(m.uri, Size(THUMB_PX, THUMB_PX), null).recycle()
                }
                // also settle how the picture must be oriented (mirrored front-camera photos), remembered for later
                if (!m.isVideo && (m.mime.contains("jpeg", true) || m.mime.contains("jpg", true) || m.mime.contains("heic", true) || m.mime.contains("heif", true))) {
                    runCatching { com.album.app.util.ExifUtil.needsMirror(applicationContext, m.uri) }
                }
            }
        }
        watchForChanges(applicationContext, append = true)
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            val wm = WorkManager.getInstance(ctx)
            wm.enqueueUniquePeriodicWork(
                "thumb-periodic", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ThumbnailPreloadWorker>(12, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build(),
            )
            wm.enqueueUniqueWork(
                "thumb-now", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ThumbnailPreloadWorker>().build(),
            )
            watchForChanges(ctx, append = false)
        }

        private fun watchForChanges(ctx: Context, append: Boolean) {
            val c = Constraints.Builder()
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                .setRequiresBatteryNotLow(true)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "thumb-trigger",
                if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ThumbnailPreloadWorker>().setConstraints(c).build(),
            )
        }
    }
}
