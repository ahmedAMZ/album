package com.album.app.util

import android.content.Context
import android.location.Geocoder
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import com.album.app.data.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/** Everything the details panel shows beyond what MediaStore already knows. Every field is optional. */
data class MediaDetails(
    val phone: String? = null,        // "Samsung SM-S918B"
    val lens: String? = null,
    val shooting: String? = null,     // "ƒ/1.8 · 1/120 s · ISO 100 · 5.4 mm"
    val flash: Boolean = false,
    val lat: Double? = null,
    val lon: Double? = null,
    val place: String? = null,
    val videoInfo: String? = null,    // "30 fps · 17.2 Mbps"
    val orientation: String? = null,  // "7 (mirrored)" - the EXIF orientation the file carries, for diagnosing flipped photos
)

@Suppress("DEPRECATION")
object MediaInfo {
    suspend fun load(ctx: Context, m: Media): MediaDetails = withContext(Dispatchers.IO) {
        var d = if (m.isVideo) video(ctx, m) else image(ctx, m)
        val lat = d.lat; val lon = d.lon
        if (lat != null && lon != null) d = d.copy(place = placeName(ctx, lat, lon))
        d
    }

    private fun image(ctx: Context, m: Media): MediaDetails {
        val exif = openExif(ctx, m) ?: return MediaDetails(orientation = "?")
        val o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)
        val orientationText = when (o) {
            0 -> "none (pixels shown as they are)"
            1 -> "1 (normal)"
            2, 4, 5, 7 -> "$o (mirrored)"
            else -> "$o (rotated)"
        }
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
        // "Samsung Samsung SM-S918B" -> "Samsung SM-S918B"
        val phone = when {
            model.isEmpty() -> make
            make.isEmpty() || model.startsWith(make, ignoreCase = true) -> model
            else -> "$make $model"
        }.ifBlank { null }
        val parts = ArrayList<String>()
        exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { parts += "ƒ/" + trim(it) }
        exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let {
            parts += if (it < 1) "1/${(1 / it).roundToInt()} s" else trim(it) + " s"
        }
        exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0).takeIf { it > 0 }?.let { parts += "ISO $it" }
        exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let { parts += trim(it) + " mm" }
        val flash = exif.getAttributeInt(ExifInterface.TAG_FLASH, 0) and 1 == 1
        val ll = FloatArray(2)
        val has = try { exif.getLatLong(ll) } catch (_: Exception) { false }
        return MediaDetails(
            phone = phone,
            lens = exif.getAttribute("LensModel")?.trim()?.ifBlank { null },
            shooting = parts.joinToString("  ·  ").ifBlank { null },
            flash = flash, orientation = orientationText,
            lat = if (has) ll[0].toDouble() else null, lon = if (has) ll[1].toDouble() else null,
        )
    }

    private fun openExif(ctx: Context, m: Media): ExifInterface? {
        try {
            ctx.contentResolver.openInputStream(MediaStore.setRequireOriginal(m.uri))?.use { return ExifInterface(it) }
        } catch (_: Exception) {
        }
        try {
            ctx.contentResolver.openInputStream(m.uri)?.use { return ExifInterface(it) }
        } catch (_: Exception) {
        }
        return null
    }

    private fun video(ctx: Context, m: Media): MediaDetails {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, m.uri)
            val parts = ArrayList<String>()
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()?.takeIf { it > 0 }
                ?.let { parts += trim(it) + " fps" }
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.takeIf { it > 0 }
                ?.let { parts += String.format(Locale.US, "%.1f Mbps", it / 1_000_000.0) }
            var lat: Double? = null; var lon: Double? = null
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)?.let { s ->
                Regex("([+-][0-9]+(?:\\.[0-9]+)?)([+-][0-9]+(?:\\.[0-9]+)?)").find(s)?.let {
                    lat = it.groupValues[1].toDoubleOrNull(); lon = it.groupValues[2].toDoubleOrNull()
                }
            }
            return MediaDetails(videoInfo = parts.joinToString("  ·  ").ifBlank { null }, lat = lat, lon = lon)
        } catch (_: Exception) {
            return MediaDetails()
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    @Suppress("DEPRECATION")
    private fun placeName(ctx: Context, lat: Double, lon: Double): String? = try {
        if (!Geocoder.isPresent()) null else {
            val a = Geocoder(ctx, Locale.getDefault()).getFromLocation(lat, lon, 1)?.firstOrNull()
            a?.let { listOfNotNull(it.subLocality ?: it.locality, it.adminArea, it.countryName).distinct().joinToString(", ") }?.ifBlank { null }
        }
    } catch (_: Exception) {
        null
    }

    private fun trim(v: Double): String = String.format(Locale.US, "%.1f", v).removeSuffix(".0")
}
