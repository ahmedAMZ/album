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

private const val MAX_PHOTOS = 6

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

private val Shapes = listOf("1:1" to 1f, "4:5" to 0.8f, "9:16" to 9f / 16f, "16:9" to 16f / 9f)

/** Draws the photos into their cells (centre cropped) on a white w x h surface. Used for preview and result. */
private fun drawCollage(c: AndroidCanvas, w: Float, h: Float, photos: List<Bitmap>, cells: List<RectF>, gap: Float) {
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val half = gap * w / 2f
    c.drawRect(0f, 0f, w, h, Paint().apply { color = android.graphics.Color.WHITE })
    photos.zip(cells).forEach { (b, cell) ->
        // the same border around the collage as between two photos
        val dst = RectF(half + cell.left * (w - 2 * half) + half, half + cell.top * (h - 2 * half) + half,
            half + cell.right * (w - 2 * half) - half, half + cell.bottom * (h - 2 * half) - half)
        val k = maxOf(dst.width() / b.width, dst.height() / b.height)
        val sw = (dst.width() / k).toInt()
        val sh = (dst.height() / k).toInt()
        val x = (b.width - sw) / 2
        val y = (b.height - sh) / 2
        c.drawBitmap(b, Rect(x, y, x + sw, y + sh), dst, paint)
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
    var picked by remember { mutableStateOf<Int?>(null) }        // first photo of a swap
    var loading by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PHOTOS)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        loading = true
        scope.launch {
            val added = uris.take(MAX_PHOTOS - 1).mapNotNull {
                try { loadEditBitmap(ctx, it, 1600) } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
            }
            if (added.size < minOf(uris.size, MAX_PHOTOS - 1)) Toast.makeText(ctx, R.string.load_failed, Toast.LENGTH_SHORT).show()
            photos = listOf(source) + added
            layout = 0; picked = null; loading = false
        }
    }
    fun pick() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    BackHandler { onCancel() }

    val all = layouts(photos.size.coerceAtLeast(2))
    val cells = all[layout.coerceIn(0, all.lastIndex)]
    val ratio = Shapes[shape].second

    fun done() {
        val w = if (ratio >= 1f) 3072 else (3072 * ratio).toInt()
        val h = (w / ratio).toInt()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawCollage(AndroidCanvas(out), w.toFloat(), h.toFloat(), photos, cells, gap)
        onDone(out)
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.weight(1f))
                OutlinedButton({ pick() }, enabled = !loading) { Text(stringResource(R.string.collage_pick)) }
                Button({ done() }, enabled = !loading && photos.size > 1) { Text(stringResource(R.string.ok)) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Canvas(
                    Modifier.fillMaxSize().pointerInput(photos, cells, ratio) {
                        detectTapGestures { o ->
                            val w = minOf(size.width.toFloat(), size.height * ratio)
                            val h = w / ratio
                            val x = (o.x - (size.width - w) / 2f) / w
                            val y = (o.y - (size.height - h) / 2f) / h
                            val i = cells.indexOfFirst { it.contains(x, y) }
                            if (i !in photos.indices) return@detectTapGestures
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
                        drawCollage(nc, w, h, photos, cells, gap)
                        nc.restore()
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(
                stringResource(if (photos.size < 2) R.string.collage_hint else if (picked == null) R.string.collage_swap else R.string.collage_swap_second),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                all.indices.forEach { i -> FilterChip(layout == i, { layout = i; picked = null }, { Text("${i + 1}") }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Shapes.forEachIndexed { i, s -> FilterChip(shape == i, { shape = i }, { Text(s.first) }) }
            }
            Slider(gap, { gap = it }, valueRange = 0f..0.05f)
        }
    }
}
