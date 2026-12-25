package com.album.app.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.album.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import android.graphics.Canvas as AndroidCanvas

private const val WORK_SIDE = 640
private const val MARK = 0x99FF3B30.toInt()

/** A copy of [source] with what the strokes cover removed, or null when it could not be filled. */
private fun erase(source: Bitmap, strokes: List<EditStroke>, check: () -> Unit): Bitmap? {
    val w = source.width.toFloat()
    val h = source.height.toFloat()
    // only the surroundings of the marked area are worked on
    var l = w; var t = h; var r = 0f; var b = 0f
    for (s in strokes) for (p in s.pts) {
        val rad = s.width * w / 2
        l = minOf(l, p.x * w - rad); r = maxOf(r, p.x * w + rad)
        t = minOf(t, p.y * h - rad); b = maxOf(b, p.y * h + rad)
    }
    val margin = maxOf(r - l, b - t, 80f)
    val x = (l - margin).toInt().coerceAtLeast(0)
    val y = (t - margin).toInt().coerceAtLeast(0)
    val cw = (r + margin).toInt().coerceAtMost(source.width) - x
    val ch = (b + margin).toInt().coerceAtMost(source.height) - y
    if (cw < 16 || ch < 16) return null
    val k = minOf(1f, WORK_SIDE.toFloat() / maxOf(cw, ch))
    val ww = (cw * k).toInt().coerceAtLeast(16)
    val wh = (ch * k).toInt().coerceAtLeast(16)

    /** The marked area on a tw x th bitmap of the cut out part, [grow] pixels wider than drawn. */
    fun mask(tw: Int, th: Int, grow: Float, blur: Float): Bitmap {
        val m = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val c = AndroidCanvas(m)
        c.scale(tw / cw.toFloat(), th / ch.toFloat())
        c.translate(-x.toFloat(), -y.toFloat())
        val wider = strokes.map { it.copy(color = -1, width = it.width + grow * cw / tw / w) }
        if (blur > 0) {
            val soft = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            val sc = AndroidCanvas(soft)
            sc.scale(tw / cw.toFloat(), th / ch.toFloat())
            sc.translate(-x.toFloat(), -y.toFloat())
            drawAnnotations(sc, w, h, wider, emptyList())
            val alpha = soft.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) }, null)
            c.setMatrix(null)
            c.drawBitmap(alpha, -(alpha.width - tw) / 2f, -(alpha.height - th) / 2f, Paint().apply { color = -1 })
        } else drawAnnotations(c, w, h, wider, emptyList())
        return m
    }

    val cut = Bitmap.createBitmap(source, x, y, cw, ch)
    val work = Bitmap.createScaledBitmap(cut, ww, wh, true)
    val px = IntArray(ww * wh).also { work.getPixels(it, 0, ww, 0, 0, ww, wh) }
    val marked = IntArray(ww * wh).also { mask(ww, wh, 8f, 0f).getPixels(it, 0, ww, 0, 0, ww, wh) }
    val hole = BooleanArray(ww * wh) { marked[it] ushr 24 > 20 }
    if (!inpaint(px, hole, ww, wh, check)) return null

    // back to full size, pasted only where marked (with a soft edge); everything else stays untouched
    val filled = Bitmap.createBitmap(px, ww, wh, Bitmap.Config.ARGB_8888)
    val patch = Bitmap.createScaledBitmap(filled, cw, ch, true).copy(Bitmap.Config.ARGB_8888, true)
    AndroidCanvas(patch).drawBitmap(
        mask(cw, ch, 4f / k, 2f / k), 0f, 0f,
        Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) },
    )
    val out = source.copy(Bitmap.Config.ARGB_8888, true)
    AndroidCanvas(out).drawBitmap(patch, x.toFloat(), y.toFloat(), null)
    return out
}

/**
 * One step of a two finger pinch / drag on a w x h area whose content is scaled by [zoom] around the middle and then
 * moved by [pan]. The point between the fingers stays under them. Returns the new zoom and pan.
 */
internal fun pinchView(zoom: Float, pan: Offset, z: Float, drag: Offset, centroid: Offset, w: Float, h: Float): Pair<Float, Offset> {
    val newZoom = (zoom * z).coerceIn(1f, 8f)
    val cc = if (centroid.isSpecified) centroid - Offset(w / 2f, h / 2f) else Offset.Zero
    val maxX = (newZoom - 1f) * w / 2f
    val maxY = (newZoom - 1f) * h / 2f
    val next = cc + (pan - cc) * (newZoom / zoom) + drag
    return newZoom to Offset(next.x.coerceIn(-maxX, maxX), next.y.coerceIn(-maxY, maxY))
}

/**
 * [startZoom] and [startPan] are the view the editor had; [startPan] is measured in picture widths / heights (not pixels)
 * because this screen shows the picture at a different size. [onView] hands the view back when the screen closes.
 */
