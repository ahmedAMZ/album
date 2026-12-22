package com.album.app.util

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.SpeedChangeEffect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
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
    val straighten: Float = 0f,      // extra turn in degrees, clockwise positive (-45..45)
    val speed: Float = 1f,           // 1.0 = normal, 2.0 = twice as fast, 0.5 = slow motion
    val adjust: List<Float> = emptyList(),   // the Adjust sliders, see AdjustLut (empty = untouched)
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
        val changesSpeed = abs(spec.speed - 1f) > 0.01f
        if (changesSpeed) effects.add(SpeedChangeEffect(spec.speed))
        if (!AdjustLut.isNeutral(spec.adjust)) effects.add(AdjustLut.effect(spec.adjust))

        // Geometry: 1) turn the picture (90-degree steps + the straighten angle; the frame grows to the turned picture's
        // bounding box), 2) cut out the largest rectangle of the wanted shape that lies completely inside the turned
        // picture (no empty corners), 3) mirror. [srcW] x [srcH] is the upright size of the original video.
        val w = spec.srcW.toFloat()
        val h = spec.srcH.toFloat()
        if (w > 0f && h > 0f) {
            val phi = spec.rotationCw + spec.straighten
            val phiMod = ((phi % 360f) + 360f) % 360f
            if (phiMod > 0.01f && phiMod < 359.99f) {
                effects.add(ScaleAndRotateTransformation.Builder().setRotationDegrees((360f - phiMod) % 360f).build())   // the effect turns counter-clockwise
            }
            val rad = Math.toRadians(phi.toDouble())
            val c = abs(cos(rad)).toFloat()
            val s = abs(sin(rad)).toFloat()
            val boxW = w * c + h * s
            val boxH = w * s + h * c
            val q0 = if (spec.rotationCw % 180 == 0) w / h else h / w
            val q = spec.cropRatio ?: q0
            val keepH = min(w / (q * c + s), h / (q * s + c))
            val fx = (q * keepH / boxW).coerceIn(0.01f, 1f)
            val fy = (keepH / boxH).coerceIn(0.01f, 1f)
            if (fx < 0.999f || fy < 0.999f) effects.add(Crop(-fx, fx, -fy, fy))
        }
        if (spec.mirror) effects.add(ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build())
        val audio = ArrayList<AudioProcessor>()
        if (changesSpeed && !spec.mute) audio.add(SonicAudioProcessor().apply { setSpeed(spec.speed); setPitch(1f) })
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
