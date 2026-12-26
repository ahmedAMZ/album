package com.album.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import com.album.app.ui.theme.albumDarkScheme
import kotlinx.coroutines.ensureActive
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.core.graphics.drawable.toBitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import com.album.app.R
import com.album.app.data.Media
import com.album.app.util.saveJpeg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class EditTool(val label: Int, val icon: ImageVector) {
    FILTER(R.string.tool_filters, Icons.Outlined.AutoFixHigh),
    ADJUST(R.string.tool_adjust, Icons.Outlined.Tune),
    MAGIC(R.string.tool_magic, Icons.Outlined.AutoFixNormal),
    DRAW(R.string.tool_draw, Icons.Outlined.Brush),
    TEXT(R.string.tool_text, Icons.Outlined.TextFields),
    STICKER(R.string.tool_sticker, Icons.Outlined.EmojiEmotions),
    ERASER(R.string.tool_eraser, EraserIcon),
    CROP(R.string.tool_crop, Icons.Outlined.Crop),
    DOCUMENT(R.string.tool_document, Icons.Outlined.DocumentScanner),
    COLLAGE(R.string.tool_grid, Icons.Outlined.GridView),
}

/** A simple eraser icon (a slanted block on a line). */
private val EraserIcon: ImageVector by lazy {
    ImageVector.Builder("eraser", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(15.2f, 3.3f); lineTo(20.7f, 8.8f); lineTo(11.6f, 17.9f); lineTo(6.1f, 12.4f); close()
        }
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(4.5f, 14.0f); lineTo(10.0f, 19.5f); lineTo(9.0f, 20.5f); lineTo(3.0f, 20.5f); lineTo(3.0f, 15.5f); close()
        }
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(12.0f, 20.0f); lineTo(21.0f, 20.0f); lineTo(21.0f, 21.5f); lineTo(12.0f, 21.5f); close()
        }
    }.build()
}

private class Snapshot(val base: Bitmap, val strokes: List<EditStroke>, val texts: List<EditText>)

private val palette = listOf(
    Color.White, Color.Black, Color(0xFFF44336), Color(0xFFFF9800), Color(0xFFFFEB3B),
    Color(0xFF4CAF50), Color(0xFF2196F3), Color(0xFF9C27B0), Color(0xFFE91E63),
)

private class ExtEditor(val label: String, val icon: ImageBitmap?, val pkg: String, val cls: String)

