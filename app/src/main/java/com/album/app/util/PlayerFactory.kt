package com.album.app.util

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import android.os.Handler
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory

/**
 * The one place that builds the video player, tuned for big and heavy files.
 *
 * [level] 0 = normal: hardware decoders first (fast, cool, light on the battery).
 * [level] 1 = "rescue": software decoders first (FFmpeg for sound).
 * [level] 2 = last resort: FFmpeg also for the picture. It is used automatically after the hardware decoder refused the video
 * (too big, too high a bit rate, an unusual profile such as 10-bit HEVC, ...). Software decoding is slower but can play
 * a lot of videos the hardware chip cannot.
 *
 * The FFmpeg decoders come from the NextLib library (the engine of the Next Player app). They cover H.264, HEVC, VP8, VP9,
 * AV1 video and AAC, MP3, AC3, E-AC3, DTS, TrueHD, FLAC, Opus, Vorbis, ALAC, AMR audio. At level 0 they are used
 * automatically whenever the phone's own decoder is missing or fails for a track (for example AC3 / DTS sound or an
 * AV1 video on an older phone).
 */
object PlayerFactory {
    @androidx.annotation.OptIn(UnstableApi::class)
    fun create(ctx: Context, level: Int = 0, handleAudioFocus: Boolean = true): ExoPlayer {
        val renderers = QuietRenderersFactory(ctx, allowFfmpegVideo = level >= 2)
            .setExtensionRendererMode(
                if (level >= 1) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER   // FFmpeg sound first
                else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,                  // phone decoder first, FFmpeg as backup
            )
            .setEnableDecoderFallback(true)                  // if one decoder fails to start, try the next one
            .forceEnableMediaCodecAsynchronousQueueing()     // keeps the decoder fed on a background thread: fewer dropped frames
            .setAllowedVideoJoiningTimeMs(5_000)
        if (level >= 1) renderers.setMediaCodecSelector(softwareFirst)

        // Plenty of read-ahead and some back-buffer (so a short rewind does not re-read the file); the sizes are
        // limited by time, not by bytes, so a 4K / 100 Mbps video still gets its full buffer.
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 60_000, 1_500, 3_000)
            .setBackBuffer(15_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        // Seeking in files whose index is missing or broken (some TS / AVI / old MP4 files).
        val extractors = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)   // DTS sound in .ts / .m2ts

        return ExoPlayer.Builder(ctx, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx, extractors))
            .setLoadControl(load)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                handleAudioFocus,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)  // jump to the nearest key frame: scrubbing a heavy video stays smooth
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
    }

    /**
     * FFmpeg for sound always; FFmpeg for PICTURE only when [allowFfmpegVideo] (the last rescue level). The FFmpeg video
     * renderer drew some portrait videos sideways and cut into strips, so the phone's own decoders (hardware, then the
     * software ones of the system) are tried first.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private class QuietRenderersFactory(ctx: Context, private val allowFfmpegVideo: Boolean) : NextRenderersFactory(ctx) {
        override fun buildVideoRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            eventHandler: Handler,
            eventListener: VideoRendererEventListener,
            allowedVideoJoiningTimeMs: Long,
            out: ArrayList<Renderer>,
        ) {
            super.buildVideoRenderers(
                context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
            )
            if (!allowFfmpegVideo) {
                out.removeAll { r ->
                    val n = r.javaClass.name.lowercase()
                    n.contains("ffmpeg") || n.contains("nextlib")
                }
            }
        }
    }

    /** Hardware decoders are still listed, but only after the software ones. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private val softwareFirst = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        MediaCodecUtil.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            .sortedBy { if (it.softwareOnly) 0 else 1 }
    }
}
