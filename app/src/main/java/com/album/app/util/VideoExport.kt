package com.album.app.util

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Everything the user chose in the video editor.
 * Adjustments are in -1..1. [rotation] is 0/90/180/270 clockwise, [ratio] is width / height of the final picture.
 * [denoise] is 0 (off) .. 3 (strong). [volume] is a gain (1 = unchanged).
 */
data class VideoEdits(
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val srcW: Int = 0,
    val srcH: Int = 0,
    val rotation: Int = 0,
    val mirror: Boolean = false,
    val ratio: Float? = null,
    /** Free crop: left, top, right, bottom (0..1) of the picture as the user sees it, turned and mirrored. */
    val box: List<Float>? = null,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
    val tint: Float = 0f,
    val filter: Int = 0,
    val filterStrength: Float = 1f,
    val speed: Float = 1f,
    val mute: Boolean = false,
    val volume: Float = 1f,
    val denoise: Int = 0,
    val fadeIn: Boolean = false,
    val fadeOut: Boolean = false,
    val fadeMs: Long = 1000L,
) {
    val oddTurn get() = rotation % 180 != 0

    /** Size after rotation (before any ratio crop). */
    val rotatedW get() = if (oddTurn) srcH else srcW
    val rotatedH get() = if (oddTurn) srcW else srcH

    /** Mirror is meant in the picture the user sees, so after a quarter turn it flips the other local axis. */
    val flipX get() = if (mirror && !oddTurn) -1f else 1f
    val flipY get() = if (mirror && oddTurn) -1f else 1f

    val hasAdjust get() = brightness != 0f || contrast != 0f || saturation != 0f || warmth != 0f || tint != 0f
}

/** Colour maths for adjustments and filters. Matrices are 4x4, row-major, acting on (r, g, b, 1). */
object VideoColor {
    val FILTER_COUNT = 10

    private fun identity() = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    /** a * b (apply b first, then a). */
    private fun mul(a: FloatArray, b: FloatArray): FloatArray {
        val o = FloatArray(16)
        for (r in 0 until 4) for (c in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[r * 4 + k] * b[k * 4 + c]
            o[r * 4 + c] = s
        }
        return o
    }

