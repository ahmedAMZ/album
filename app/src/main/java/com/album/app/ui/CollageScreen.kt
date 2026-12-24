package com.album.app.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.album.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import android.graphics.Canvas as AndroidCanvas

private const val MAX_PHOTOS = 9

/** The shapes offered for [n] photos; every cell is (left, top, right, bottom) as fractions of the collage. */
private fun layouts(n: Int): List<List<RectF>> {
    fun columns(count: Int, top: Float, bottom: Float) =
        List(count) { RectF(it / count.toFloat(), top, (it + 1) / count.toFloat(), bottom) }
    fun flip(cells: List<RectF>) = cells.map { RectF(it.top, it.left, it.bottom, it.right) }
    val side = columns(n, 0f, 1f)
    val bigTop = listOf(RectF(0f, 0f, 1f, 0.62f)) + columns(n - 1, 0.62f, 1f)
    val bigBottom = columns(n - 1, 0f, 0.38f) + RectF(0f, 0.38f, 1f, 1f)
    val first = n / 2
    val twoRows = columns(first, 0f, 0.5f) + columns(n - first, 0.5f, 1f)
    return listOf(side, flip(side), bigTop, flip(bigTop), bigBottom, twoRows, flip(twoRows)).distinct()
}

/** Every shape offered: the free ones for 2 to 6 photos, then plain grids of squares. */
private val Templates: List<List<RectF>> = (2..6).flatMap { layouts(it) } +
    listOf(2 to 2, 3 to 2, 2 to 3, 3 to 3).map { (cols, rows) ->
        List(cols * rows) {
            val x = it % cols
            val y = it / cols
            RectF(x / cols.toFloat(), y / rows.toFloat(), (x + 1) / cols.toFloat(), (y + 1) / rows.toFloat())
        }
    }

private val Shapes = listOf("1:1" to 1f, "4:5" to 0.8f, "9:16" to 9f / 16f, "16:9" to 16f / 9f)

/** Where a cell lands on a w x h collage: [gap] between neighbours, [border] around everything (fractions of w). */
private fun place(cell: RectF, w: Float, h: Float, gap: Float, border: Float): RectF {
    val edge = border * w
    val half = gap * w / 2f
    val aw = w - 2 * edge
    val ah = h - 2 * edge
    return RectF(
        edge + cell.left * aw + if (cell.left > 0.001f) half else 0f,
        edge + cell.top * ah + if (cell.top > 0.001f) half else 0f,
        edge + cell.right * aw - if (cell.right < 0.999f) half else 0f,
        edge + cell.bottom * ah - if (cell.bottom < 0.999f) half else 0f,
    )
}

/** Draws the photos into their cells (centre cropped) on white; a cell without a photo is grey with a plus. */
private fun drawCollage(c: AndroidCanvas, w: Float, h: Float, photos: List<Bitmap>, cells: List<RectF>, gap: Float, border: Float) {
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    c.drawRect(0f, 0f, w, h, Paint().apply { color = android.graphics.Color.WHITE })
    cells.forEachIndexed { i, cell ->
        val dst = place(cell, w, h, gap, border)
        val b = photos.getOrNull(i)
        if (b == null) {
            c.drawRect(dst, Paint().apply { color = 0xFFBDBDBD.toInt() })
            val arm = minOf(dst.width(), dst.height()) * 0.12f
            val line = Paint().apply { color = android.graphics.Color.WHITE; strokeWidth = arm / 4 }
            c.drawLine(dst.centerX() - arm, dst.centerY(), dst.centerX() + arm, dst.centerY(), line)
            c.drawLine(dst.centerX(), dst.centerY() - arm, dst.centerX(), dst.centerY() + arm, line)
        } else {
            val k = maxOf(dst.width() / b.width, dst.height() / b.height)
            val sw = (dst.width() / k).toInt()
            val sh = (dst.height() / k).toInt()
            val x = (b.width - sw) / 2
            val y = (b.height - sh) / 2
            c.drawBitmap(b, Rect(x, y, x + sw, y + sh), dst, paint)
        }
    }
}

