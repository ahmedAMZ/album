package com.album.app

import android.app.Application
import android.app.Activity
import android.os.Bundle
import java.util.concurrent.atomic.AtomicInteger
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

object AppVisibility {
    private val started = AtomicInteger(0)
    val isForeground: Boolean get() = started.get() > 0
    fun onStarted() { started.incrementAndGet() }
    fun onStopped() { started.updateAndGet { (it - 1).coerceAtLeast(0) } }
}

class AlbumApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = AppVisibility.onStarted()
            override fun onActivityStopped(activity: Activity) = AppVisibility.onStopped()
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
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
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
        .crossfade(true)
        .build()
}