    private fun scaleRgb(r: Float, g: Float, b: Float) = floatArrayOf(
        r, 0f, 0f, 0f,
        0f, g, 0f, 0f,
        0f, 0f, b, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun offset(t: Float) = floatArrayOf(
        1f, 0f, 0f, t,
        0f, 1f, 0f, t,
        0f, 0f, 1f, t,
        0f, 0f, 0f, 1f,
    )

    private fun contrastM(k: Float): FloatArray {
        val t = 0.5f * (1f - k)
        return floatArrayOf(
            k, 0f, 0f, t,
            0f, k, 0f, t,
            0f, 0f, k, t,
            0f, 0f, 0f, 1f,
        )
    }

    private fun satM(f: Float): FloatArray {
        val lr = 0.2126f
        val lg = 0.7152f
        val lb = 0.0722f
        val a = 1f - f
        return floatArrayOf(
            a * lr + f, a * lg, a * lb, 0f,
            a * lr, a * lg + f, a * lb, 0f,
            a * lr, a * lg, a * lb + f, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    private val sepia = floatArrayOf(
        0.393f, 0.769f, 0.189f, 0f,
        0.349f, 0.686f, 0.168f, 0f,
        0.272f, 0.534f, 0.131f, 0f,
        0f, 0f, 0f, 1f,
    )

    /** The matrix of one preset filter (0 = original). */
    fun filterMatrix(id: Int): FloatArray = when (id) {
        1 -> satM(0f)                                                                   // black & white
        2 -> mul(offset(-0.02f), mul(contrastM(1.35f), satM(0f)))                       // noir
        3 -> sepia
        4 -> mul(contrastM(1.1f), satM(1.45f))                                          // vivid
        5 -> mul(satM(1.1f), scaleRgb(1.12f, 1f, 0.88f))                                // warm
        6 -> scaleRgb(0.9f, 1f, 1.12f)                                                  // cool
        7 -> mul(offset(0.05f), mul(contrastM(0.82f), satM(0.8f)))                      // fade
        8 -> mul(offset(0.03f), mul(contrastM(0.9f), mul(scaleRgb(1.08f, 1f, 0.88f), satM(0.75f))))   // vintage
        9 -> mul(contrastM(1.4f), satM(0.8f))                                           // dramatic
        else -> identity()
    }

    private fun blend(m: FloatArray, s: Float): FloatArray {
        val id = identity()
        val o = FloatArray(16)
        for (i in 0 until 16) o[i] = id[i] + s * (m[i] - id[i])
        return o
    }

    /** Row-major -> column-major, which is what OpenGL (and RgbMatrix) wants. */
    private fun toGl(m: FloatArray): FloatArray {
        val o = FloatArray(16)
        for (r in 0 until 4) for (c in 0 until 4) o[c * 4 + r] = m[r * 4 + c]
        return o
    }

    /** All adjustments plus the chosen filter as one OpenGL matrix, or null when nothing changes the colours. */
    fun glMatrix(e: VideoEdits): FloatArray? {
        if (!e.hasAdjust && e.filter == 0) return null
        var m = identity()
        if (e.brightness != 0f) m = mul(offset(e.brightness * 0.3f), m)
        if (e.contrast != 0f) m = mul(contrastM(1f + e.contrast * 0.7f), m)
        if (e.saturation != 0f) m = mul(satM(1f + e.saturation), m)
        if (e.warmth != 0f) m = mul(scaleRgb(1f + 0.18f * e.warmth, 1f, 1f - 0.18f * e.warmth), m)
        if (e.tint != 0f) m = mul(scaleRgb(1f, 1f - 0.18f * e.tint, 1f), m)
        if (e.filter != 0) m = mul(blend(filterMatrix(e.filter), e.filterStrength.coerceIn(0f, 1f)), m)
        return toGl(m)
    }

    /**
     * The same colour change as a Compose-style 4x5 colour matrix (offsets in 0..255), for the filter thumbnails.
     * Only the filter itself is used, at full strength.
     */
    fun previewMatrix4x5(id: Int): FloatArray {
        val m = filterMatrix(id)
        val o = FloatArray(20)
        for (r in 0 until 3) {
            for (c in 0 until 3) o[r * 5 + c] = m[r * 4 + c]
            o[r * 5 + 4] = m[r * 4 + 3] * 255f      // translation column -> offset column (0..255)
        }
        o[3 * 5 + 3] = 1f                           // alpha stays as it is
        return o
    }
}

/** A fixed colour matrix; used for the live preview inside the player. */
@androidx.annotation.OptIn(UnstableApi::class)
class StaticRgbMatrix(private val glMatrix: FloatArray) : RgbMatrix {
    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray = glMatrix
}

/** A stable effect instance whose matrix can be updated without rebuilding Media3's GL pipeline. */
@androidx.annotation.OptIn(UnstableApi::class)
class MutableRgbMatrix : RgbMatrix {
    @Volatile
    private var current = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    fun update(matrix: FloatArray?) {
        current = matrix?.copyOf() ?: floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray = current
}

/** Colour matrix that also fades the picture in and out (to black), used for the export. */
@androidx.annotation.OptIn(UnstableApi::class)
class FadingRgbMatrix(
    private val base: FloatArray?,
    private val fadeInUs: Long,
    private val fadeOutUs: Long,
    private val totalUs: Long,
) : RgbMatrix {
    private val ident = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
        val m = (base ?: ident).copyOf()
        var f = 1f
        if (fadeInUs > 0 && presentationTimeUs < fadeInUs) f = presentationTimeUs.toFloat() / fadeInUs
        if (fadeOutUs > 0 && totalUs > 0) {
            val left = totalUs - presentationTimeUs
            if (left < fadeOutUs) f = minOf(f, left.toFloat() / fadeOutUs)
        }
        f = f.coerceIn(0f, 1f)
        if (f < 1f) {
            // column-major: the rows of r, g, b are indices 0,4,8,12 / 1,5,9,13 / 2,6,10,14
            for (c in 0 until 4) {
                m[c * 4] *= f
                m[c * 4 + 1] *= f
                m[c * 4 + 2] *= f
            }
        }
        return m
    }
}

/**
 * Sound clean-up for the export: gain with a soft limiter, a high-pass filter against rumble / wind / hum,
 * a noise gate that quiets steady background noise between speech, and fade in / out.
 * It is a light-weight cleaner, not a studio noise remover.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class VoiceCleanProcessor(
    private val gain: Float,
    private val denoise: Int,
    private val fadeInUs: Long,
    private val fadeOutUs: Long,
    private val totalUs: Long,
) : BaseAudioProcessor() {
    private var framesDone = 0L
    private var hpIn = FloatArray(0)
    private var hpOut = FloatArray(0)
    private var env = 0f
    private var gate = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount < 1) {
            return AudioProcessor.AudioFormat.NOT_SET   // inactive: audio passes through untouched
        }
        hpIn = FloatArray(inputAudioFormat.channelCount)
        hpOut = FloatArray(inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return
        val ch = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        val frameBytes = 2 * ch
        val frames = remaining / frameBytes
        val out = replaceOutputBuffer(frames * frameBytes)

        val hpFc = when (denoise) { 1 -> 70f; 2 -> 100f; 3 -> 140f; else -> 0f }
        val hpA = if (hpFc > 0f) 1f / (1f + (2f * Math.PI.toFloat() * hpFc / rate)) else 0f
        val thr = when (denoise) { 1 -> 0.0032f; 2 -> 0.0080f; 3 -> 0.0178f; else -> 0f }   // about -50 / -42 / -35 dBFS
        val floor = when (denoise) { 1 -> 0.35f; 2 -> 0.18f; 3 -> 0.07f; else -> 1f }
        val envUp = 1f - exp(-1f / (0.002f * rate))
        val envDown = 1f - exp(-1f / (0.08f * rate))
        val gateUp = 1f - exp(-1f / (0.006f * rate))
        val gateDown = 1f - exp(-1f / (0.12f * rate))

        var pos = inputBuffer.position()
        val tmp = FloatArray(ch)
        for (n in 0 until frames) {
            var sumAbs = 0f
            // first pass: high-pass each channel, measure the level
            for (c in 0 until ch) {
                var x = inputBuffer.getShort(pos + 2 * c) / 32768f
                if (hpA > 0f) {
                    val y = hpA * (hpOut[c] + x - hpIn[c])
                    hpIn[c] = x
                    hpOut[c] = y
                    x = y
                }
                tmp[c] = x
                sumAbs += abs(x)
            }
            if (thr > 0f) {
                val lvl = sumAbs / ch
                env += (lvl - env) * (if (lvl > env) envUp else envDown)
                val target = if (env > thr) 1f else floor
                gate += (target - gate) * (if (target > gate) gateUp else gateDown)
            }
            // fades
            var fade = 1f
            if (fadeInUs > 0 || fadeOutUs > 0) {
                val tUs = framesDone * 1_000_000L / rate
                if (fadeInUs > 0 && tUs < fadeInUs) fade = tUs.toFloat() / fadeInUs
                if (fadeOutUs > 0 && totalUs > 0) {
                    val left = totalUs - tUs
                    if (left < fadeOutUs) fade = minOf(fade, left.toFloat() / fadeOutUs)
                }
                fade = fade.coerceIn(0f, 1f)
            }
            val k = gain * gate * fade
            for (c in 0 until ch) {
                var y = tmp[c] * k
                val a = abs(y)
                if (a > 0.8f) {                         // soft limiter so boosting does not clip
                    val s = 0.8f + 0.2f * tanh((a - 0.8f) / 0.2f)
                    y = if (y < 0f) -s else s
                }
                out.putShort((y * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            pos += frameBytes
            framesDone++
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }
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

    /** Evenly spaced preview frames for the trim strip (upright, scaled to about [h] pixels tall). May take a moment. */
    fun filmstrip(ctx: Context, uri: Uri, durationMs: Long, count: Int, w: Int, h: Int): List<android.graphics.Bitmap?> {
        val r = MediaMetadataRetriever()
        val list = ArrayList<android.graphics.Bitmap?>()
        try {
            r.setDataSource(ctx, uri)
            for (i in 0 until count) {
                val tUs = (durationMs * 1000L * (2 * i + 1)) / (2L * count)
                val bmp = try {
                    r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
                } catch (_: Throwable) { null }
                list.add(bmp)
            }
        } catch (_: Throwable) {
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
        return list
    }

    /** Starts the export. Call on the main thread. [onDone] is called on the main thread with true on success. */
    fun start(ctx: Context, uri: Uri, e: VideoEdits, out: File, onDone: (Boolean) -> Unit): Transformer {
        val clip = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(e.startMs)
            .setEndPositionMs(e.endMs)
            .build()
        val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(clip).build()

        val speed = e.speed.coerceIn(0.25f, 4f)
        val outUs = ((e.endMs - e.startMs) * 1000L / speed).toLong().coerceAtLeast(1L)
        val fadeUs = e.fadeMs * 1000L

        val video = ArrayList<Effect>()
        // 1) turn + mirror
        if (e.rotation != 0 || e.mirror) {
            video.add(
                ScaleAndRotateTransformation.Builder()
                    .setScale(e.flipX, e.flipY)
                    .setRotationDegrees(((360 - e.rotation) % 360).toFloat())   // the effect turns counter-clockwise
                    .build(),
            )
        }
        // 2) crop to a ratio (measured on the turned picture)
        val ratio = e.ratio
        if (ratio != null && e.srcW > 0 && e.srcH > 0) {
            val cur = e.rotatedW.toFloat() / e.rotatedH
            val fx = if (cur > ratio) ratio / cur else 1f
            val fy = if (cur > ratio) 1f else cur / ratio
            if (fx < 0.999f || fy < 0.999f) video.add(Crop(-fx, fx, -fy, fy))
        }
        // free crop, in the -1..1 coordinates of the effect (y points up)
        e.box?.let { (l, t, r, b) -> video.add(Crop(2 * l - 1, 2 * r - 1, 1 - 2 * b, 1 - 2 * t)) }
        // 3) colours, filter and fades in one pass
        val colour = VideoColor.glMatrix(e)
        val fadeIn = if (e.fadeIn) fadeUs else 0L
        val fadeOut = if (e.fadeOut) fadeUs else 0L
        if (colour != null || fadeIn > 0 || fadeOut > 0) video.add(FadingRgbMatrix(colour, fadeIn, fadeOut, outUs))

        val audio = ArrayList<AudioProcessor>()
        val needAudio = e.volume != 1f || e.denoise > 0 || fadeIn > 0 || fadeOut > 0
        if (!e.mute && needAudio) audio.add(VoiceCleanProcessor(e.volume, e.denoise, fadeIn, fadeOut, outUs))

        // Media3 1.5.0 does not expose EditedMediaItem.Builder.setSpeed().
        // Apply the speed curve as a video effect instead.
        if (speed != 1f) {
            video.add(
                SpeedChangeEffect(
                    object : SpeedProvider {
                        override fun getSpeed(timeUs: Long): Float = speed
                        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
                    }
                )
            )
        }
        val edited = EditedMediaItem.Builder(item)
            .setRemoveAudio(e.mute)
            .setEffects(Effects(audio, video))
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