/** A small drawing of a shape, to choose it by eye. */
@Composable
private fun TemplateIcon(cells: List<RectF>, selected: Boolean, onClick: () -> Unit) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Canvas(Modifier.size(52.dp).clickable(onClick = onClick).padding(4.dp)) {
        cells.forEach {
            val r = place(it, size.width, size.height, 0.08f, 0f)
            drawRect(color, Offset(r.left, r.top), Size(r.width(), r.height()))
        }
    }
}

@Composable
fun CollageScreen(source: Bitmap, onCancel: () -> Unit, onDone: (Bitmap) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var photos by remember { mutableStateOf(listOf(source)) }
    var layout by remember { mutableIntStateOf(0) }
    var shape by remember { mutableIntStateOf(0) }
    var gap by remember { mutableFloatStateOf(0.015f) }
    var border by remember { mutableFloatStateOf(0.015f) }
    var picked by remember { mutableStateOf<Int?>(null) }        // first photo of a swap
    var loading by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PHOTOS)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        loading = true
        scope.launch {
            val added = uris.take(MAX_PHOTOS - photos.size).mapNotNull {
                try { loadEditBitmap(ctx, it, 1600) } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
            }
            if (added.size < minOf(uris.size, MAX_PHOTOS - photos.size)) Toast.makeText(ctx, R.string.load_failed, Toast.LENGTH_SHORT).show()
            photos = (photos + added).take(MAX_PHOTOS)
            picked = null; loading = false
        }
    }
    fun pick() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    BackHandler { onCancel() }

    val cells = Templates[layout]
    val ratio = Shapes[shape].second

    fun done() {
        val w = if (ratio >= 1f) 3072 else (3072 * ratio).toInt()
        val h = (w / ratio).toInt()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawCollage(AndroidCanvas(out), w.toFloat(), h.toFloat(), photos, cells, gap, border)
        onDone(out)
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.weight(1f))
                OutlinedButton({ pick() }, enabled = !loading) { Text(stringResource(R.string.collage_pick)) }
                Button({ done() }, enabled = !loading && photos.size >= cells.size) { Text(stringResource(R.string.ok)) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Canvas(
                    Modifier.fillMaxSize().pointerInput(photos, cells, ratio) {
                        fun cellAt(o: Offset): Int {
                            val w = minOf(size.width.toFloat(), size.height * ratio)
                            val h = w / ratio
                            val x = (o.x - (size.width - w) / 2f) / w
                            val y = (o.y - (size.height - h) / 2f) / h
                            return cells.indexOfFirst { it.contains(x, y) }
                        }
                        // holding a photo takes it out of the grid
                        detectTapGestures(onLongPress = { o ->
                            val i = cellAt(o)
                            if (i in photos.indices && photos.size > 1) {
                                photos = photos.filterIndexed { n, _ -> n != i }
                                picked = null
                            }
                        }) { o ->
                            val i = cellAt(o)
                            if (i < 0) return@detectTapGestures
                            if (i >= photos.size) {
                                if (!loading) pick()
                                return@detectTapGestures
                            }
                            val j = picked
                            if (j == null) picked = i
                            else {
                                photos = photos.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
                                picked = null
                            }
                        }
                    },
                ) {
                    val w = minOf(size.width, size.height * ratio)
                    val h = w / ratio
                    drawIntoCanvas { cv ->
                        val nc = cv.nativeCanvas
                        nc.save()
                        nc.translate((size.width - w) / 2f, (size.height - h) / 2f)
                        drawCollage(nc, w, h, photos, cells, gap, border)
                        nc.restore()
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(
                stringResource(if (photos.size < cells.size) R.string.collage_hint else if (picked == null) R.string.collage_swap else R.string.collage_swap_second),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Templates.forEachIndexed { i, t -> TemplateIcon(t, layout == i) { layout = i; picked = null } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Shapes.forEachIndexed { i, s -> FilterChip(shape == i, { shape = i }, { Text(s.first) }) }
            }
            listOf(Triple(R.string.collage_gap, gap) { v: Float -> gap = v }, Triple(R.string.collage_border, border) { v: Float -> border = v })
                .forEach { (label, value, set) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${stringResource(label)} ${(value * 1000).toInt()}", Modifier.width(120.dp), style = MaterialTheme.typography.labelLarge)
                        Slider(value, set, Modifier.weight(1f), valueRange = 0f..0.06f)
                    }
                }
        }
    }
}
