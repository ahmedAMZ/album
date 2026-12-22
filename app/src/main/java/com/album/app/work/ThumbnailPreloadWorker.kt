package com.album.app.work

import android.content.Context
import android.provider.MediaStore
import androidx.work.*
import com.album.app.data.MediaRepository
import com.album.app.util.THUMB_PX
import com.album.app.util.ThumbnailDiskCache
import kotlinx.coroutines.delay
import com.album.app.util.hasMediaPermission
import java.util.concurrent.TimeUnit

/** Pre-builds thumbnails in the background (periodically, and whenever new media appears), even when the app is closed. */
class ThumbnailPreloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        if (applicationContext.hasMediaPermission()) {
            val items = MediaRepository(applicationContext).load(false)
            for (m in items) {
                if (isStopped) break
                runCatching { ThumbnailDiskCache.preload(applicationContext, m.uri, THUMB_PX) }
                // Yield between items so foreground scrolling and decoding retain priority.
                delay(12)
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
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build(),
            )
            val preloadConstraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build()
            wm.enqueueUniqueWork(
                "thumb-now", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ThumbnailPreloadWorker>()
                    .setConstraints(preloadConstraints).build(),
            )
            watchForChanges(ctx, append = false)
        }

        private fun watchForChanges(ctx: Context, append: Boolean) {
            val c = Constraints.Builder()
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "thumb-trigger",
                if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ThumbnailPreloadWorker>().setConstraints(c).build(),
            )
        }
    }
}
