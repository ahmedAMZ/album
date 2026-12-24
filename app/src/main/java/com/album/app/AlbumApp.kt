package com.album.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.BitmapFactoryDecoder
import coil.decode.ExifOrientationPolicy
import coil.memory.MemoryCache
import com.album.app.util.FullFetcher
import com.album.app.util.FullKey
import com.album.app.util.FullKeyer
import com.album.app.util.ThumbFetcher
import com.album.app.util.ThumbKey
import com.album.app.util.ThumbKeyer
import com.album.app.work.ThumbnailPreloadWorker

class AlbumApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        com.album.app.util.PerfGate.init(this)
        com.album.app.data.Vault.init(this)
        com.album.app.ui.Glass.init(this)
        ThumbnailPreloadWorker.schedule(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components {
            add(BitmapFactoryDecoder.Factory(exifOrientationPolicy = ExifOrientationPolicy.RESPECT_ALL))
            add(ThumbKeyer(), ThumbKey::class.java)
            add(ThumbFetcher.Factory(this@AlbumApp), ThumbKey::class.java)
            add(FullKeyer(), FullKey::class.java)
            add(FullFetcher.Factory(this@AlbumApp), FullKey::class.java)
        }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (com.album.app.util.PerfGate.lowEnd) 0.18 else 0.25).build() }
        // No fade-in on grid thumbnails: it costs frames while scrolling (the viewer decides per request).
        .crossfade(false)
        .build()
}
