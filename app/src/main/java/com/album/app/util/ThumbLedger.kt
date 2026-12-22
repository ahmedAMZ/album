package com.album.app.util

import android.content.Context
import com.album.app.data.Media
import java.io.File

/** True while the gallery is on screen (set by MainActivity). Background work stops itself while this is true. */
object AppState {
    @Volatile var foreground: Boolean = false
}

/**
 * The list of thumbnails the background worker has already built. It is written to a small file as the worker goes,
 * so a new run only handles what is new (or edited), and a run that was interrupted continues where it stopped
 * instead of starting from the first picture again.
 *
 * A picture's entry is its id + size + modified time, so an edited picture is built again.
 */
object ThumbLedger {
    private var file: File? = null
    private val done = HashSet<String>()
    private val pending = ArrayList<String>()
    private var loaded = false

    fun key(m: Media): String = "$THUMB_PX:${m.id}:${m.size}:${m.modified}"

    @Synchronized
    private fun ensure(ctx: Context) {
        if (loaded) return
        val f = File(ctx.applicationContext.filesDir, "thumb_preload_done.txt")
        file = f
        if (f.isFile) runCatching { f.useLines { lines -> lines.forEach { if (it.isNotEmpty()) done += it } } }
        loaded = true
    }

    @Synchronized fun has(ctx: Context, key: String): Boolean { ensure(ctx); return key in done }

    @Synchronized fun add(ctx: Context, key: String) {
        ensure(ctx)
        if (done.add(key)) pending += key
    }

    /** Writes the new entries down (called every few items and whenever the worker stops). */
    @Synchronized fun flush(ctx: Context) {
        ensure(ctx)
        if (pending.isEmpty()) return
        runCatching { file?.appendText(pending.joinToString("\n", postfix = "\n")) }
        pending.clear()
    }

    /** Forgets pictures that no longer exist, so the file does not grow forever. */
    @Synchronized fun prune(ctx: Context, valid: Set<String>) {
        ensure(ctx)
        flush(ctx)
        if (!done.retainAll(valid)) return
        val f = file ?: return
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(done.joinToString("\n", postfix = "\n"))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }
}
