package com.album.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Job
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.album.app.data.Media
import com.album.app.util.ThumbKey
import com.album.app.util.formatDuration
import kotlinx.coroutines.launch

private class PinchJobs { var settle: Job? = null; var fade: Job? = null }

const val MIN_COLS = 2
const val MAX_COLS = 8

/** Big centred page title shown at the top of every screen; it scrolls away with the content. */
@Composable
fun LargeTitle(title: String, subtitle: String?, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().height(200.dp).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                subtitle, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun Thumb(m: Media, px: Int, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop) {
    val ctx = LocalContext.current
    val req = remember(m.uri, px) { ImageRequest.Builder(ctx).data(ThumbKey(m.uri, px)).size(px).build() }
    AsyncImage(model = req, contentDescription = null, modifier = modifier, contentScale = scale)
}

private fun Modifier.pinchToZoom(onStart: (Offset) -> Unit, onZoom: (Float) -> Unit, onEnd: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                if (!pinching) {
                    pinching = true
                    onStart(event.calculateCentroid(useCurrent = true))
                }
                val z = event.calculateZoom()
                if (z != 1f) onZoom(z)
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (pinching) onEnd()
    }
}

/**
 * Long-press a thumbnail and, without lifting the finger, drag across others to select a whole range
 * (drag back to shrink it; drag near the top/bottom edge to auto-scroll). If the first item was already
 * selected the drag de-selects instead.
 */
