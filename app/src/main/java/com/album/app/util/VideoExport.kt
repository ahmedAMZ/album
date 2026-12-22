package com.album.app.util

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File

/** What the user chose in the video editor. [rotationCw] is 0/90/180/270 clockwise; [cropRatio] is width / height. */
class VideoEditSpec(
    val startMs: Long, val endMs: Long, val rotationCw: Int, val mirror: Boolean, val mute: Boolean,
    val cropRatio: Float?, val srcW: Int, val srcH: Int,
    val volume: Float = 1f,          // 1.0 = as recorded, 2.0 = twice as loud
) {
    val isUntouched get() = false
}

@androidx.annotation.OptIn(UnstableApi::class)
object VideoExport {
    /** Upright size of the video as it is displayed (rotation metadata applied). */
    fun videoSize(ctx: Context, uri: Uri): Pair<Int, Int> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) h to w else w to h
        } catch (_: Exception) {
            0 to 0
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    /** Starts the export. Call on the main thread. [onDone] is called on the main thread with true on success. */
    fun start(ctx: Context, uri: Uri, spec: VideoEditSpec, out: File, onDone: (Boolean) -> Unit): Transformer {
        val clip = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(spec.startMs)
            .setEndPositionMs(spec.endMs)
            .build()
        val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(clip).build()

        val effects = ArrayList<Effect>()
        val ratio = spec.cropRatio
        if (ratio != null && spec.srcW > 0 && spec.srcH > 0) {
            val cur = spec.srcW.toFloat() / spec.srcH
            val fx = if (cur > ratio) ratio / cur else 1f      // fraction of the width that is kept
            val fy = if (cur > ratio) 1f else cur / ratio      // fraction of the height that is kept
            effects.add(Crop(-fx, fx, -fy, fy))
        }
        if (spec.rotationCw != 0 || spec.mirror) {
            effects.add(
                ScaleAndRotateTransformation.Builder()
                    .setScale(if (spec.mirror) -1f else 1f, 1f)
                    .setRotationDegrees(((360 - spec.rotationCw) % 360).toFloat())   // the effect turns counter-clockwise
                    .build(),
            )
        }
        val audio = ArrayList<AudioProcessor>()
        if (!spec.mute && kotlin.math.abs(spec.volume - 1f) > 0.01f) audio.add(GainAudioProcessor(spec.volume))
        val edited = EditedMediaItem.Builder(item)
            .setRemoveAudio(spec.mute || spec.volume <= 0.001f)
            .setEffects(Effects(audio, effects))
            .build()

        val transformer = Transformer.Builder(ctx)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { onDone(true) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { onDone(false) }
            })
            .build()
        transformer.start(edited, out.absolutePath)
        return transformer
    }

    /** 0..100, or -1 when not known yet. Call on the main thread. */
    fun progress(t: Transformer): Int {
        val h = ProgressHolder()
        return if (t.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) h.progress else -1
    }
}
