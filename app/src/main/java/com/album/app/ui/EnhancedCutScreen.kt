package com.album.app.ui

import androidx.media3.common.Player
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import android.view.WindowManager
import android.os.Build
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
    exo: ExoPlayer, uri: android.net.Uri, dur: Long, aspect: Float, parts: List<LongRange>, speed: Float,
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
    fun togglePlay() {
        if (exo.playWhenReady && exo.playbackState != Player.STATE_ENDED) { exo.pause(); return }
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
        // with nothing left to play from here (a removed tail, or the very end) start again from the first kept piece
        val ahead = segs.any { it.keep && it.end - 150 > pos }
        if (!ahead || exo.playbackState == Player.STATE_ENDED) segs.firstOrNull { it.keep }?.let { seek(it.start) }
        exo.play()
    }

    // playing shows the result: removed pieces are jumped over
    LaunchedEffect(exo) {
        while (true) {
            playing = exo.playWhenReady && exo.playbackState != Player.STATE_ENDED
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
        val view = LocalView.current
        LaunchedEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            WindowInsetsControllerCompat(window, view.rootView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        val accent = MaterialTheme.colorScheme.primary
        val onAccent = MaterialTheme.colorScheme.onPrimary
        // time runs from left to right in every language
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
                Column(Modifier.displayCutoutPadding().padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onCancel) { Icon(Icons.Outlined.Close, stringResource(R.string.cancel)) }
                        Spacer(Modifier.weight(1f))
                        Surface(shape = RoundedCornerShape(50), color = Color(0xFF26292B)) {
                            Text(
                                stringResource(R.string.cut_kept, time((kept(segs).sumOf { it.last - it.first } / speed).toLong()), time(dur)),
                                Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton({ segs = history.last(); history = history.dropLast(1) }, enabled = history.isNotEmpty()) {
                            Icon(Icons.Outlined.Undo, stringResource(R.string.magic_undo))
                        }
                        Button({ onDone(kept(segs)) }, enabled = segs.any { it.keep }) { Text(stringResource(R.string.ok)) }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        AndroidView(
                            factory = { c -> TextureView(c).also { exo.setVideoTextureView(it) } },
                            modifier = Modifier.aspectRatio(aspect).clip(RoundedCornerShape(12.dp)),
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().background(Color(0xFF1B1E20), RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilledIconButton({ togglePlay() }, enabled = segs.any { it.keep }) {
                            Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null)
                        }
                        TextButton({ exo.pause(); seek(pos - 100) }) { Text("−0.1") }
                        // where we are in the finished video, and how long it will be
                        val total = segs.filter { it.keep }.sumOf { it.end - it.start }
                        val done = segs.filter { it.keep }.sumOf { (pos - it.start).coerceIn(0, it.end - it.start) }
                        Text("${time((done / speed).toLong())} / ${time((total / speed).toLong())}", style = MaterialTheme.typography.titleSmall)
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
                        Modifier.fillMaxWidth().height(92.dp).pointerInput(dur) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                val w = size.width.toFloat()
                                fun at(x: Float) = (viewStart + x / w * span()).roundToInt().toLong().coerceIn(0, dur)
                                // what the finger is on: a cut to move, the ruler to scrub, or the strip to scroll
                                // boundaries 0..size: the first and last are the ends of the video
                                fun edge(i: Int) = if (i < segs.size) segs[i].start else dur
                                var cut = (0..segs.size).minByOrNull { abs((edge(it) - viewStart) / span() * w - down.position.x) } ?: -1
                                if (abs((edge(cut) - viewStart) / span() * w - down.position.x) > 24.dp.toPx()) cut = -1
                                if (cut == 0 && !segs.first().keep || cut == segs.size && !segs.last().keep) cut = -1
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
                                            if (cut >= 0) {
                                                if (first) snapshot()
                                                // pulling an end of the video inwards makes a removed piece there
                                                if (cut == 0) {
                                                    val head = segs.first()
                                                    if (head.end - head.start < 2 * MIN_PART) continue
                                                    segs = listOf(Seg(0, MIN_PART, false), head.copy(start = MIN_PART)) + segs.drop(1)
                                                    cut = 1
                                                } else if (cut == segs.size) {
                                                    val tail = segs.last()
                                                    if (tail.end - tail.start < 2 * MIN_PART) continue
                                                    segs = segs.dropLast(1) + tail.copy(end = dur - MIN_PART) + Seg(dur - MIN_PART, dur, false)
                                                    cut = segs.lastIndex
                                                }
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
                        val round = CornerRadius(14.dp.toPx())
                        val strip = Path().apply { addRoundRect(RoundRect(0f, top, size.width, size.height, round)) }
                        fun x(ms: Long) = (ms - viewStart) / span() * size.width
                        clipRect {
                            clipPath(strip) {
                                drawRect(Color(0xFF26292B), Offset(0f, top), Size(size.width, h))
                                val cell = h * 1.2f
                                var cx = 0f
                                while (cx < size.width) {
                                    val t = viewStart + (cx + cell / 2) / size.width * span()
                                    frames.getOrNull((t / dur * frames.size).toInt().coerceIn(0, maxOf(0, frames.size - 1)))?.let {
                                        // cut the middle out of the frame instead of squeezing it
                                        val cw = minOf(it.width, (it.height * cell / h).toInt()).coerceAtLeast(1)
                                        drawImage(
                                            it.asImageBitmap(), srcOffset = IntOffset((it.width - cw) / 2, 0), srcSize = IntSize(cw, it.height),
                                            dstOffset = IntOffset(cx.roundToInt(), top.roundToInt()), dstSize = IntSize(cell.roundToInt(), h.roundToInt()),
                                        )
                                    }
                                    cx += cell
                                }
                                segs.filter { !it.keep }.forEach { drawRect(Color(0xCC000000), Offset(x(it.start), top), Size(x(it.end) - x(it.start), h)) }
                            }
                            val hw = 14.dp.toPx()
                            segs.forEachIndexed { i, s ->
                                if (!s.keep) return@forEachIndexed
                                val l = x(s.start)
                                val r = x(s.end)
                                val color = if (i == here) Color.White else accent
                                val grip = if (i == here) Color.Black else onAccent
                                drawRoundRect(color, Offset(l, top), Size(r - l, h), round, style = Stroke(3.dp.toPx()))
                                val side = minOf(hw, (r - l) / 2)
                                for (at in listOf(l, r - side)) {
                                    drawRoundRect(color, Offset(at, top), Size(side, h), CornerRadius(6.dp.toPx()))
                                    drawRoundRect(grip, Offset(at + side / 2 - 1.5.dp.toPx(), top + h * 0.3f), Size(3.dp.toPx(), h * 0.4f), CornerRadius(2.dp.toPx()))
                                }
                            }
                            drawIntoCanvas { cv ->
                                val paint = android.graphics.Paint().apply { color = android.graphics.Color.LTGRAY; textSize = 10.dp.toPx() }
                                for (n in 0..4) {
                                    val t = (viewStart + span() * n / 5).toLong()
                                    cv.nativeCanvas.drawText(time(t), size.width * n / 5 + 2, 12.dp.toPx(), paint)
                                }
                            }
                            drawRect(Color.White, Offset(x(pos) - 1.5.dp.toPx(), top - 6.dp.toPx()), Size(3.dp.toPx(), h + 6.dp.toPx()))
                            drawCircle(Color.White, 6.dp.toPx(), Offset(x(pos), top - 6.dp.toPx()))
                        }
                    }
                }
            }
        }
    }
}
