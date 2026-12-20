package com.album.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.album.app.util.ThumbFetcher
import com.album.app.util.ThumbKey
import com.album.app.util.ThumbKeyer
import com.album.app.work.ThumbnailPreloadWorker

class AlbumApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        ThumbnailPreloadWorker.schedule(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components {
            add(ThumbKeyer(), ThumbKey::class.java)
            add(ThumbFetcher.Factory(this@AlbumApp), ThumbKey::class.java)
        }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
        .crossfade(true)
        .build()
}
