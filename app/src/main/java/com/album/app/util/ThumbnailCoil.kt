package com.album.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.compose.runtime.mutableStateMapOf
import coil.ImageLoader
import coil.imageLoader
import coil.memory.MemoryCache
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.ImageRequest
import coil.request.Options
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Thumbnails come from ContentResolver.loadThumbnail(), which uses Android's own persistent
 * thumbnail cache. That is what lets the background worker pre-build thumbnails while the app is closed.
 */
data class ThumbKey(
    val uri: Uri, val px: Int, val v: Int = 0,
    // what the disk cache needs for its file name, taken from Media (0 = unknown: then no disk cache is used)
    val id: Long = 0L, val size: Long = 0L, val modified: Long = 0L,
)

/**
 * Bumped whenever a picture's pixels change on disk (e.g. after a gesture rotation) so that every cached
 * thumbnail / full-size bitmap of it is dropped and reloaded - without it Coil keeps showing the old picture.
 */
object ImageVersion {
    private val map = mutableStateMapOf<Long, Int>()
    fun of(id: Long): Int = map[id] ?: 0
    fun bump(id: Long) {
        map[id] = (map[id] ?: 0) + 1
    }
}

fun thumbCacheKey(uri: Uri, px: Int, v: Int): String = if (v == 0) "thumb:$uri:$px" else "thumb:$uri:$px:$v"

/** When the grid last switched to another thumbnail size (other column count); see [otherTierKey]. */
object TierState {
    @Volatile var changedAt = 0L
}

/** Sizes the grid thumbnails are made in. */
val THUMB_TIERS = intArrayOf(512, 384, 256, 192, 144)

/**
 * Thumbnail size for a grid cell that is [cellPx] pixels wide: with 2 or 3 columns a 256 px thumbnail was upscaled and
 * looked blurry, with 4+ columns 256 px is plenty. (The background worker only pre-builds the 256 px ones.)
 */
fun thumbTierFor(cellPx: Int): Int = when {
    cellPx > 400 -> 512
    cellPx > 290 -> 384
    cellPx > 200 -> 256
    cellPx > 150 -> 192      // 6-7 columns: a smaller bitmap = less memory, faster decode and GPU upload while scrolling
    else -> 144              // 8 columns
}

/** Smaller tiers are cut from the 256 px thumbnail, so the disk cache and the background pre-builder stay unchanged. */
private const val BASE_PX = 256

private fun fitTo(b: Bitmap, target: Int): Bitmap {
    val longSide = maxOf(b.width, b.height)
    if (target >= longSide) return b
    return try {
        val f = target.toFloat() / longSide
        val w = (b.width * f).toInt().coerceAtLeast(1)
        val h = (b.height * f).toInt().coerceAtLeast(1)
        val src = if (b.config == Bitmap.Config.HARDWARE) (b.copy(Bitmap.Config.ARGB_8888, false) ?: return b) else b
        Bitmap.createScaledBitmap(src, w, h, true)
    } catch (_: Throwable) { b }
}

/** Memory-cache key of the biggest thumbnail of [uri] that is in memory now (any size), else the 256 px key. */
fun bestThumbKey(ctx: Context, uri: Uri, v: Int): String {
    val mc = ctx.imageLoader.memoryCache
    for (px in THUMB_TIERS) {
        val k = thumbCacheKey(uri, px, v)
        if (mc?.get(MemoryCache.Key(k)) != null) return k
    }
    return thumbCacheKey(uri, 256, v)
}

/** Same as [bestThumbKey] but ignoring the size [exceptPx] - used as the placeholder while a different size loads. */
fun otherTierKey(ctx: Context, uri: Uri, v: Int, exceptPx: Int): String? {
    val mc = ctx.imageLoader.memoryCache ?: return null
    for (px in THUMB_TIERS) {
        if (px == exceptPx) continue
        val k = thumbCacheKey(uri, px, v)
        if (mc.get(MemoryCache.Key(k)) != null) return k
    }
    return null
}

/** Several thumbnails at once is what makes fast scrolling stutter: at most 4 are produced in parallel. */
private val thumbGate by lazy { Semaphore(PerfGate.thumbParallelism) }

/** Runs [block] on the IO pool and aborts the platform call (via [CancellationSignal]) when the request is cancelled. */
private suspend fun <T> cancellableIO(block: (CancellationSignal) -> T): T = coroutineScope {
    val signal = CancellationSignal()
    val job = async(Dispatchers.IO) {
        // thumbnails are made at background priority: the UI thread always wins, so scrolling stays smooth
        val old = android.os.Process.getThreadPriority(android.os.Process.myTid())
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        try { block(signal) } finally { android.os.Process.setThreadPriority(old) }
    }
    try {
        job.await()
    } catch (e: CancellationException) {
        signal.cancel()
        throw e
    }
}

/**
 * The big picture of the media viewer. [v] changes whenever the file is edited so a stale copy is never reused.
 * It is decoded with [ExifUtil] - the very same code that makes the grid thumbnails - so the viewer can never
 * disagree with the thumbnail about rotation or mirroring (front-camera "mirror" photos carry only an EXIF flip flag).
 */
data class FullKey(val uri: Uri, val px: Int, val v: Int = 0)

