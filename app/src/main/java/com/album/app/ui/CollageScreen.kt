package com.album.app.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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

private class Shot(val bitmap: Bitmap, val frame: CellFrame = CellFrame())

/** The part of [cell] that is left after its edges were trimmed. */
private fun window(cell: RectF, f: CellFrame) = RectF(
    cell.left + f.left * cell.width(), cell.top + f.top * cell.height(),
    cell.left + f.right * cell.width(), cell.top + f.bottom * cell.height(),
)

/** Draws the photos into their cells on white; a cell without a photo is grey with a plus. */
private fun drawCollage(c: AndroidCanvas, w: Float, h: Float, photos: List<Shot>, cells: List<RectF>, gap: Float, border: Float) {
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    c.drawRect(0f, 0f, w, h, Paint().apply { color = android.graphics.Color.WHITE })
    cells.forEachIndexed { i, cell ->
        val dst = place(cell, w, h, gap, border)
        val shot = photos.getOrNull(i)
        if (shot == null) {
            c.drawRect(dst, Paint().apply { color = 0xFFBDBDBD.toInt() })
            val arm = minOf(dst.width(), dst.height()) * 0.12f
            val line = Paint().apply { color = android.graphics.Color.WHITE; strokeWidth = arm / 4 }
            c.drawLine(dst.centerX() - arm, dst.centerY(), dst.centerX() + arm, dst.centerY(), line)
            c.drawLine(dst.centerX(), dst.centerY() - arm, dst.centerX(), dst.centerY() + arm, line)
        } else {
            val b = shot.bitmap
            val v = cellView(shot.frame, b.width, b.height, dst.width(), dst.height())
            val m = Matrix().apply {
                postTranslate(-v.x, -v.y)
                postScale(v.scale, v.scale)
                postTranslate(dst.left, dst.top)
            }
            c.save()
            c.clipRect(window(dst, shot.frame))
            c.drawBitmap(b, m, paint)
            c.restore()
        }
    }
}