/** Apps on the phone that can edit this image (ACTION_EDIT), excluding Album itself. */
private fun queryEditors(ctx: Context, m: Media): List<ExtEditor> {
    val pm = ctx.packageManager
    val i = Intent(Intent.ACTION_EDIT).setDataAndType(m.uri, "image/*")
    return try {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(i, 0)
            .filter { it.activityInfo.packageName != ctx.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { r ->
                val icon = try { r.loadIcon(pm).toBitmap(96, 96).asImageBitmap() } catch (_: Throwable) { null }
                ExtEditor(r.loadLabel(pm).toString(), icon, r.activityInfo.packageName, r.activityInfo.name)
            }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun presetLabel(p: FilterPreset) = when (p) {
    FilterPreset.NONE -> R.string.filter_none
    FilterPreset.MONO -> R.string.filter_mono
    FilterPreset.SEPIA -> R.string.filter_sepia
    FilterPreset.VIVID -> R.string.filter_vivid
    FilterPreset.COOL -> R.string.filter_cool
    FilterPreset.WARM -> R.string.filter_warm
    FilterPreset.FADE -> R.string.filter_fade
}

/** Full-screen photo editor: filters, adjustments, drawing, text, crop/rotate/flip. Saves an edited COPY. */
@Composable
fun EditorScreen(media: Media, onClose: () -> Unit, onSaved: () -> Unit) {
    MaterialTheme(colorScheme = albumDarkScheme(), typography = MaterialTheme.typography) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest, contentColor = MaterialTheme.colorScheme.onSurface) {
            EditorContent(media, onClose, onSaved)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorContent(media: Media, onClose: () -> Unit, onSaved: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var base by remember { mutableStateOf<Bitmap?>(null) }
    var strokes by remember { mutableStateOf(emptyList<EditStroke>()) }
    var texts by remember { mutableStateOf(emptyList<EditText>()) }
    var history by remember { mutableStateOf(emptyList<Snapshot>()) }
    var preset by remember { mutableStateOf(FilterPreset.NONE) }
    var adjust by remember { mutableStateOf(Adjustments()) }
    var tool by remember { mutableStateOf(EditTool.FILTER) }
    var eraserMode by remember { mutableStateOf(false) }          // inside the Draw tool: pen or eraser
    val activeTool = if (tool == EditTool.DRAW && eraserMode) EditTool.ERASER else tool

    var penColor by remember { mutableStateOf(Color(0xFFF44336)) }
    var comparing by remember { mutableStateOf(false) }          // a finger held on the picture shows it without effects
    var penSize by remember { mutableFloatStateOf(0.012f) }
    var mosaicMode by remember { mutableStateOf(false) }         // the pen pixelates instead of painting
    var live by remember { mutableStateOf(emptyList<Offset>()) }

    var textColor by remember { mutableStateOf(Color.White) }
    var textSize by remember { mutableFloatStateOf(0.07f) }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var stickerSize by remember { mutableFloatStateOf(0.18f) }

    // two-finger zoom of the preview (the pen, eraser, text and crop keep working with one finger on the zoomed picture)
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }      // the area the picture is shown in
    var eraserSize by remember { mutableFloatStateOf(0.04f) }       // radius as a fraction of the picture width
    var eraserPos by remember { mutableStateOf<Offset?>(null) }     // where the eraser circle is drawn (canvas pixels)
    var dialogFor by remember { mutableStateOf<Long?>(null) }   // -1 = new text, otherwise id being edited
    var dialogText by remember { mutableStateOf("") }

    var cropRatio by remember { mutableStateOf<Float?>(null) }
    var freeCrop by remember { mutableStateOf<FloatArray?>(null) }   // the box of the free crop: l, t, r, b (0..1 of the picture)
    var saving by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    var documentOpen by remember { mutableStateOf(false) }
    var collageOpen by remember { mutableStateOf(false) }
    var magicOpen by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    LaunchedEffect(media.id) {
        try {
            base = loadEditBitmap(ctx, media.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            Toast.makeText(ctx, R.string.load_failed, Toast.LENGTH_SHORT).show()
            onClose()
        }
    }

    val dirty = history.isNotEmpty() || preset != FilterPreset.NONE || !adjust.isDefault
    fun requestClose() { if (dirty && !saving) confirmDiscard = true else onClose() }
    BackHandler { requestClose() }

    fun push() {
        val b = base ?: return
        history = (history + Snapshot(b, strokes, texts)).takeLast(8)
    }
    fun undo() {
        val s = history.lastOrNull() ?: return
        base = s.base; strokes = s.strokes; texts = s.texts
        history = history.dropLast(1)
        selectedId = null; cropRatio = null; freeCrop = null
    }
    fun applyAnnotated(a: Annotated) { strokes = a.strokes; texts = a.texts }

    /** Erases at a point of the picture ([px],[py] in pixels of the fitted picture, [fw] x [fh]). One undo step per gesture. */
    fun eraseAtPx(px: Float, py: Float, fw: Float, fh: Float, pushedOnce: BooleanArray) {
        val (s2, t2) = eraseAt(strokes, texts, px, py, eraserSize * fw, fw, fh)
        if (s2 !== strokes || t2 !== texts) {
            if (!pushedOnce[0]) { push(); pushedOnce[0] = true }
            strokes = s2
            texts = t2
            if (selectedId != null && texts.none { it.id == selectedId }) selectedId = null
        }
    }

    fun save() {
        val b = base ?: return
        saving = true
        val st = strokes; val tx = texts; val m = colorMatrixFor(preset, adjust); val adj = adjust
        scope.launch {
            val ok = withContext(Dispatchers.Default) {
                try {
                    val better = enhance(b, adj)
                    val out = renderEdit(better, m, st, tx)
                    if (better !== b) better.recycle()
                    val name = media.name.substringBeforeLast('.') + "_edited_" + System.currentTimeMillis() + ".jpg"
                    val r = saveJpeg(ctx, out, name, media.dateTaken)
                    out.recycle()
                    r
                } catch (_: Throwable) {
                    false
                }
            }
            saving = false
            Toast.makeText(ctx, if (ok) R.string.saved_copy else R.string.save_failed, Toast.LENGTH_SHORT).show()
            if (ok) onSaved()
        }
    }

    // Document mode takes the whole screen. Drawings and texts are part of the page it works on.
    val current = base
    if (collageOpen && current != null) {
        // the first photo of the grid is this one, with what was drawn and written on it
        val source = remember(current, strokes, texts) {
            if (strokes.isEmpty() && texts.isEmpty()) current
            else renderEdit(current, colorMatrixFor(FilterPreset.NONE, Adjustments()), strokes, texts)
        }
        CollageScreen(
            source = source,
            onCancel = { collageOpen = false },
            onDone = { page ->
                push()
                base = page; strokes = emptyList(); texts = emptyList()
                selectedId = null; cropRatio = null; freeCrop = null; collageOpen = false
            },
        )
        return
    }

    if (magicOpen && current != null) {
        // drawings and texts stay on top as they are, only the photo itself is cleaned
        val shownAt = fitRect(stageSize.width.toFloat(), stageSize.height.toFloat(), current.width, current.height)
        val known = shownAt.width > 0f && shownAt.height > 0f
        MagicEraserScreen(
            source = current,
            startZoom = zoom,
            startPan = if (known) Offset(pan.x / shownAt.width, pan.y / shownAt.height) else Offset.Zero,
            onView = { z, p ->
                zoom = z
                val maxX = (z - 1f) * stageSize.width / 2f
                val maxY = (z - 1f) * stageSize.height / 2f
                pan = Offset((p.x * shownAt.width).coerceIn(-maxX, maxX), (p.y * shownAt.height).coerceIn(-maxY, maxY))
            },
            onCancel = { magicOpen = false },
            onDone = { cleaned -> push(); base = cleaned; magicOpen = false },
        )
        return
    }

    if (documentOpen && current != null) {
        val input = remember {
            if (strokes.isEmpty() && texts.isEmpty()) current
            else renderEdit(current, colorMatrixFor(FilterPreset.NONE, Adjustments()), strokes, texts)
        }
        DocumentScreen(
            source = input,
            onCancel = { documentOpen = false },
            onDone = { page ->
                push()
                base = page; strokes = emptyList(); texts = emptyList()
                selectedId = null; cropRatio = null; freeCrop = null; documentOpen = false
            },
        )
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // ---- top bar ----
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { requestClose() }) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { undo() }, enabled = history.isNotEmpty()) {
                Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.undo))
            }
            Button(onClick = { save() }, enabled = !saving && base != null, modifier = Modifier.padding(end = 8.dp)) {
                if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.save))
            }
        }

        // ---- canvas ----
        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { stageSize = it }
                // Pinch with two fingers to zoom, drag with two fingers to move around. This looks at the touches BEFORE the
                // tools do: while two fingers are down they are used here (and hidden from the tools), one finger still edits.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            if (ev.changes.count { it.pressed } >= 2) {
                                val z = ev.calculateZoom()
                                val d = ev.calculatePan()
                                val c = ev.calculateCentroid()
                                if (z != 1f || d != Offset.Zero) {
                                    val (nz, np) = pinchView(zoom, pan, z, d, c, size.width.toFloat(), size.height.toFloat())
                                    zoom = nz
                                    pan = np          // the point between the fingers stays put
                                }
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val bmp = base
            if (bmp == null) {
                CircularProgressIndicator()
            } else {
                // the pixel effects are previewed on a smaller copy, worked out off the main thread
                // Brightness, contrast, colours, warmth... are drawn through a colour filter and follow the slider instantly.
                // The pixel effects (skin, HDR, shadows, highlights, sharpness, vignette) have to be calculated; that used to
                // restart on every slider step and never finished until the finger was lifted. Now a small copy is done at
                // once (so the picture follows the slider live) and the sharper preview replaces it when the slider rests.
                fun scaledTo(side: Int): Bitmap {
                    val k = minOf(1f, side.toFloat() / maxOf(bmp.width, bmp.height))
                    return if (k >= 1f) bmp else Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
                }
                val lowSrc = remember(bmp) { lazy { scaledTo(360) } }
                val highSrc = remember(bmp) { lazy { scaledTo(1280) } }
                val shown by produceState(bmp, bmp, adjust.skin, adjust.hdr, adjust.shadows, adjust.highlights, adjust.sharpness, adjust.vignette) {
                    val wanted = adjust
                    if (!wanted.needsPixels) {
                        value = bmp
                    } else {
                        value = withContext(Dispatchers.Default) { enhance(lowSrc.value, wanted) { ensureActive() } }
                        kotlinx.coroutines.delay(160)          // cancelled (and restarted) while the slider keeps moving
                        value = withContext(Dispatchers.Default) { enhance(highSrc.value, wanted) { ensureActive() } }
                    }
                }
                val image = remember(shown) { shown.asImageBitmap() }
                val original = remember(bmp) { bmp.asImageBitmap() }
                val matrix = remember(preset, adjust) { colorMatrixFor(preset, adjust) }
                val filter = remember(matrix) { ColorFilter.colorMatrix(ColorMatrix(matrix)) }
                val crop = freeCrop ?: cropRatio?.let { cropFor(bmp.width, bmp.height, it) }

                val pixels = remember(shown) { lazy { pixelate(shown) } }   // made only once the mosaic pen is used

                Canvas(
                    Modifier.fillMaxSize()
                        .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }
                        // room for the crop handles, away from the system back gesture at the screen edges
                        .padding(if (tool == EditTool.CROP) 20.dp else 0.dp)
                        .pointerInput(activeTool, bmp) {
                            fun norm(o: Offset): Offset {
                                val f = fitRect(size.width.toFloat(), size.height.toFloat(), bmp.width, bmp.height)
                                return Offset(((o.x - f.left) / f.width).coerceIn(0f, 1f), ((o.y - f.top) / f.height).coerceIn(0f, 1f))
                            }
                            fun hitText(o: Offset): Long? {
                                val f = fitRect(size.width.toFloat(), size.height.toFloat(), bmp.width, bmp.height)
                                val px = o.x - f.left
                                val py = o.y - f.top
                                return texts.asReversed().firstOrNull { t ->
                                    textRect(t, f.width, f.height).hits(px, py, 28f)
                                }?.id
                            }
                            when (activeTool) {
                                EditTool.DRAW -> detectTapGestures(onTap = { o ->
                                    push()
                                    strokes = strokes + EditStroke(penColor.toArgb(), penSize, listOf(norm(o)), mosaicMode)
                                })
                                EditTool.ERASER -> detectTapGestures(onTap = { o ->
                                    val f = fitRect(size.width.toFloat(), size.height.toFloat(), bmp.width, bmp.height)
                                    eraseAtPx(o.x - f.left, o.y - f.top, f.width, f.height, BooleanArray(1))
                                })
                                EditTool.TEXT, EditTool.STICKER -> detectTapGestures(onTap = { o ->
                                    selectedId = hitText(o)
                                    selectedId?.let { id -> texts.firstOrNull { it.id == id }?.let { textColor = Color(it.color); textSize = it.size } }
                                })
                                EditTool.FILTER, EditTool.ADJUST -> detectTapGestures(onPress = {
                                    comparing = true
                                    try { tryAwaitRelease() } finally { comparing = false }
                                })
                                else -> {}
                            }
                        }
                        .pointerInput(activeTool, bmp) {
                            val f0 = { fitRect(size.width.toFloat(), size.height.toFloat(), bmp.width, bmp.height) }
                            fun norm(o: Offset): Offset {
                                val f = f0()
                                return Offset(((o.x - f.left) / f.width).coerceIn(0f, 1f), ((o.y - f.top) / f.height).coerceIn(0f, 1f))
                            }
                            fun commit() {
                                if (live.size > 1) {
                                    push()
                                    strokes = strokes + EditStroke(penColor.toArgb(), penSize, live, mosaicMode)
                                }
                                live = emptyList()
                            }
                            when (activeTool) {
                                EditTool.DRAW -> detectDragGestures(
                                    onDragStart = { live = listOf(norm(it)) },
                                    onDrag = { ch, _ -> ch.consume(); live = live + norm(ch.position) },
                                    onDragEnd = { commit() },
                                    onDragCancel = { commit() },
                                )
                                EditTool.ERASER -> {
                                    var prev = Offset.Zero
                                    var pushed = BooleanArray(1)
                                    detectDragGestures(
                                        onDragStart = { o ->
                                            val f = f0()
                                            pushed = BooleanArray(1)
                                            prev = o
                                            eraserPos = o
                                            eraseAtPx(o.x - f.left, o.y - f.top, f.width, f.height, pushed)
                                        },
                                        onDrag = { ch, _ ->
                                            ch.consume()
                                            val f = f0()
                                            val cur = ch.position
                                            // walk from the last position to this one so a fast swipe leaves no gaps
                                            val r = eraserSize * f.width
                                            val dist = (cur - prev).getDistance()
                                            val steps = kotlin.math.ceil(dist / (r * 0.5f).coerceAtLeast(1f)).toInt().coerceAtLeast(1)
                                            for (i in 1..steps) {
                                                val t = i / steps.toFloat()
                                                val q = Offset(prev.x + (cur.x - prev.x) * t, prev.y + (cur.y - prev.y) * t)
                                                eraseAtPx(q.x - f.left, q.y - f.top, f.width, f.height, pushed)
                                            }
                                            prev = cur
                                            eraserPos = cur
                                        },
                                        onDragEnd = { eraserPos = null },
                                        onDragCancel = { eraserPos = null },
                                    )
                                }
                                EditTool.TEXT, EditTool.STICKER -> detectDragGestures(
                                    onDragStart = { o ->
                                        val f = f0()
                                        val px = o.x - f.left
                                        val py = o.y - f.top
                                        val hit = texts.asReversed().firstOrNull { t ->
                                            textRect(t, f.width, f.height).hits(px, py, 28f)
                                        }?.id
                                        if (hit != null) { selectedId = hit; push() }
                                    },
                                    onDrag = { ch, d ->
                                        val id = selectedId
                                        if (id != null) {
                                            ch.consume()
                                            val f = f0()
                                            texts = texts.map { if (it.id == id) it.copy(x = it.x + d.x / f.width, y = it.y + d.y / f.height) else it }
                                        }
                                    },
                                )
                                EditTool.CROP -> {
                                    var grip = 0
                                    detectDragGestures(
                                        onDragStart = { o ->
                                            val box = freeCrop
                                            val f = f0()
                                            grip = if (box == null) 0 else cropGrip(
                                                box, o.x - f.left, o.y - f.top, f.width, f.height, 32.dp.toPx(),
                                            )
                                        },
                                        onDrag = { ch, d ->
                                            val box = freeCrop
                                            if (box != null && grip != 0) {
                                                ch.consume()
                                                val f = f0()
                                                freeCrop = dragCrop(box, grip, d.x / f.width, d.y / f.height, 48.dp.toPx() / f.width, 48.dp.toPx() / f.height)
                                            }
                                        },
                                    )
                                }
                                else -> {}
                            }
                        },
                ) {
                    val fit = fitRect(size.width, size.height, bmp.width, bmp.height)
                    drawImage(
                        image = if (comparing) original else image,
                        dstOffset = IntOffset(fit.left.roundToInt(), fit.top.roundToInt()),
                        dstSize = IntSize(fit.width.roundToInt(), fit.height.roundToInt()),
                        colorFilter = if (comparing) null else filter,
                    )
                    val colorMatrix = colorMatrixFor(preset, adjust)
                    if (!comparing) drawIntoCanvas { cv ->
                        val nc = cv.nativeCanvas
                        nc.save()
                        nc.translate(fit.left, fit.top)
                        nc.clipRect(0f, 0f, fit.width, fit.height)
                        val all = if (live.isEmpty()) strokes else strokes + EditStroke(penColor.toArgb(), penSize, live, mosaicMode)
                        drawAnnotations(nc, fit.width, fit.height, all, texts, if (tool == EditTool.TEXT || tool == EditTool.STICKER) selectedId else null,
                            if (all.any { it.mosaic }) pixels.value else null, colorMatrix)
                        nc.restore()
                    }
                    if (activeTool == EditTool.ERASER) {
                        eraserPos?.let { c ->
                            val r = eraserSize * fit.width
                            drawCircle(Color.Black.copy(alpha = 0.3f), r, c)
                            drawCircle(Color.White, r, c, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                        }
                    }
                    if (tool == EditTool.CROP && crop != null) {
                        val l = fit.left + crop[0] * fit.width
                        val t = fit.top + crop[1] * fit.height
                        val r = fit.left + crop[2] * fit.width
                        val b = fit.top + crop[3] * fit.height
                        val dim = Color.Black.copy(alpha = 0.6f)
                        drawRect(dim, Offset(fit.left, fit.top), Size(fit.width, t - fit.top))
                        drawRect(dim, Offset(fit.left, b), Size(fit.width, fit.bottom - b))
                        drawRect(dim, Offset(fit.left, t), Size(l - fit.left, b - t))
                        drawRect(dim, Offset(r, t), Size(fit.right - r, b - t))
                        drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(width = 3f))
                        if (freeCrop != null) {
                            // thirds grid, corner brackets and a bar in the middle of every side: the places to drag
                            val thin = Color.White.copy(alpha = 0.45f)
                            for (i in 1..2) {
                                val x = l + (r - l) * i / 3f
                                val y = t + (b - t) * i / 3f
                                drawLine(thin, Offset(x, t), Offset(x, b), 1.dp.toPx())
                                drawLine(thin, Offset(l, y), Offset(r, y), 1.dp.toPx())
                            }
                            val len = minOf(22.dp.toPx(), (r - l) / 3f, (b - t) / 3f)
                            val thick = 5.dp.toPx()
                            for ((x, dx) in listOf(l to len, r to -len)) for ((y, dy) in listOf(t to len, b to -len)) {
                                drawLine(Color.White, Offset(x, y), Offset(x + dx, y), thick, StrokeCap.Round)
                                drawLine(Color.White, Offset(x, y), Offset(x, y + dy), thick, StrokeCap.Round)
                            }
                            val cx = (l + r) / 2f
                            val cy = (t + b) / 2f
                            for (y in listOf(t, b)) drawLine(Color.White, Offset(cx - len / 2, y), Offset(cx + len / 2, y), thick, StrokeCap.Round)
                            for (x in listOf(l, r)) drawLine(Color.White, Offset(x, cy - len / 2), Offset(x, cy + len / 2), thick, StrokeCap.Round)
                        }
                    }
                }
            }
            // while zoomed: the zoom level, tap to go back to the whole picture
            if (zoom > 1.02f) {
                Surface(
                    onClick = { zoom = 1f; pan = Offset.Zero },
                    shape = androidx.compose.foundation.shape.CircleShape,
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

        // ---- tool options + tool tabs ----
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 120.dp).padding(horizontal = 16.dp, vertical = 10.dp)) {
                when (tool) {
                    EditTool.FILTER -> {
                        // Every filter is previewed on the CURRENT photo.
                        val src = base
                        val thumb = remember(src) {
                            src?.let {
                                val k = 180f / maxOf(it.width, it.height)
                                Bitmap.createScaledBitmap(
                                    it, (it.width * k).roundToInt().coerceAtLeast(1), (it.height * k).roundToInt().coerceAtLeast(1), true,
                                ).asImageBitmap()
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            FilterPreset.entries.forEach { p ->
                                val sel = preset == p
                                val shape = RoundedCornerShape(12.dp)
                                Column(Modifier.clickable { preset = p }, horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(
                                        Modifier.size(76.dp).clip(shape)
                                            .then(if (sel) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
                                    ) {
                                        if (thumb != null) {
                                            Image(
                                                thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                                                colorFilter = ColorFilter.colorMatrix(ColorMatrix(colorMatrixFor(p, Adjustments()))),
                                            )
                                        }
                                    }
                                    Text(
                                        stringResource(presetLabel(p)), Modifier.padding(top = 4.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                                    )
                                }
                            }
                        }
                    }
                    EditTool.ADJUST -> Column {
                        AdjustPanel(adjust) { adjust = it }
                    }
                    EditTool.DRAW -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // pen and eraser side by side: tap the eraser to rub out drawings and texts, the pen to draw again
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilledIconToggleButton(checked = !eraserMode && !mosaicMode, onCheckedChange = { eraserMode = false; mosaicMode = false }) {
                                Icon(EditTool.DRAW.icon, stringResource(R.string.tool_draw))
                            }
                            FilledIconToggleButton(checked = !eraserMode && mosaicMode, onCheckedChange = { eraserMode = false; mosaicMode = true }) {
                                Icon(Icons.Outlined.GridOn, stringResource(R.string.tool_mosaic))
                            }
                            FilledIconToggleButton(checked = eraserMode, onCheckedChange = { eraserMode = true }) {
                                Icon(EraserIcon, stringResource(R.string.tool_eraser))
                            }
                            if (eraserMode) {
                                Text(
                                    stringResource(R.string.eraser_hint), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        if (eraserMode) {
                            LabeledSlider(R.string.eraser_size, eraserSize, 0.015f..0.12f) { eraserSize = it }
                        } else {
                            if (!mosaicMode) ColorRow(penColor) { penColor = it }
                            LabeledSlider(R.string.brush_size, penSize, 0.004f..0.04f) { penSize = it }
                        }
                    }
                    EditTool.TEXT -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalButton({ dialogText = ""; dialogFor = -1L }) {
                                Icon(Icons.Outlined.TextFields, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.add_text))
                            }
                            val sel = texts.firstOrNull { it.id == selectedId }
                            if (sel != null) {
                                OutlinedButton({ dialogText = sel.text; dialogFor = sel.id }) { Text(stringResource(R.string.edit_text)) }
                                IconButton({
                                    push(); texts = texts.filter { it.id != sel.id }; selectedId = null
                                }) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete_text)) }
                            }
                        }
                        ColorRow(textColor) { c ->
                            textColor = c
                            selectedId?.let { id -> texts = texts.map { if (it.id == id) it.copy(color = c.toArgb()) else it } }
                        }
                        LabeledSlider(R.string.text_size, textSize, 0.02f..0.2f) { v ->
                            textSize = v
                            selectedId?.let { id -> texts = texts.map { if (it.id == id) it.copy(size = v) else it } }
                        }
                    }
                    EditTool.STICKER -> {
                        val chosen = texts.firstOrNull { it.id == selectedId && it.sticker }
                        StickerPanel(
                            chosen, chosen?.size ?: stickerSize,
                            onAdd = { emoji ->
                                push()
                                // a little aside each time, so that a new one does not hide the one before
                                val shift = (texts.count { it.sticker } % 5) * 0.06f
                                val item = EditText(System.nanoTime(), emoji, 0.4f + shift, 0.4f + shift, stickerSize, 0xFFFFFFFF.toInt(), sticker = true)
                                texts = texts + item
                                selectedId = item.id
                            },
                            onSize = { v ->
                                stickerSize = v
                                chosen?.let { c -> texts = texts.map { if (it.id == c.id) it.copy(size = v) else it } }
                            },
                            onDelete = { chosen?.let { c -> push(); texts = texts.filter { it.id != c.id }; selectedId = null } },
                        )
                    }
                    EditTool.ERASER -> {}     // lives inside the Draw tool
                    EditTool.DOCUMENT, EditTool.COLLAGE, EditTool.MAGIC -> {}   // open their own screens
                    EditTool.CROP -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val bmp = base
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val ratios = listOf(
                                R.string.crop_original to null, R.string.crop_1_1 to 1f, R.string.crop_4_3 to 4f / 3f,
                                R.string.crop_3_4 to 3f / 4f, R.string.crop_16_9 to 16f / 9f, R.string.crop_9_16 to 9f / 16f,
                            )
                            ratios.forEachIndexed { i, (label, r) ->
                                FilterChip(freeCrop == null && cropRatio == r, { cropRatio = r; freeCrop = null }, { Text(stringResource(label)) })
                                if (i == 0) {                  // "Free" sits right after "Original"
                                    FilterChip(
                                        freeCrop != null,
                                        { cropRatio = null; if (freeCrop == null) freeCrop = floatArrayOf(0.08f, 0.08f, 0.92f, 0.92f) },
                                        { Text(stringResource(R.string.crop_free)) },
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton({
                                if (bmp != null) {
                                    push(); applyAnnotated(Annotated(strokes, texts).rotated(false, bmp.width, bmp.height))
                                    base = rotateBitmap(bmp, false); cropRatio = null; freeCrop = null
                                }
                            }) { Icon(Icons.Outlined.RotateLeft, stringResource(R.string.rotate_left)) }
                            IconButton({
                                if (bmp != null) {
                                    push(); applyAnnotated(Annotated(strokes, texts).rotated(true, bmp.width, bmp.height))
                                    base = rotateBitmap(bmp, true); cropRatio = null; freeCrop = null
                                }
                            }) { Icon(Icons.Outlined.RotateRight, stringResource(R.string.rotate_right)) }
                            IconButton({
                                if (bmp != null) {
                                    push(); applyAnnotated(Annotated(strokes, texts).flipped())
                                    base = flipBitmap(bmp)
                                }
                            }) { Icon(Icons.Outlined.Flip, stringResource(R.string.flip_h)) }
                            Spacer(Modifier.weight(1f))
                            Button(
                                onClick = {
                                    val c = freeCrop ?: cropRatio?.let { r -> bmp?.let { cropFor(it.width, it.height, r) } }
                                    if (bmp != null && c != null) {
                                        push(); applyAnnotated(Annotated(strokes, texts).cropped(c))
                                        base = cropBitmap(bmp, c); cropRatio = null; freeCrop = null
                                    }
                                },
                                enabled = cropRatio != null || freeCrop != null,
                            ) { Text(stringResource(R.string.crop_apply)) }
                        }
                    }
                }
            }
            val editors = remember(media.id) { queryEditors(ctx, media) }
            RequestTip("hold_reset")
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp, start = 6.dp, end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                EditTool.entries.filter { it != EditTool.ERASER }.forEach { t ->
                    val sel = t == tool
                    fun resetTool() {
                        val done = when (t) {
                            EditTool.FILTER -> (preset != FilterPreset.NONE).also { preset = FilterPreset.NONE }
                            EditTool.ADJUST -> (!adjust.isDefault).also { adjust = Adjustments() }
                            EditTool.DRAW -> strokes.isNotEmpty().also { if (it) { push(); strokes = emptyList() } }
                            EditTool.TEXT -> texts.any { !it.sticker }.also { if (it) { push(); texts = texts.filter { t -> t.sticker }; selectedId = null } }
                            EditTool.STICKER -> texts.any { it.sticker }.also { if (it) { push(); texts = texts.filterNot { t -> t.sticker }; selectedId = null } }
                            EditTool.CROP -> (cropRatio != null || freeCrop != null).also { cropRatio = null; freeCrop = null }
                            else -> false
                        }
                        if (done) Toast.makeText(ctx, R.string.hold_reset_done, Toast.LENGTH_SHORT).show()
                    }
                    Column(
                        Modifier.combinedClickable(onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            resetTool()
                        }) {
                            if (t == EditTool.DOCUMENT) { if (base != null) documentOpen = true }
                            else if (t == EditTool.COLLAGE) { if (base != null) collageOpen = true }
                            else if (t == EditTool.MAGIC) { if (base != null) magicOpen = true }
                            else { tool = t; if (t != EditTool.CROP) { cropRatio = null; freeCrop = null } }
                        }.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(t.icon, null, tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
                        Text(
                            stringResource(t.label), style = MaterialTheme.typography.labelSmall,
                            color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                        )
                    }
                }
                // Other photo-editing apps installed on the phone, right next to the built-in tools.
                if (editors.isNotEmpty()) {
                    Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(36.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    editors.forEach { e ->
                        Column(
                            Modifier.clickable {
                                val i = Intent(Intent.ACTION_EDIT).setDataAndType(media.uri, "image/*")
                                    .setClassName(e.pkg, e.cls)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                try { ctx.startActivity(i) } catch (_: Exception) {
                                    Toast.makeText(ctx, R.string.no_editor, Toast.LENGTH_SHORT).show()
                                }
                            }.padding(horizontal = 10.dp, vertical = 6.dp).widthIn(max = 72.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (e.icon != null) Image(e.icon, e.label, Modifier.size(28.dp))
                            else Icon(Icons.Outlined.Edit, null)
                            Text(e.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
                        }
                    }
                }
            }
        }
    }

    val d = dialogFor
    if (d != null) {
        AlertDialog(
            onDismissRequest = { dialogFor = null },
            title = { Text(stringResource(if (d == -1L) R.string.add_text else R.string.edit_text)) },
            text = {
                OutlinedTextField(
                    value = dialogText, onValueChange = { dialogText = it },
                    placeholder = { Text(stringResource(R.string.text_hint)) }, minLines = 1, maxLines = 4,
                )
            },
            confirmButton = {
                TextButton({
                    val txt = dialogText.trim()
                    if (txt.isNotEmpty()) {
                        push()
                        if (d == -1L) {
                            val item = EditText(System.nanoTime(), txt, 0.5f, 0.5f, textSize, textColor.toArgb())
                            texts = texts + item
                            selectedId = item.id
                        } else {
                            texts = texts.map { if (it.id == d) it.copy(text = txt) else it }
                        }
                    }
                    dialogFor = null
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton({ dialogFor = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.discard_title)) },
            confirmButton = { TextButton({ confirmDiscard = false; onClose() }) { Text(stringResource(R.string.discard)) } },
            dismissButton = { TextButton({ confirmDiscard = false }) { Text(stringResource(R.string.keep_editing)) } },
        )
    }
}

@Composable
internal fun LabeledSlider(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.width(92.dp), style = MaterialTheme.typography.labelLarge)
        SizeSlider(value, onChange, range, Modifier.weight(1f))   // used only for sizes
    }
}

@Composable
internal fun ColorRow(selected: Color, onPick: (Color) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        palette.forEach { c ->
            Box(
                Modifier.size(32.dp).background(c, CircleShape)
                    .border(if (c == selected) 3.dp else 1.dp, if (c == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}