/**
 * First picture the viewer shows, decoded by the very same code as the final picture (same mirroring, same framing),
 * so when the sharp version replaces it nothing moves or "zooms". It is small, so it is ready within a few
 * milliseconds; it is requested in the background at the moment a picture is tapped and again for the neighbours.
 */
const val PREVIEW_PX = 640

fun previewCacheKey(uri: Uri, v: Int): String = "prev:$uri:$v"

fun previewRequest(ctx: Context, uri: Uri, v: Int, placeholderKey: String? = null): ImageRequest =
    ImageRequest.Builder(ctx)
        .data(FullKey(uri, PREVIEW_PX, v * 1000 + 999)).size(PREVIEW_PX)
        .memoryCacheKey(previewCacheKey(uri, v))
        .apply { if (placeholderKey != null) placeholderMemoryCacheKey(placeholderKey) }
        .crossfade(false).build()

class FullKeyer : Keyer<FullKey> {
    override fun key(data: FullKey, options: Options): String = "full:${data.uri}:${data.px}:${data.v}"
}

class FullFetcher(private val ctx: Context, private val data: FullKey) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bmp = withContext(Dispatchers.IO) {
            val soft = ExifUtil.decodeDisplay(ctx, data.uri, data.px) ?: throw IllegalStateException("decode failed")
            // A GPU-resident copy keeps the big bitmap out of the Java heap (no GC pause when it appears) and makes
            // the swap from the thumbnail a plain texture upload.
            val hw = try { soft.copy(Bitmap.Config.HARDWARE, false) } catch (_: Throwable) { null }
            if (hw != null) { soft.recycle(); hw } else soft
        }
        // isSampled = false: the cache key already contains the size, so an entry is never rejected for "wrong size"
        // (small pictures were re-decoded every time they were shown).
        return DrawableResult(BitmapDrawable(ctx.resources, bmp), isSampled = false, dataSource = DataSource.DISK)
    }

    class Factory(private val ctx: Context) : Fetcher.Factory<FullKey> {
        override fun create(data: FullKey, options: Options, imageLoader: ImageLoader): Fetcher = FullFetcher(ctx, data)
    }
}

class ThumbKeyer : Keyer<ThumbKey> {
    override fun key(data: ThumbKey, options: Options): String = thumbCacheKey(data.uri, data.px, data.v)
}

class ThumbFetcher(private val ctx: Context, private val data: ThumbKey) : Fetcher {
    override suspend fun fetch(): FetchResult {
        // Requests that were scrolled away while waiting for a free slot are dropped, not produced for nothing.
        val base = maxOf(data.px, BASE_PX)
        val bmp = thumbGate.withPermit { cancellableIO { signal ->
            // Read the already corrected thumbnail from persistent storage first.
            val disk = data.id != 0L
            val full = (if (disk) ThumbnailDiskCache.read(ctx, data.id, data.size, data.modified, base, data.v) else null) ?: run {
                val own = when {
                    ExifUtil.peekMirror(ctx, data.uri, data.size) == true -> ExifUtil.decodeDisplay(ctx, data.uri, base)
                    isFlippedImage() -> ExifUtil.decodeOriented(ctx, data.uri, base)
                    else -> null
                }
                val decoded = own ?: ctx.contentResolver.loadThumbnail(data.uri, Size(base, base), signal)
                // the file is written later on the low-priority thread: it must not hold up the next thumbnail
                if (disk) PerfGate.background { ThumbnailDiskCache.write(ctx, data.id, data.size, data.modified, base, data.v, decoded) }
                decoded
            }
            if (data.px < base) fitTo(full, data.px) else full
        } }
        // Background: decide right away (once per picture, remembered) how this picture must be oriented, so opening it
        // later needs no work at all. Runs after the thumbnail is on its way, never in front of it.
        MirrorPrep.enqueue(ctx, data.uri, data.size.takeIf { it > 0L } ?: -1L)
        return DrawableResult(BitmapDrawable(ctx.resources, bmp), isSampled = false, dataSource = DataSource.DISK)
    }

    private fun isFlippedImage(): Boolean {
        if (data.v == 0) flipCache[data.uri]?.let { return it }
        val isImage = ctx.contentResolver.getType(data.uri)?.startsWith("image/") == true
        val flipped = isImage && ExifUtil.isFlipped(ExifUtil.orientation(ctx, data.uri))
        flipCache[data.uri] = flipped
        return flipped
    }

    companion object {
        /** The thumbnail the grid shows for [uri] (same decision as [fetch]), used as the reference for the viewer. */
        fun reference(ctx: Context, uri: Uri, px: Int): Bitmap? = try {
            val isImage = ctx.contentResolver.getType(uri)?.startsWith("image/") == true
            val own = if (isImage && ExifUtil.isFlipped(ExifUtil.orientation(ctx, uri))) ExifUtil.decodeOriented(ctx, uri, px) else null
            own ?: ctx.contentResolver.loadThumbnail(uri, Size(px, px), null)
        } catch (_: Throwable) {
            null
        }

        private val flipCache = java.util.concurrent.ConcurrentHashMap<Uri, Boolean>()
    }

    class Factory(private val ctx: Context) : Fetcher.Factory<ThumbKey> {
        override fun create(data: ThumbKey, options: Options, imageLoader: ImageLoader): Fetcher = ThumbFetcher(ctx, data)
    }
}