private fun Modifier.dragSelect(
    state: LazyGridState,
    scope: CoroutineScope,
    items: () -> List<Media>,
    selected: () -> Set<Long>,
    onSetSelection: (Set<Long>) -> Unit,
    onHaptic: () -> Unit,
): Modifier = pointerInput(state) {
    val edge = 90.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val slop = viewConfiguration.touchSlop
        val isLong = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val ev = awaitPointerEvent()
                val c = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                if (ev.changes.size > 1 || c.isConsumed || !c.pressed ||
                    (c.position - down.position).getDistance() > slop
                ) return@withTimeoutOrNull false
            }
            true
        }
        if (isLong != null) return@awaitEachGesture   // released / moved before the long press -> normal tap or scroll

        val flat = items()
        val index = HashMap<Long, Int>(flat.size).also { m -> flat.forEachIndexed { i, x -> m[x.id] = i } }
        fun hit(pos: Offset): Int? {
            val info = state.layoutInfo.visibleItemsInfo.firstOrNull {
                pos.x >= it.offset.x && pos.x < it.offset.x + it.size.width &&
                    pos.y >= it.offset.y && pos.y < it.offset.y + it.size.height
            } ?: return null
            val key = info.key as? String ?: return null
            if (!key.startsWith("m-")) return null
            return index[key.substring(2).toLongOrNull() ?: return null]
        }

        val anchor = hit(down.position) ?: return@awaitEachGesture
        val base = selected()
        val selectMode = flat[anchor].id !in base
        fun applyRange(j: Int) {
            val range = HashSet<Long>()
            for (k in minOf(anchor, j)..maxOf(anchor, j)) range += flat[k].id
            onSetSelection(if (selectMode) base + range else base - range)
        }
        applyRange(anchor)
        onHaptic()

        var last = down.position
        val job = scope.launch {
            while (isActive) {
                val h = size.height.toFloat()
                val speed = when {
                    last.y < edge -> -(edge - last.y) / edge * 28f
                    last.y > h - edge -> (last.y - (h - edge)) / edge * 28f
                    else -> 0f
                }
                if (speed != 0f) {
                    state.scrollBy(speed)
                    hit(last)?.let { applyRange(it) }
                }
                delay(16)
            }
        }
        try {
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                c.consume()
                if (!c.pressed) break
                last = c.position
                hit(c.position)?.let { applyRange(it) }
            }
        } finally {
            job.cancel()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryGrid(
    entries: List<Entry>,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    selected: Set<Long>,
    origin: String,
    onClick: (Media) -> Unit,
    onSetSelection: (Set<Long>) -> Unit,
    padding: PaddingValues,
    state: LazyGridState,
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    emptyText: String? = null,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val selecting = selected.isNotEmpty()
    val haptic = LocalHapticFeedback.current
    val currentSelected by rememberUpdatedState(selected)
    val mediaItems = remember(entries) { entries.mapNotNull { (it as? Entry.Item)?.media } }
    val lazyBase = (if (title != null) 1 else 0) + (if (entries.isEmpty() && emptyText != null) 1 else 0)

    // ---- where the thumbnails are on screen: lets the viewer fly a picture out of / back into its cell ----
    val registry = LocalCellRegistry.current
    val originPos = remember { mutableStateOf(Offset.Zero) }
    val entriesNow by rememberUpdatedState(entries)
    val baseNow by rememberUpdatedState(lazyBase)
    DisposableEffect(registry, origin, state) {
        val lookup: (Long) -> Rect? = { id ->
            val key = "m-$id"
            state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let { i ->
                val o = originPos.value
                Rect(o.x + i.offset.x, o.y + i.offset.y, o.x + i.offset.x + i.size.width, o.y + i.offset.y + i.size.height)
            }
        }
        val scroller: suspend (Long) -> Unit = { id ->
            val idx = entriesNow.indexOfFirst { it is Entry.Item && it.media.id == id }
            if (idx >= 0) state.scrollToItem(baseNow + idx, -(state.layoutInfo.viewportSize.height / 3))
        }
        registry?.lookups?.put(origin, lookup)
        registry?.scrollers?.put(origin, scroller)
        onDispose {
            registry?.let { r ->
                if (r.lookups[origin] === lookup) r.lookups.remove(origin)
                if (r.scrollers[origin] === scroller) r.scrollers.remove(origin)
            }
        }
    }

    // ---- pinch to change the number of columns -------------------------------------------------------------
    // The grid follows the fingers continuously (scaled around the pinch centre). When the pinch has gone far enough the
    // column count switches and the scale is compensated, so nothing jumps; on release it springs to its final size.
    // The thumbnail under the fingers is kept under the fingers, and a short fade hides the re-flow.
    val change by rememberUpdatedState(onColumnsChange)
    var localCols by remember { mutableIntStateOf(columns) }
    var pinching by remember { mutableStateOf(false) }
    var lastLocalChange by remember { mutableLongStateOf(0L) }
    var visual by remember { mutableFloatStateOf(1f) }
    var fade by remember { mutableFloatStateOf(1f) }
    var pivot by remember { mutableStateOf(Offset.Zero) }
    var acc by remember { mutableFloatStateOf(1f) }
    val jobs = remember { PinchJobs() }

    LaunchedEffect(columns) {
        if (!pinching && columns != localCols && System.nanoTime() - lastLocalChange > 1_500_000_000L) localCols = columns
    }

    fun findAnchor(): Pair<Int, Float>? {
        val p = pivot
        var best: androidx.compose.foundation.lazy.grid.LazyGridItemInfo? = null
        var bestD = Float.MAX_VALUE
        for (i in state.layoutInfo.visibleItemsInfo) {
            val k = i.key
            if (k !is String || !k.startsWith("m-")) continue
            val dx = maxOf(i.offset.x - p.x, 0f, p.x - (i.offset.x + i.size.width))
            val dy = maxOf(i.offset.y - p.y, 0f, p.y - (i.offset.y + i.size.height))
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        val b = best ?: return null
        return b.index to ((p.y - b.offset.y) / b.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    fun commit(newCols: Int) {
        val anchor = findAnchor()
        localCols = newCols
        lastLocalChange = System.nanoTime()
        change(newCols)
        fade = 0.72f
        jobs.fade?.cancel()
        jobs.fade = scope.launch { animate(0.72f, 1f, animationSpec = tween(280)) { v, _ -> fade = v } }
        if (anchor != null) {
            val (idx, fracY) = anchor
            scope.launch {
                withFrameNanos { }          // the grid has been recomposed with the new column count
                val w = state.layoutInfo.viewportSize.width.toFloat()
                val gap = with(density) { 2.dp.toPx() }
                val cell = (w - gap * (newCols - 1)) / newCols
                val top = pivot.y - fracY * cell
                val padTop = with(density) { padding.calculateTopPadding().toPx() }
                state.scrollToItem(idx, (padTop - top).roundToInt())
            }
        }
    }

    fun shown(a: Float): Float = when {
        a > 1f && localCols <= MIN_COLS -> (1f + (a - 1f) * 0.25f).coerceAtMost(1.08f)    // rubber band at the limits
        a < 1f && localCols >= MAX_COLS -> (1f - (1f - a) * 0.25f).coerceAtLeast(0.94f)
        else -> a
    }

    fun tryCommit(factor: Float) {
        val c = localCols
        if (acc > 1f && c > MIN_COLS) {                       // pinch out -> bigger thumbnails
            val r = c.toFloat() / (c - 1)
            if (acc >= 1f + (r - 1f) * factor) { acc /= r; commit(c - 1) }
        } else if (acc < 1f && c < MAX_COLS) {                // pinch in -> more thumbnails
            val r = (c + 1).toFloat() / c
            if (acc <= 1f / (1f + (r - 1f) * factor)) { acc *= r; commit(c + 1) }
        }
        visual = shown(acc)
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { originPos.value = it.positionInRoot() }) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(localCols),
        state = state,
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .fillMaxSize()
            .pinchToZoom(
                onStart = { c ->
                    val settling = jobs.settle?.isActive == true
                    jobs.settle?.cancel()
                    pinching = true
                    if (settling && kotlin.math.abs(visual - 1f) > 0.01f) {
                        acc = visual                         // grab the grid where the spring left it
                    } else {
                        acc = 1f; visual = 1f; pivot = c
                    }
                },
                onZoom = { z ->
                    acc = (acc * z).coerceIn(0.35f, 3f)
                    tryCommit(0.5f)
                },
                onEnd = {
                    pinching = false
                    tryCommit(0.3f)                          // already well on its way: finish the step
                    jobs.settle?.cancel()
                    jobs.settle = scope.launch {
                        animate(visual, 1f, animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)) { v, _ -> visual = v }
                        acc = 1f
                    }
                },
            )
            .dragSelect(
                state = state, scope = scope,
                items = { mediaItems }, selected = { currentSelected }, onSetSelection = onSetSelection,
                onHaptic = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
            )
            .graphicsLayer {
                scaleX = visual; scaleY = visual; alpha = fade
                if (size.width > 0f && size.height > 0f) transformOrigin = TransformOrigin(pivot.x / size.width, pivot.y / size.height)
            },
    ) {
        if (title != null) {
            item(key = "__title", span = { GridItemSpan(maxLineSpan) }, contentType = "title") { LargeTitle(title, subtitle) }
        }
        if (entries.isEmpty() && emptyText != null) {
            item(key = "__empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                Box(Modifier.fillMaxWidth().height(240.dp).padding(24.dp), Alignment.Center) {
                    Text(emptyText, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
        items(
            items = entries,
            key = { it.key },
            span = { if (it is Entry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
            contentType = { it::class },
        ) { e ->
            when (e) {
                is Entry.Header -> Text(
                    e.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                )
                is Entry.Item -> MediaCell(
                    m = e.media, origin = origin,
                    selected = e.media.id in selected, selecting = selecting,
                    onClick = { onClick(e.media) },
                    modifier = Modifier,
                )
            }
        }
    }
    FastScroller(state, padding) { idx ->
        if (entries.isEmpty()) "" else {
            var k = (idx - lazyBase).coerceIn(0, entries.lastIndex)
            var label = ""
            while (k <= entries.lastIndex) {
                val e = entries[k]
                if (e is Entry.Item) { label = android.text.format.DateFormat.format("MMMM yyyy", e.media.dateTaken).toString(); break }
                k++
            }
            if (label.isEmpty()) (entries.lastOrNull { it is Entry.Item } as? Entry.Item)?.let {
                label = android.text.format.DateFormat.format("MMMM yyyy", it.media.dateTaken).toString()
            }
            label
        }
    }
    }
}

/** Quick-scroll handle: appears while scrolling, drag it to jump anywhere; shows the date of the spot next to it. */
@Composable
private fun BoxScope.FastScroller(state: LazyGridState, padding: PaddingValues, label: (Int) -> String) {
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var trackPx by remember { mutableFloatStateOf(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val thumbPx = with(density) { 64.dp.toPx() }
    val moving = state.isScrollInProgress
    LaunchedEffect(moving, dragging) {
        if (moving || dragging) show = true else { delay(1300); show = false }
    }
    val fraction by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val total = info.totalItemsCount
            val vis = info.visibleItemsInfo.size
            when {
                total <= vis -> 0f
                !state.canScrollForward -> 1f
                !state.canScrollBackward -> 0f
                else -> (state.firstVisibleItemIndex.toFloat() / (total - vis)).coerceIn(0f, 1f)
            }
        }
    }
    val f = if (dragging) dragFraction else fraction
    val curFraction by rememberUpdatedState(fraction)
    val range = (trackPx - thumbPx).coerceAtLeast(1f)

    Box(
        Modifier.align(Alignment.CenterEnd).fillMaxHeight()
            .padding(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())
            .width(220.dp)
            .onSizeChanged { trackPx = it.height.toFloat() },
        contentAlignment = Alignment.TopEnd,
    ) {
        AnimatedVisibility(show, enter = fadeIn(), exit = fadeOut()) {
            val idx = if (dragging) (dragFraction * (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)).toInt()
            else state.firstVisibleItemIndex
            Row(
                Modifier.offset { IntOffset(0, (f * range).roundToInt()) }.height(64.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(dragging, enter = fadeIn(), exit = fadeOut()) {
                    androidx.compose.material3.Surface(
                        shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shadowElevation = 4.dp,
                    ) {
                        Text(
                            label(idx), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        )
                    }
                }
                Box(
                    Modifier.width(40.dp).fillMaxHeight().pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { dragging = true; dragFraction = curFraction },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false },
                            onVerticalDrag = { c, d ->
                                c.consume()
                                dragFraction = (dragFraction + d / range).coerceIn(0f, 1f)
                                val total = state.layoutInfo.totalItemsCount
                                scope.launch { state.scrollToItem((dragFraction * (total - 1)).toInt().coerceAtLeast(0)) }
                            },
                        )
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.width(if (dragging) 12.dp else 8.dp).height(52.dp)
                            .clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaCell(
    m: Media, origin: String, selected: Boolean, selecting: Boolean,
    onClick: () -> Unit, modifier: Modifier,
) {
    val pad by animateDpAsState(if (selected) 12.dp else 0.dp, label = "selPad")
    val registry = LocalCellRegistry.current
    val hideKey = remember(origin, m.id) { "$origin-${m.id}" }
    Box(
        modifier
            .graphicsLayer { alpha = if (registry?.hiddenKey == hideKey) 0f else 1f }
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        Thumb(
            m, 256,
            Modifier
                .fillMaxSize()
                .padding(pad)
                .clip(RoundedCornerShape(if (selected) 14.dp else 0.dp)),
        )
        if (m.isVideo) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(5.dp)
                    .clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(14.dp), tint = Color.White)
                Text(formatDuration(m.durationMs), style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
        if (m.isFavorite) {
            Icon(Icons.Filled.Favorite, null, Modifier.align(Alignment.BottomEnd).padding(6.dp).size(14.dp), tint = Color.White)
        }
        if (selecting) {
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null,
                Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
            )
        }
    }
}
