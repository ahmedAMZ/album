package com.album.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.exoplayer.ExoPlayer
import com.album.app.R
import com.album.app.util.VideoExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_PART = 200L
private data class Seg(val start: Long, val end: Long, val keep: Boolean)

/** The whole video as kept and removed pieces, from the list of kept ranges. */
private fun segments(parts: List<LongRange>, dur: Long): List<Seg> {
    val out = ArrayList<Seg>()
    var at = 0L
    for (p in parts) {
        if (p.first > at) out += Seg(at, p.first, false)
        out += Seg(p.first, minOf(p.last, dur), true)
        at = p.last
    }
    if (at < dur) out += Seg(at, dur, false)
    return out
}

/** Kept pieces that touch are one piece again. */
private fun kept(segs: List<Seg>): List<LongRange> {
    val out = ArrayList<LongRange>()
    for (s in segs) if (s.keep) {
        if (out.isNotEmpty() && out.last().last == s.start) out[out.lastIndex] = out.last().first..s.end
        else out += s.start..s.end
    }
    return out
}

private fun time(ms: Long) = "%d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms % 1000 / 100)

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
fun EnhancedCutScreen(
    exo: ExoPlayer, uri: android.net.Uri, dur: Long, aspect: Float, parts: List<LongRange>,
    onCancel: () -> Unit, onDone: (List<LongRange>) -> Unit,
) {
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        val activity = ctx.activity()
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { if (before != null) activity.requestedOrientation = before; exo.pause() }
    }
    var segs by remember { mutableStateOf(segments(parts, dur)) }
    var history by remember { mutableStateOf(emptyList<List<Seg>>()) }
    var pos by remember { mutableLongStateOf(exo.currentPosition.coerceIn(0, dur)) }
    var playing by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var viewStart by remember { mutableFloatStateOf(0f) }     // first moment on screen, ms
    val frames by produceState(emptyList<Bitmap?>()) {
        value = withContext(Dispatchers.IO) { VideoExport.filmstrip(ctx, uri, dur, 40, 160, 90) }
    }
    val maxZoom = (dur / 3000f).coerceIn(1f, 200f)            // closest view: about 3 seconds

    fun span() = dur / zoom
    fun keepInside(v: Float) = v.coerceIn(0f, maxOf(0f, dur - span()))
    fun setZoom(z: Float) {
        val middle = viewStart + span() / 2
        zoom = z.coerceIn(1f, maxZoom)
        viewStart = keepInside(middle - span() / 2)
    }
    fun seek(ms: Long) { pos = ms.coerceIn(0, dur); exo.seekTo(pos) }
    fun snapshot() { history = (history + listOf(segs)).takeLast(30) }
    val here = segs.indexOfLast { pos >= it.start }.coerceAtLeast(0)

    // playing shows the result: removed pieces are jumped over
    LaunchedEffect(exo) {
        while (true) {
            playing = exo.isPlaying
            if (playing) {
                pos = exo.currentPosition
                val s = segs.lastOrNull { pos >= it.start }
                if (s != null && (!s.keep || pos >= dur - 40)) {
                    val next = segs.firstOrNull { it.keep && it.start >= s.end }
                    if (next != null) seek(next.start) else exo.pause()
                }
                if (pos < viewStart || pos > viewStart + span()) viewStart = keepInside(pos.toFloat())
            }
            delay(30)
        }
    }

    Dialog(onCancel, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // time runs from left to right in every language
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
                Column(Modifier.safeDrawingPadding().padding(horizontal = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onCancel) { Icon(Icons.Outlined.Close, stringResource(R.string.cancel)) }
                        Text(stringResource(R.string.cut_kept, time(kept(segs).sumOf { it.last - it.first }), time(dur)), Modifier.weight(1f))
                        IconButton({ segs = history.last(); history = history.dropLast(1) }, enabled = history.isNotEmpty()) {
                            Icon(Icons.Outlined.Undo, stringResource(R.string.magic_undo))
                        }
                        Button({ onDone(kept(segs)) }, enabled = segs.any { it.keep }) { Text(stringResource(R.string.ok)) }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        AndroidView(
                            factory = { c -> TextureView(c).also { exo.setVideoTextureView(it) } },
                            modifier = Modifier.aspectRatio(aspect),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton({ if (exo.isPlaying) exo.pause() else { if (pos >= dur - 100) seek(0); exo.play() } }) {
                            Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null)
                        }
                        TextButton({ exo.pause(); seek(pos - 100) }) { Text("−0.1") }
                        Text(time(pos))
                        TextButton({ exo.pause(); seek(pos + 100) }) { Text("+0.1") }
                        Spacer(Modifier.weight(1f))
                        val s = segs[here]
                        FilledTonalButton(
                            { snapshot(); segs = segs.toMutableList().also { it[here] = s.copy(end = pos); it.add(here + 1, s.copy(start = pos)) } },
                            enabled = pos - s.start >= MIN_PART && s.end - pos >= MIN_PART,
                        ) { Icon(Icons.Outlined.ContentCut, null); Text(" " + stringResource(R.string.cut_split)) }
                        FilledTonalButton({ snapshot(); segs = segs.toMutableList().also { it[here] = s.copy(keep = !s.keep) } }) {
                            Icon(if (s.keep) Icons.Outlined.Delete else Icons.Outlined.Restore, null)
                            Text(" " + stringResource(if (s.keep) R.string.cut_remove else R.string.cut_restore))
                        }
                        IconButton({ setZoom(zoom / 2) }, enabled = zoom > 1f) { Icon(Icons.Outlined.ZoomOut, null) }
                        IconButton({ setZoom(zoom * 2) }, enabled = zoom < maxZoom) { Icon(Icons.Outlined.ZoomIn, null) }
                    }
                    Canvas(
                        Modifier.fillMaxWidth().height(80.dp).pointerInput(dur) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                val w = size.width.toFloat()
                                fun at(x: Float) = (viewStart + x / w * span()).roundToInt().toLong().coerceIn(0, dur)
                                // what the finger is on: a cut to move, the ruler to scrub, or the strip to scroll
                                var cut = (1 until segs.size).minByOrNull { abs(segs[it].start - at(down.position.x)) } ?: -1
                                if (cut > 0 && abs((segs[cut].start - viewStart) / span() * w - down.position.x) > 24.dp.toPx()) cut = -1
                                val scrub = down.position.y < 24.dp.toPx() || zoom <= 1f
                                var moved = 0f
                                var pinched = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val fingers = event.changes.filter { it.pressed }
                                    if (fingers.isEmpty()) break
                                    if (fingers.size > 1) {
                                        pinched = true
                                        setZoom(zoom * event.calculateZoom())
                                    } else if (!pinched) {
                                        val c = fingers[0]
                                        val dx = c.position.x - c.previousPosition.x
                                        val first = moved <= viewConfiguration.touchSlop
                                        moved += abs(dx)
                                        if (moved > viewConfiguration.touchSlop) {
                                            exo.pause()
                                            if (cut > 0) {
                                                if (first) snapshot()
                                                val t = at(c.position.x).coerceIn(segs[cut - 1].start + MIN_PART, segs[cut].end - MIN_PART)
                                                segs = segs.toMutableList().also {
                                                    it[cut - 1] = it[cut - 1].copy(end = t); it[cut] = it[cut].copy(start = t)
                                                }
                                                seek(t)
                                            } else if (scrub) seek(at(c.position.x))
                                            else viewStart = keepInside(viewStart - dx / w * span())
                                        }
                                    }
                                    event.changes.forEach { it.consume() }
                                }
                                if (!pinched && moved <= viewConfiguration.touchSlop) seek(at(down.position.x))
                            }
                        },
                    ) {
                        val top = 24.dp.toPx()
                        val h = size.height - top
                        fun x(ms: Long) = (ms - viewStart) / span() * size.width
                        clipRect {
                            // thumbnails: each square of the strip shows the nearest frame of its moment
                            val cell = h * 1.4f
                            var cx = 0f
                            while (cx < size.width) {
                                val t = viewStart + (cx + cell / 2) / size.width * span()
                                frames.getOrNull((t / dur * frames.size).toInt().coerceIn(0, maxOf(0, frames.size - 1)))?.let {
                                    drawImage(it.asImageBitmap(), dstOffset = IntOffset(cx.roundToInt(), top.roundToInt()), dstSize = IntSize(cell.roundToInt(), h.roundToInt()))
                                }
                                cx += cell
                            }
                            segs.forEachIndexed { i, s ->
                                val l = x(s.start)
                                val width = x(s.end) - l
                                if (!s.keep) drawRect(Color(0xCC5A0000), Offset(l, top), Size(width, h))
                                if (i == here) drawRect(Color.White, Offset(l, top), Size(width, h), style = Stroke(3.dp.toPx()))
                                if (i > 0) {
                                    drawRect(Color.White, Offset(l - 2.dp.toPx(), top), Size(4.dp.toPx(), h))
                                    drawCircle(Color.White, 8.dp.toPx(), Offset(l, top + h / 2))
                                }
                            }
                            drawIntoCanvas { cv ->
                                val paint = android.graphics.Paint().apply { color = android.graphics.Color.LTGRAY; textSize = 10.dp.toPx() }
                                for (n in 0..4) {
                                    val t = (viewStart + span() * n / 5).toLong()
                                    cv.nativeCanvas.drawText(time(t), size.width * n / 5 + 2, 12.dp.toPx(), paint)
                                }
                            }
                            drawRect(Color.Yellow, Offset(x(pos) - 1.5.dp.toPx(), 14.dp.toPx()), Size(3.dp.toPx(), size.height))
                        }
                    }
                }
            }
        }
    }
}
