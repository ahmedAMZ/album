package com.album.app.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds WHERE each photo / video was taken (EXIF GPS, video location atom), rounds it to ~10 km cells and turns the
 * cells into place names with the system Geocoder. Everything is cached on disk, so later runs are instant.
 */
class PlaceIndex(private val ctx: Context) {
    private val cells = ctx.getSharedPreferences("geo_cells", Context.MODE_PRIVATE)
    private val names = ctx.getSharedPreferences("geo_names", Context.MODE_PRIVATE)

    /** Returns media id -> place name (only for items that have a location). [onProgress] gets (done, total); (0, 0) = naming places. */
    suspend fun resolve(items: List<Media>, onProgress: (Int, Int) -> Unit): Map<Long, String> = withContext(Dispatchers.IO) {
        val canRead = ctx.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            Environment.isExternalStorageManager()
        val total = items.size
        val cellOf = ConcurrentHashMap<Long, String>()
        val fresh = ConcurrentHashMap<String, String>()
        val done = AtomicInteger(0)
        val sem = Semaphore(8)
        coroutineScope {
            items.map { m ->
                async {
                    sem.withPermit {
                        val key = "${m.id}:${m.size}"
                        var v = cells.getString(key, null)
                        if (v == null) {
                            v = readCell(m)
                            if (v != "-" || canRead) fresh[key] = v   // do not cache "none" when we could not read GPS at all
                        }
                        cellOf[m.id] = v
                        val d = done.incrementAndGet()
                        if (d % 25 == 0 || d == total) onProgress(d, total)
                    }
                }
            }.awaitAll()
        }
        if (fresh.isNotEmpty()) cells.edit().apply { fresh.forEach { (k, v) -> putString(k, v) } }.apply()

        onProgress(0, 0)
        val lang = Locale.getDefault().language
        val geocoder = try { if (Geocoder.isPresent()) Geocoder(ctx, Locale.getDefault()) else null } catch (_: Exception) { null }
        val cellName = HashMap<String, String>()
        val newNames = HashMap<String, String>()
        for (c in cellOf.values.filter { it != "-" }.toSet()) {
            val cached = names.getString("$c|$lang", null)
            if (cached != null) { cellName[c] = cached; continue }
            val parts = c.split(",")
            val la = parts[0].toDouble()
            val lo = parts[1].toDouble()
            var n: String? = null
            if (geocoder != null) {
                n = try {
                    @Suppress("DEPRECATION")
                    val a = geocoder.getFromLocation(la, lo, 1)?.firstOrNull()
                    if (a == null) null else {
                        val place = a.locality ?: a.subAdminArea ?: a.adminArea ?: a.featureName
                        val country = a.countryName
                        when {
                            place != null && country != null && place != country -> "$place, $country"
                            place != null -> place
                            else -> country
                        }
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (n != null) newNames["$c|$lang"] = n
            cellName[c] = n ?: String.format(Locale.US, "%.1f\u00B0, %.1f\u00B0", la, lo)
        }
        if (newNames.isNotEmpty()) names.edit().apply { newNames.forEach { (k, v) -> putString(k, v) } }.apply()

        val out = HashMap<Long, String>()
        cellOf.forEach { (id, c) -> cellName[c]?.let { out[id] = it } }
        out
    }

    private fun readCell(m: Media): String {
        val ll = if (m.isVideo) videoLatLong(m) else imageLatLong(m)
        return if (ll == null) "-" else String.format(Locale.US, "%.1f,%.1f", ll[0], ll[1])
    }

    private fun imageLatLong(m: Media): DoubleArray? {
        val out = FloatArray(2)
        try {
            ctx.contentResolver.openInputStream(MediaStore.setRequireOriginal(m.uri))?.use {
                if (ExifInterface(it).getLatLong(out)) return doubleArrayOf(out[0].toDouble(), out[1].toDouble())
            }
        } catch (_: Exception) {
        }
        try {
            if (ExifInterface(m.path).getLatLong(out)) return doubleArrayOf(out[0].toDouble(), out[1].toDouble())
        } catch (_: Exception) {
        }
        return null
    }

    private fun videoLatLong(m: Media): DoubleArray? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(m.path)
            val s = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) ?: return null
            val mt = Regex("([+-][0-9]+(?:\\.[0-9]+)?)([+-][0-9]+(?:\\.[0-9]+)?)").find(s) ?: return null
            return doubleArrayOf(mt.groupValues[1].toDouble(), mt.groupValues[2].toDouble())
        } catch (_: Exception) {
            return null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }
}