@Composable
fun MagicEraserScreen(
    source: Bitmap,
    startZoom: Float,
    startPan: Offset,
    onView: (Float, Offset) -> Unit,
    onCancel: () -> Unit,
    onDone: (Bitmap) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var steps by remember { mutableStateOf(listOf(source)) }     // the last one is shown, the others are for undo
    var strokes by remember { mutableStateOf(emptyList<EditStroke>()) }
    var size by remember { mutableFloatStateOf(0.05f) }
    var busy by remember { mutableStateOf(false) }
    val bmp = steps.last()
    val image = remember(bmp) { bmp.asImageBitmap() }

    var zoom by remember { mutableFloatStateOf(startZoom) }
    var pan by remember { mutableStateOf(Offset.Zero) }     // pixels of the picture area
    var area by remember { mutableStateOf(IntSize.Zero) }
    var placed by remember { mutableStateOf(false) }        // startPan applied, once the size is known

    fun picture() = fitRect(area.width.toFloat(), area.height.toFloat(), bmp.width, bmp.height)

    fun leave(then: () -> Unit) {
        if (placed) picture().let { onView(zoom, Offset(pan.x / it.width, pan.y / it.height)) }
        then()
    }

    BackHandler { leave(onCancel) }

    fun remove() {
        val marked = strokes
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                try { erase(bmp, marked) { ensureActive() } } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
            }
            if (result == null) Toast.makeText(ctx, R.string.magic_failed, Toast.LENGTH_SHORT).show()
            else { steps = (steps + result).takeLast(5); strokes = emptyList() }
            busy = false
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ leave(onCancel) }) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.weight(1f))
                TextButton(
                    { if (strokes.isNotEmpty()) strokes = strokes.dropLast(1) else steps = steps.dropLast(1) },
                    enabled = !busy && (strokes.isNotEmpty() || steps.size > 1),
                ) { Text(stringResource(R.string.magic_undo)) }
                Button({ leave { onDone(bmp) } }, enabled = !busy && steps.size > 1) { Text(stringResource(R.string.ok)) }
            }
            // one finger paints; two fingers zoom and move the picture, also while painting
            Box(
                Modifier.weight(1f).fillMaxWidth().clipToBounds()
                    .onSizeChanged {
                        area = it
                        if (!placed && it.width > 0 && it.height > 0) {
                            val f = picture()
                            val maxX = (zoom - 1f) * it.width / 2f
                            val maxY = (zoom - 1f) * it.height / 2f
                            pan = Offset(
                                (startPan.x * f.width).coerceIn(-maxX, maxX),
                                (startPan.y * f.height).coerceIn(-maxY, maxY),
                            )
                            placed = true
                        }
                    }
                    .pointerInput(bmp) {
                        /** A touch on the screen as a point of the picture (0..1), undoing zoom and pan. */
                        fun norm(o: Offset): Offset {
                            val f = picture()
                            val middle = Offset(this.size.width / 2f, this.size.height / 2f)
                            val p = (o - middle - pan) / zoom + middle
                            return Offset(((p.x - f.left) / f.width).coerceIn(0f, 1f), ((p.y - f.top) / f.height).coerceIn(0f, 1f))
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var painting = false
                            var twoFingers = false
                            var startedAt = 0L
                            do {
                                val ev = awaitPointerEvent()
                                if (ev.changes.count { it.pressed } >= 2) {
                                    // a stroke only just begun was the first finger of the pinch: take it back
                                    if (painting && ev.changes.first().uptimeMillis - startedAt < 250) strokes = strokes.dropLast(1)
                                    painting = false
                                    twoFingers = true
                                    val z = ev.calculateZoom()
                                    val d = ev.calculatePan()
                                    if (z != 1f || d != Offset.Zero) {
                                        val (nz, np) = pinchView(
                                            zoom, pan, z, d, ev.calculateCentroid(),
                                            this.size.width.toFloat(), this.size.height.toFloat(),
                                        )
                                        zoom = nz
                                        pan = np
                                    }
                                    ev.changes.forEach { it.consume() }
                                } else if (!twoFingers && !busy) {
                                    // after a pinch nothing is painted until every finger is up
                                    val c = ev.changes.firstOrNull { it.id == down.id && it.pressed } ?: continue
                                    if (painting) {
                                        strokes.lastOrNull()?.let { strokes = strokes.dropLast(1) + it.copy(pts = it.pts + norm(c.position)) }
                                        c.consume()
                                    } else if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                        painting = true
                                        startedAt = c.uptimeMillis
                                        strokes = strokes + EditStroke(MARK, size, listOf(norm(down.position), norm(c.position)))
                                        c.consume()
                                    }
                                }
                            } while (ev.changes.any { it.pressed })
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(
                    Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
                ) {
                    val fit = fitRect(this.size.width, this.size.height, bmp.width, bmp.height)
                    drawImage(
                        image, dstOffset = IntOffset(fit.left.roundToInt(), fit.top.roundToInt()),
                        dstSize = IntSize(fit.width.roundToInt(), fit.height.roundToInt()),
                    )
                    drawIntoCanvas { cv ->
                        val nc = cv.nativeCanvas
                        nc.save()
                        nc.translate(fit.left, fit.top)
                        drawAnnotations(nc, fit.width, fit.height, strokes, emptyList())
                        nc.restore()
                    }
                }
                if (busy) CircularProgressIndicator()
                // while zoomed: the zoom level, tap to go back to the whole picture
                if (zoom > 1.02f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero },
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.55f),
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                    ) {
                        Text(
                            "%.1f×".format(zoom), Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelLarge, color = Color.White,
                        )
                    }
                }
            }
            Text(stringResource(R.string.magic_hint), style = MaterialTheme.typography.bodySmall)
            SizeSlider(size, { size = it }, 0.015f..0.12f, Modifier.fillMaxWidth())
            Button({ remove() }, Modifier.fillMaxWidth(), enabled = !busy && strokes.isNotEmpty()) {
                Text(stringResource(R.string.magic_remove))
            }
        }
    }
}