/** The eight handles of a frame: which edges each one moves, and where it is. */
private fun handles(r: RectF): List<Pair<Int, Offset>> = listOf(
    (GRIP_LEFT or GRIP_TOP) to Offset(r.left, r.top),
    GRIP_TOP to Offset(r.centerX(), r.top),
    (GRIP_RIGHT or GRIP_TOP) to Offset(r.right, r.top),
    GRIP_RIGHT to Offset(r.right, r.centerY()),
    (GRIP_RIGHT or GRIP_BOTTOM) to Offset(r.right, r.bottom),
    GRIP_BOTTOM to Offset(r.centerX(), r.bottom),
    (GRIP_LEFT or GRIP_BOTTOM) to Offset(r.left, r.bottom),
    GRIP_LEFT to Offset(r.left, r.centerY()),
)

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
    var photos by remember { mutableStateOf(listOf(Shot(source))) }
    var layout by remember { mutableIntStateOf(0) }
    var shape by remember { mutableIntStateOf(0) }
    var gap by remember { mutableFloatStateOf(0.015f) }
    var border by remember { mutableFloatStateOf(0.015f) }
    var picked by remember { mutableStateOf<Int?>(null) }        // the photo with the control frame
    var swapping by remember { mutableStateOf(false) }           // the next tapped photo changes places with it
    var loading by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PHOTOS)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        loading = true
        scope.launch {
            val added = uris.take(MAX_PHOTOS - photos.size).mapNotNull {
                try { Shot(loadEditBitmap(ctx, it, 1600)) } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
            }
            if (added.size < minOf(uris.size, MAX_PHOTOS - photos.size)) Toast.makeText(ctx, R.string.load_failed, Toast.LENGTH_SHORT).show()
            photos = (photos + added).take(MAX_PHOTOS)
            picked = null; swapping = false; loading = false
        }
    }
    fun pick() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    BackHandler { if (picked != null) { picked = null; swapping = false } else onCancel() }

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
                val accent = MaterialTheme.colorScheme.primary
                Canvas(
                    // tap selects a photo; then: handles trim its edges, one finger moves it, two fingers zoom it
                    Modifier.fillMaxSize().pointerInput(cells, ratio, gap, border) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val w = minOf(size.width.toFloat(), size.height * ratio)
                            val h = w / ratio
                            val origin = Offset((size.width - w) / 2f, (size.height - h) / 2f)

                            fun cellAt(o: Offset): Int {
                                val p = o - origin
                                return cells.indexOfFirst { it.contains(p.x / w, p.y / h) }
                            }
                            /** The handle of the selected photo under [o], as GRIP_ flags; 0 when none. */
                            fun gripAt(o: Offset): Int {
                                val i = picked ?: return 0
                                val shot = photos.getOrNull(i) ?: return 0
                                if (i >= cells.size) return 0
                                val r = window(place(cells[i], w, h, gap, border), shot.frame)
                                val p = o - origin
                                val reach = 24.dp.toPx()
                                return handles(r).filter { (p - it.second).getDistance() < reach }
                                    .minByOrNull { (p - it.second).getDistance() }?.first ?: 0
                            }
                            fun change(i: Int, edit: (Shot, RectF) -> CellFrame) {
                                val shot = photos.getOrNull(i) ?: return
                                val dst = place(cells[i], w, h, gap, border)
                                photos = photos.toMutableList().also { it[i] = Shot(shot.bitmap, edit(shot, dst)) }
                            }

                            val grip = gripAt(down.position)
                            val start = cellAt(down.position)
                            var last = down.position
                            var dragging = false
                            var pinched = false
                            do {
                                val ev = awaitPointerEvent()
                                if (ev.changes.count { it.pressed } >= 2) {
                                    pinched = true
                                    val i = picked ?: start.takeIf { it >= 0 && it < photos.size }
                                    if (i != null && i < cells.size) {
                                        picked = i
                                        val c = ev.calculateCentroid()
                                        val z = ev.calculateZoom()
                                        val d = ev.calculatePan()
                                        if (c.isSpecified) change(i) { shot, dst ->
                                            moveInCell(
                                                shot.frame, shot.bitmap.width, shot.bitmap.height, dst.width(), dst.height(),
                                                z, c.x - d.x - origin.x - dst.left, c.y - d.y - origin.y - dst.top, d.x, d.y,
                                            )
                                        }
                                    }
                                    ev.changes.forEach { it.consume() }
                                } else if (!pinched) {
                                    val c = ev.changes.firstOrNull { it.id == down.id && it.pressed } ?: continue
                                    if (!dragging && (c.position - down.position).getDistance() > viewConfiguration.touchSlop) dragging = true
                                    if (dragging) {
                                        val d = c.position - last
                                        last = c.position
                                        val i = picked
                                        if (i != null && i < cells.size) {
                                            if (grip != 0) change(i) { shot, dst -> trimCell(shot.frame, grip, d.x / dst.width(), d.y / dst.height()) }
                                            else if (start == i) change(i) { shot, dst ->
                                                moveInCell(
                                                    shot.frame, shot.bitmap.width, shot.bitmap.height, dst.width(), dst.height(),
                                                    1f, 0f, 0f, d.x, d.y,
                                                )
                                            }
                                        }
                                        c.consume()
                                    }
                                }
                            } while (ev.changes.any { it.pressed })

                            if (dragging || pinched || grip != 0) return@awaitEachGesture
                            // a plain tap
                            val j = picked
                            when {
                                start < 0 -> { picked = null; swapping = false }
                                start >= photos.size -> if (!loading) pick()
                                swapping && j != null && j != start -> {
                                    photos = photos.toMutableList().also { val t = it[start]; it[start] = it[j]; it[j] = t }
                                    picked = start; swapping = false
                                }
                                else -> { picked = if (j == start) null else start; swapping = false }
                            }
                        }
                    },
                ) {
                    val w = minOf(size.width, size.height * ratio)
                    val h = w / ratio
                    val left = (size.width - w) / 2f
                    val top = (size.height - h) / 2f
                    drawIntoCanvas { cv ->
                        val nc = cv.nativeCanvas
                        nc.save()
                        nc.translate(left, top)
                        drawCollage(nc, w, h, photos, cells, gap, border)
                        nc.restore()
                    }
                    // the control frame: drawn on the screen only, never saved into the picture
                    val i = picked
                    val shot = i?.let { photos.getOrNull(it) }
                    if (i != null && shot != null && i < cells.size) {
                        val r = window(place(cells[i], w, h, gap, border), shot.frame)
                        val at = Offset(left + r.left, top + r.top)
                        val area = Size(r.width(), r.height())
                        drawRect(Color.White, at, area, style = Stroke(4.dp.toPx()))
                        drawRect(accent, at, area, style = Stroke(2.dp.toPx()))
                        handles(r).forEach { (_, p) ->
                            val centre = Offset(left + p.x, top + p.y)
                            drawCircle(Color.White, 8.dp.toPx(), centre)
                            drawCircle(accent, 6.dp.toPx(), centre)
                        }
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val selected = picked?.takeIf { it < photos.size && it < cells.size }
            Text(
                stringResource(
                    when {
                        swapping && selected != null -> R.string.collage_swap_second
                        selected != null -> R.string.collage_edit_hint
                        photos.size < cells.size -> R.string.collage_hint
                        else -> R.string.collage_swap
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (selected != null) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(swapping, { swapping = !swapping }, { Text(stringResource(R.string.collage_swap_action)) })
                    AssistChip(
                        { photos = photos.toMutableList().also { it[selected] = Shot(it[selected].bitmap) } },
                        { Text(stringResource(R.string.collage_reset)) },
                    )
                    AssistChip(
                        { photos = photos.filterIndexed { n, _ -> n != selected }; picked = null; swapping = false },
                        { Text(stringResource(R.string.collage_remove)) },
                        enabled = photos.size > 1,
                    )
                    AssistChip({ picked = null; swapping = false }, { Text(stringResource(R.string.ok)) })
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Templates.forEachIndexed { i, t -> TemplateIcon(t, layout == i) { layout = i; picked = null; swapping = false } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Shapes.forEachIndexed { i, s -> FilterChip(shape == i, { shape = i }, { Text(s.first) }) }
            }
            listOf(Triple(R.string.collage_gap, gap) { v: Float -> gap = v }, Triple(R.string.collage_border, border) { v: Float -> border = v })
                .forEach { (label, value, set) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${stringResource(label)} ${(value * 1000).toInt()}", Modifier.width(120.dp), style = MaterialTheme.typography.labelLarge)
                        SizeSlider(value, set, 0f..0.06f, Modifier.weight(1f))
                    }
                }
        }
    }
}
