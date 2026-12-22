package com.album.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.Size
import androidx.compose.runtime.mutableStateMapOf
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.ImageRequest
import coil.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Thumbnails come from ContentResolver.loadThumbnail(), which uses Android's own persistent
 * thumbnail cache. That is what lets the background worker pre-build thumbnails while the app is closed.
 */
data class ThumbKey(val uri: Uri, val px: Int, val v: Int = 0)

/**
 * Bumped whenever a picture's pixels change on disk (e.g. after a gesture rotation) so that every cached
 * thumbnail / full-size bitmap of it is dropped and reloaded - without it Coil keeps showing the old picture.
 */
object ImageVersion {
    private val map = mutableStateMapOf<Long, Int>()
    fun of(id: Long): Int = map[id] ?: 0
    fun bump(id: Long) { map[id] = (map[id] ?: 0) + 1 }
}

fun thumbCacheKey(uri: Uri, px: Int, v: Int): String = if (v == 0) "thumb:$uri:$px" else "thumb:$uri:$px:$v"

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
        val bmp = withContext(Dispatchers.IO) {
            // The system thumbnail ignores EXIF mirror flags (front-camera "mirror" photos), so decode those ourselves.
            // Pictures already found to need the mirror correction are drawn by the SAME decoder as the viewer, so the grid,
            // the preview and the full picture are identical from the very first frame.
            val own = when {
                ExifUtil.peekMirror(ctx, data.uri) == true -> ExifUtil.decodeDisplay(ctx, data.uri, data.px)
                isFlippedImage() -> ExifUtil.decodeOriented(ctx, data.uri, data.px)
                else -> null
            }
            own ?: ctx.contentResolver.loadThumbnail(data.uri, Size(data.px, data.px), null)
        }
        // Background: decide right away (once per picture, remembered) how this picture must be oriented, so opening it
        // later needs no work at all. Runs after the thumbnail is on its way, never in front of it.
        MirrorPrep.enqueue(ctx, data.uri)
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
