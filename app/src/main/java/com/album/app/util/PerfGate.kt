package com.album.app.util

import android.app.ActivityManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Keeps the app smooth on weak phones: heavy side jobs (working out the orientation of pictures, writing thumbnail
 * files) run on one low-priority thread and wait while the grid is being scrolled; fewer thumbnails are produced in
 * parallel on phones with little memory or few CPU cores.
 */
object PerfGate {
    /** True while a grid is scrolling. */
    val scrolling = MutableStateFlow(false)

    /**
     * True while a grid is racing past (a fling): nobody can see thumbnails at that speed, so cells that are not already
     * in memory only show their plain background and the thumbnails are requested when the grid slows down.
     * A Compose state, so the cells that were left empty come back to life by themselves.
     */
    var fast by mutableStateOf(false)

    @Volatile var lowEnd = false
        private set

    /** How many thumbnails may be produced at the same time. */
    val thumbParallelism: Int get() = if (lowEnd) 2 else 4

    fun init(ctx: Context) {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        lowEnd = (am?.isLowRamDevice == true) ||
            Runtime.getRuntime().availableProcessors() <= 4 ||
            (am?.memoryClass ?: 256) <= 192
    }

    /** One thread that never competes with the UI thread. */
    val lowPriority: CoroutineDispatcher = Executors.newFixedThreadPool(1) { r ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "album-background")
    }.asCoroutineDispatcher()

    private val bgScope = CoroutineScope(SupervisorJob() + lowPriority)

    /** Runs [block] later, on the low-priority thread. Errors are ignored. */
    fun background(block: () -> Unit) {
        bgScope.launch { runCatching(block) }
    }

    /** Returns at once when nothing is scrolling, otherwise when the scrolling has stopped. */
    suspend fun awaitIdle() {
        if (scrolling.value) scrolling.first { !it }
    }
}
