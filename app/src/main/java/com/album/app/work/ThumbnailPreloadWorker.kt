package com.album.app.work

import android.content.Context
import android.provider.MediaStore
import androidx.work.*
import com.album.app.data.MediaRepository
import com.album.app.util.AppState
import com.album.app.util.THUMB_PX
import com.album.app.util.ThumbLedger
import com.album.app.util.ThumbnailDiskCache
import com.album.app.util.hasMediaPermission
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Pre-builds thumbnails while the app is NOT open (periodically, and when new pictures appear).
 *
 *  - It only handles pictures that are not in [ThumbLedger] yet, so a new photo costs one thumbnail, not a full scan,
 *    and an interrupted run continues where it stopped.
 *  - It stops as soon as the gallery is opened (the normal on-screen loading takes over) and asks WorkManager to
 *    try again later with [Result.retry].
 */
class ThumbnailPreloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!ctx.hasMediaPermission()) {
            watchForChanges(ctx, append = true)
            return Result.success()
        }
        if (AppState.foreground) return Result.retry()          // app is open: do nothing now

        val items = MediaRepository(ctx).load(false)             // newest first
        val todo = items.filter { !ThumbLedger.has(ctx, ThumbLedger.key(it)) }
        var sinceFlush = 0
        for (m in todo) {
            if (isStopped || AppState.foreground) {
                ThumbLedger.flush(ctx)                           // keep what was finished, continue later
                return Result.retry()
            }
            runCatching { ThumbnailDiskCache.preload(ctx, m, THUMB_PX) }
            ThumbLedger.add(ctx, ThumbLedger.key(m))
            if (++sinceFlush >= 25) { ThumbLedger.flush(ctx); sinceFlush = 0 }
            // Yield between items so nothing else on the phone is slowed down.
            delay(12)
        }
        ThumbnailDiskCache.prune(ctx, items)                      // thumbnails of deleted / edited pictures and the old cache format
        ThumbLedger.prune(ctx, items.mapTo(HashSet()) { ThumbLedger.key(it) })   // also writes the remaining entries
        watchForChanges(ctx, append = true)
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            val wm = WorkManager.getInstance(ctx)
            val constraints = Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
            wm.enqueueUniquePeriodicWork(
                "thumb-periodic", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ThumbnailPreloadWorker>(12, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES).build(),
            )
            wm.enqueueUniqueWork(
                "thumb-now", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ThumbnailPreloadWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES).build(),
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
                OneTimeWorkRequestBuilder<ThumbnailPreloadWorker>()
                    .setConstraints(c)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES).build(),
            )
        }
    }
}
