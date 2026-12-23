package com.album.app.util

import android.content.Context
import android.net.Uri
import com.album.app.data.Media
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * Works out - long before a picture is opened - whether it has to be shown mirrored (see [ExifUtil.needsMirror]).
 * The answer is remembered on disk, so opening a picture never has to wait for it.
 *
 * It runs in three places, so it is almost always done by the time you tap something:
 *  1. every grid thumbnail that gets loaded asks for it right after it appears (what you see is handled first),
 *  2. once the library has loaded, all pictures are processed quietly in the background (newest first),
 *  3. the background thumbnail worker does it too, even while the app is closed.
 * One at a time, on a low-priority thread, and paused while the grid scrolls, so scrolling and animations are never slowed down.
 */
object MirrorPrep {
    private val scope = CoroutineScope(SupervisorJob() + PerfGate.lowPriority)
    private val gate = Semaphore(1)
    private val seen = ConcurrentHashMap.newKeySet<String>()
    private var bulk: Job? = null

    private fun relevant(mime: String?): Boolean {
        val m = mime?.lowercase() ?: return false
        return m == "image/jpeg" || m == "image/jpg" || m == "image/heic" || m == "image/heif"
    }

    /** One picture, typically right after its thumbnail was loaded. Cheap to call repeatedly. */
    fun enqueue(ctx: Context, uri: Uri, size: Long = -1L) {
        if (!seen.add(uri.toString())) return
        val app = ctx.applicationContext
        scope.launch {
            PerfGate.awaitIdle()          // never while the grid is moving
            gate.withPermit {
                runCatching {
                    if (relevant(app.contentResolver.getType(uri))) ExifUtil.needsMirror(app, uri, size)
                }
            }
        }
    }

    /**
     * Kept for compatibility, does nothing: pre-building every thumbnail while the app is open slowed the app down.
     * Thumbnails on screen load normally (each one also settles its own orientation), and the background worker
     * ([com.album.app.work.ThumbnailPreloadWorker]) prepares the rest while the app is closed.
     */
    @Suppress("UNUSED_PARAMETER")
    fun enqueueAll(ctx: Context, list: List<Media>) {
        bulk?.cancel()
    }
}
