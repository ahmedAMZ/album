package com.album.app.util

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Thumbnails come from ContentResolver.loadThumbnail(), which uses Android's own persistent
 * thumbnail cache. That is what lets the background worker pre-build thumbnails while the app is closed.
 */
data class ThumbKey(val uri: Uri, val px: Int)

class ThumbKeyer : Keyer<ThumbKey> {
    override fun key(data: ThumbKey, options: Options): String = "thumb:${data.uri}:${data.px}"
}

class ThumbFetcher(private val ctx: Context, private val data: ThumbKey) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bmp = withContext(Dispatchers.IO) {
            // The system thumbnail ignores EXIF mirror flags (front-camera "mirror" photos), so decode those ourselves.
            val own = if (isFlippedImage()) ExifUtil.decodeOriented(ctx, data.uri, data.px) else null
            own ?: ctx.contentResolver.loadThumbnail(data.uri, Size(data.px, data.px), null)
        }
        return DrawableResult(BitmapDrawable(ctx.resources, bmp), isSampled = true, dataSource = DataSource.DISK)
    }

    private fun isFlippedImage(): Boolean = isFlippedImage(ctx, data.uri)

    companion object {
        private val flipCache = java.util.concurrent.ConcurrentHashMap<Uri, Boolean>()

        /** Already-known answer (filled by the grid thumbnails), or null. Cheap, safe on the main thread. */
        fun cachedFlip(uri: Uri): Boolean? = flipCache[uri]

        fun forget(uri: Uri) { flipCache.remove(uri) }

        /** True when the photo carries an EXIF mirror flag (front camera with "Mirror front camera"). */
        fun isFlippedImage(ctx: Context, uri: Uri): Boolean {
            flipCache[uri]?.let { return it }
            val isImage = ctx.contentResolver.getType(uri)?.startsWith("image/") == true
            val flipped = isImage && ExifUtil.isFlipped(ExifUtil.orientation(ctx, uri))
            flipCache[uri] = flipped
            return flipped
        }
    }

    class Factory(private val ctx: Context) : Fetcher.Factory<ThumbKey> {
        override fun create(data: ThumbKey, options: Options, imageLoader: ImageLoader): Fetcher = ThumbFetcher(ctx, data)
    }
}
