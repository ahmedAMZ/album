package com.album.app.work

import android.content.Context
import android.provider.MediaStore
import com.album.app.AppVisibility
import androidx.work.*
import com.album.app.data.MediaRepository
import com.album.app.util.THUMB_PX
import com.album.app.util.ThumbnailDiskCache
import com.album.app.util.hasMediaPermission
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/** Builds the same corrected thumbnail cache used by the gallery, even while the app is closed. */
class ThumbnailPreloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        if (!applicationContext.hasMediaPermission()) return Result.success()
        // This job is deliberately opportunistic: gallery browsing always takes priority.
        if (AppVisibility.isForeground) return Result.retry()
        return try {
            val items = MediaRepository(applicationContext).load(false).take(4000)
            var processed = 0
            for (m in items) {
                if (isStopped || AppVisibility.isForeground) return Result.retry()
                runCatching {
                    // detectMirror=true resolves EXIF/system-thumbnail differences before writing the disk entry.
                    // Existing entries are read, not decoded or rewritten.
                    ThumbnailDiskCache.getOrCreate(applicationContext, m.uri, THUMB_PX, detectMirror = true)?.recycle()
                }
                processed++
                // Yield regularly so this opportunistic job does not monopolize storage/CPU on modest phones.
                if (processed % 8 == 0) delay(35)
            }
            watchForChanges(applicationContext, append = true)
            Result.success()
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    companion object {
        private fun backgroundConstraints() = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()

        fun schedule(ctx: Context) {
            val wm = WorkManager.getInstance(ctx)
            wm.enqueueUniquePeriodicWork(
                "thumb-periodic", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ThumbnailPreloadWorker>(12, TimeUnit.HOURS)
                    .setConstraints(backgroundConstraints())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build(),
            )
            wm.enqueueUniqueWork(
                "thumb-now", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ThumbnailPreloadWorker>()
                    .setConstraints(backgroundConstraints())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build(),
            )
            watchForChanges(ctx, append = false)
        }

        private fun watchForChanges(ctx: Context, append: Boolean) {
            val c = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "thumb-trigger",
                if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ThumbnailPreloadWorker>().setConstraints(c)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build(),
            )
        }
    }
}
