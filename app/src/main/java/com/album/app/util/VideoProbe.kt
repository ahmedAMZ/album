package com.album.app.util

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.util.concurrent.ConcurrentHashMap

/**
 * Looks at a video BEFORE it is played and decides which decoder family to start with, so a heavy video (for example 1080p / 4K
 * on a phone whose chip only decodes up to 720p) does not first stall on the hardware decoder and only later be rescued.
 *
 * Result = the PlayerFactory level to start with:
 *  0 = the phone's hardware decoder can play it
 *  1 = hardware cannot, but the system's software decoder can at a speed it can keep up with
 *  2 = too heavy for both: FFmpeg (multi-threaded software decoding)
 */
object VideoProbe {
    private val cache = ConcurrentHashMap<String, Int>()

    fun startLevel(ctx: Context, uri: Uri, key: String): Int = cache.getOrPut(key) { compute(ctx, uri) }

    private class Info(val mime: String, val w: Int, val h: Int, val fps: Double, val profile: Int)

    private fun compute(ctx: Context, uri: Uri): Int = try {
        val info = read(ctx, uri)
        if (info == null) 0 else {
            val decoders = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { c ->
                !c.isEncoder && c.supportedTypes.any { it.equals(info.mime, ignoreCase = true) }
            }
            val hardware = decoders.filter { it.isHardwareAccelerated && !it.isSoftwareOnly }
            val software = decoders.filter { it.isSoftwareOnly }
            when {
                hardware.isEmpty() && software.isEmpty() -> 2                        // nobody on the phone knows this codec
                hardware.any { canPlay(it, info) } -> 0
                software.any { canPlay(it, info) } && info.w.toLong() * info.h * info.fps <= SOFTWARE_LIMIT -> 1
                else -> 2
            }
        }
    } catch (_: Throwable) {
        0
    }

    private fun canPlay(codec: MediaCodecInfo, i: Info): Boolean = try {
        val caps = codec.getCapabilitiesForType(codec.supportedTypes.first { it.equals(i.mime, ignoreCase = true) })
        val v = caps.videoCapabilities ?: return false
        val sizeOk = v.areSizeAndRateSupported(i.w, i.h, i.fps) || v.areSizeAndRateSupported(i.h, i.w, i.fps)
        val profileOk = i.profile <= 0 || caps.profileLevels.any { it.profile == i.profile }    // e.g. 10-bit HEVC
        sizeOk && profileOk
    } catch (_: Throwable) {
        false
    }

    private fun read(ctx: Context, uri: Uri): Info? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            for (t in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(t)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                val w = f.getInteger(MediaFormat.KEY_WIDTH)
                val h = f.getInteger(MediaFormat.KEY_HEIGHT)
                val fps = number(f, MediaFormat.KEY_FRAME_RATE).takeIf { it > 0 } ?: 30.0
                val profile = if (f.containsKey(MediaFormat.KEY_PROFILE)) number(f, MediaFormat.KEY_PROFILE).toInt() else 0
                return Info(mime, w, h, fps.coerceIn(1.0, 240.0), profile)
            }
            return null
        } finally {
            try { ex.release() } catch (_: Throwable) {}
        }
    }

    private fun number(f: MediaFormat, key: String): Double {
        if (!f.containsKey(key)) return 0.0
        return try { f.getInteger(key).toDouble() } catch (_: Throwable) {
            try { f.getFloat(key).toDouble() } catch (_: Throwable) { 0.0 }
        }
    }

    /** Pixels per second the system's single-threaded software decoder can still be expected to manage: about 1080p at 30 fps. */
    private const val SOFTWARE_LIMIT = 1920L * 1080L * 36L
}
