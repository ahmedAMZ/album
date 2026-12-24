package com.album.app.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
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

@Composable
fun MagicEraserScreen(source: Bitmap, onCancel: () -> Unit, onDone: (Bitmap) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var steps by remember { mutableStateOf(listOf(source)) }     // the last one is shown, the others are for undo
    var strokes by remember { mutableStateOf(emptyList<EditStroke>()) }
    var size by remember { mutableFloatStateOf(0.05f) }
    var busy by remember { mutableStateOf(false) }
    val bmp = steps.last()
    val image = remember(bmp) { bmp.asImageBitmap() }

    BackHandler { onCancel() }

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
                TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.weight(1f))
                TextButton(
                    { if (strokes.isNotEmpty()) strokes = strokes.dropLast(1) else steps = steps.dropLast(1) },
                    enabled = !busy && (strokes.isNotEmpty() || steps.size > 1),
                ) { Text(stringResource(R.string.magic_undo)) }
                Button({ onDone(bmp) }, enabled = !busy && steps.size > 1) { Text(stringResource(R.string.ok)) }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Canvas(
                    Modifier.fillMaxSize().pointerInput(bmp, busy) {
                        if (busy) return@pointerInput
                        fun norm(o: Offset): Offset {
                            val f = fitRect(this.size.width.toFloat(), this.size.height.toFloat(), bmp.width, bmp.height)
                            return Offset(((o.x - f.left) / f.width).coerceIn(0f, 1f), ((o.y - f.top) / f.height).coerceIn(0f, 1f))
                        }
                        detectDragGestures(
                            onDragStart = { strokes = strokes + EditStroke(MARK, size, listOf(norm(it))) },
                            onDrag = { p, _ ->
                                p.consume()
                                strokes.lastOrNull()?.let { strokes = strokes.dropLast(1) + it.copy(pts = it.pts + norm(p.position)) }
                            },
                        )
                    },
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
            }
            Text(stringResource(R.string.magic_hint), style = MaterialTheme.typography.bodySmall)
            Slider(size, { size = it }, valueRange = 0.015f..0.12f)
            Button({ remove() }, Modifier.fillMaxWidth(), enabled = !busy && strokes.isNotEmpty()) {
                Text(stringResource(R.string.magic_remove))
            }
        }
    }
}
