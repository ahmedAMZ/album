package com.album.app.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.util.DocumentScan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Corners as fractions of the picture: top-left, top-right, bottom-right, bottom-left. */
internal val WholePicture = listOf(Offset(0f, 0f), Offset(1f, 0f), Offset(1f, 1f), Offset(0f, 1f))

private fun scaled(b: Bitmap, maxSide: Int): Bitmap {
    val k = maxSide.toFloat() / maxOf(b.width, b.height)
    return if (k >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * k).roundToInt(), (b.height * k).roundToInt(), true)
}

private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

internal fun autoCorners(b: Bitmap): List<Offset>? {
    val s = scaled(b, 500)
    val q = DocumentScan.detect(pixels(s), s.width, s.height) ?: return null
    return List(4) { Offset((q[2 * it] / s.width).coerceIn(0f, 1f), (q[2 * it + 1] / s.height).coerceIn(0f, 1f)) }
}

/** The straightened and cleaned page cut out of [b]. */
internal fun buildPage(b: Bitmap, corners: List<Offset>, look: DocumentScan.Look, maxSide: Int): Bitmap {
    val q = DocumentScan.order(FloatArray(8) { val c = corners[it / 2]; if (it % 2 == 0) c.x * b.width else c.y * b.height })
    val (w, h) = DocumentScan.pageSize(q, maxSide)
    val out = DocumentScan.warp(pixels(b), b.width, b.height, q, w, h)
    DocumentScan.enhance(out, w, h, look)
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}

internal fun lookLabel(l: DocumentScan.Look) = when (l) {
    DocumentScan.Look.ORIGINAL -> R.string.doc_original
    DocumentScan.Look.COLOR -> R.string.doc_color
    DocumentScan.Look.GRAY -> R.string.doc_gray
    DocumentScan.Look.BLACK_WHITE -> R.string.doc_bw
}

/** Document mode of the photo editor: 1) the corners of the sheet (automatic or by hand), 2) the look for printing. */
@Composable
fun DocumentScreen(source: Bitmap, onCancel: () -> Unit, onDone: (Bitmap) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var corners by remember { mutableStateOf(WholePicture) }
    var enhancing by remember { mutableStateOf(false) }          // step 2
    var look by remember { mutableStateOf(DocumentScan.Look.COLOR) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun detect() {
        busy = true
        scope.launch {
            val found = withContext(Dispatchers.Default) { runCatching { autoCorners(source) }.getOrNull() }
            busy = false
            if (found != null) corners = found
            else Toast.makeText(ctx, R.string.doc_not_found, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(source) { detect() }

    val small = remember(source) { scaled(source, 1400) }
    LaunchedEffect(enhancing, look) {
        if (!enhancing) return@LaunchedEffect
        preview = null
        try {
            preview = withContext(Dispatchers.Default) { buildPage(small, corners, look, 1400) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            Toast.makeText(ctx, R.string.doc_failed, Toast.LENGTH_SHORT).show()
            enhancing = false
        }
    }

    fun apply() {
        busy = true
        scope.launch {
            val page = withContext(Dispatchers.Default) {
                try { buildPage(source, corners, look, 3072) } catch (_: Throwable) { null }
            }
            busy = false
            if (page != null) onDone(page) else Toast.makeText(ctx, R.string.doc_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun back() { if (enhancing) enhancing = false else onCancel() }
    BackHandler { back() }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cancel)) }
            Text(stringResource(R.string.tool_document), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { if (enhancing) apply() else enhancing = true },
                enabled = !busy && (!enhancing || preview != null),
                modifier = Modifier.padding(end = 8.dp),
            ) { Text(stringResource(if (enhancing) R.string.doc_apply else R.string.doc_next)) }
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (enhancing) {
                val p = preview
                if (p == null) CircularProgressIndicator()
                else Image(p.asImageBitmap(), null, Modifier.fillMaxSize().padding(12.dp), contentScale = ContentScale.Fit)
            } else {
                CornerPicker(source, corners) { corners = it }
                if (busy) CircularProgressIndicator()
            }
        }

        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (enhancing) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DocumentScan.Look.entries.forEach { l -> FilterChip(look == l, { look = l }, { Text(stringResource(lookLabel(l))) }) }
                }
            } else {
                Text(stringResource(R.string.doc_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ detect() }, enabled = !busy) { Text(stringResource(R.string.doc_auto)) }
                    OutlinedButton({ corners = WholePicture }, enabled = !busy) { Text(stringResource(R.string.doc_full)) }
                }
            }
        }
    }
}

