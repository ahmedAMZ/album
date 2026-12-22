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
import androidx.media3.extractor.DefaultExtractorsFactory

/**
 * The one place that builds the video player, tuned for big and heavy files.
 *
 * [level] 0 = normal: hardware decoders first (fast, cool, light on the battery).
 * [level] 1 = "rescue": software decoders first. It is used automatically after the hardware decoder refused the video
 * (too big, too high a bit rate, an unusual profile such as 10-bit HEVC, ...). Software decoding is slower but can play
 * a lot of videos the hardware chip cannot.
 */
object PlayerFactory {
    @androidx.annotation.OptIn(UnstableApi::class)
    fun create(ctx: Context, level: Int = 0, handleAudioFocus: Boolean = true): ExoPlayer {
        val renderers = DefaultRenderersFactory(ctx)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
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
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)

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

    /** Hardware decoders are still listed, but only after the software ones. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private val softwareFirst = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        MediaCodecUtil.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            .sortedBy { if (it.softwareOnly) 0 else 1 }
    }
}