/** The photo with the outline of the sheet: drag a corner, or the middle of a side. A magnifier shows what is under the finger. */
@Composable
internal fun CornerPicker(source: Bitmap, corners: List<Offset>, onChange: (List<Offset>) -> Unit) {
    val image = remember(source) { source.asImageBitmap() }
    val now by rememberUpdatedState(corners)
    val change by rememberUpdatedState(onChange)
    var active by remember { mutableIntStateOf(-1) }             // 0..3 a corner, 4..7 a side
    val accent = MaterialTheme.colorScheme.primary

    // inset from the screen edges, so dragging a corner does not trigger the system back gesture
    Canvas(
        Modifier.fillMaxSize().padding(28.dp).pointerInput(source) {
            detectDragGestures(
                onDragStart = { o ->
                    val f = fitRect(size.width.toFloat(), size.height.toFloat(), source.width, source.height)
                    val pts = now.map { Offset(f.left + it.x * f.width, f.top + it.y * f.height) }
                    val handles = pts + List(4) { (pts[it] + pts[(it + 1) % 4]) / 2f }
                    val nearest = handles.indices.minByOrNull { (handles[it] - o).getDistance() }!!
                    active = if ((handles[nearest] - o).getDistance() < 56.dp.toPx()) nearest else -1
                },
                onDrag = { ch, d ->
                    val a = active
                    if (a >= 0) {
                        ch.consume()
                        val f = fitRect(size.width.toFloat(), size.height.toFloat(), source.width, source.height)
                        val moved = if (a < 4) listOf(a) else listOf(a - 4, (a - 3) % 4)
                        change(now.mapIndexed { i, p ->
                            if (i in moved) Offset((p.x + d.x / f.width).coerceIn(0f, 1f), (p.y + d.y / f.height).coerceIn(0f, 1f)) else p
                        })
                    }
                },
                onDragEnd = { active = -1 },
                onDragCancel = { active = -1 },
            )
        },
    ) {
        val f = fitRect(size.width, size.height, source.width, source.height)
        drawImage(
            image,
            dstOffset = IntOffset(f.left.roundToInt(), f.top.roundToInt()),
            dstSize = IntSize(f.width.roundToInt(), f.height.roundToInt()),
        )
        val pts = corners.map { Offset(f.left + it.x * f.width, f.top + it.y * f.height) }
        val outline = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (i in 1..3) lineTo(pts[i].x, pts[i].y)
            close()
        }
        drawPath(outline, accent.copy(alpha = 0.18f))
        drawPath(outline, accent, style = Stroke(2.dp.toPx()))
        pts.forEach {
            drawCircle(Color.White, 11.dp.toPx(), it)
            drawCircle(accent, 8.dp.toPx(), it)
        }
        for (i in 0..3) drawCircle(Color.White, 5.dp.toPx(), (pts[i] + pts[(i + 1) % 4]) / 2f)

        val a = active
        if (a >= 0) {
            val at = if (a < 4) corners[a] else (corners[a - 4] + corners[(a - 3) % 4]) / 2f
            val r = 56.dp.toPx()
            // in the top corner away from the finger
            val centre = Offset(if (at.x < 0.5f) size.width - r else r, r)
            val zoom = f.width / source.width * 3f
            val lens = Path().apply { addOval(androidx.compose.ui.geometry.Rect(centre, r)) }
            drawCircle(Color.Black, r, centre)
            clipPath(lens) {
                val topLeft = Offset(centre.x - at.x * source.width * zoom, centre.y - at.y * source.height * zoom)
                drawImage(
                    image,
                    dstOffset = IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()),
                    dstSize = IntSize((source.width * zoom).roundToInt(), (source.height * zoom).roundToInt()),
                )
            }
            drawLine(accent, centre - Offset(14.dp.toPx(), 0f), centre + Offset(14.dp.toPx(), 0f), 2.dp.toPx())
            drawLine(accent, centre - Offset(0f, 14.dp.toPx()), centre + Offset(0f, 14.dp.toPx()), 2.dp.toPx())
            drawCircle(Color.White, r, centre, style = Stroke(2.dp.toPx()))
        }
    }
}
