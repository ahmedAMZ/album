package com.album.app.ui

import androidx.compose.animation.AnimatedVisibility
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

private fun Modifier.pinchToZoom(onZoom: (Float) -> Unit, onEnd: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.size >= 2) {
                val z = event.calculateZoom()
                if (z != 1f) onZoom(z)
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        onEnd()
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
    var acc by remember { mutableFloatStateOf(1f) }
    var visual by remember { mutableFloatStateOf(1f) }
    val cols by rememberUpdatedState(columns)
    val change by rememberUpdatedState(onColumnsChange)
    val selecting = selected.isNotEmpty()
    val haptic = LocalHapticFeedback.current
    val currentSelected by rememberUpdatedState(selected)
    val mediaItems = remember(entries) { entries.mapNotNull { (it as? Entry.Item)?.media } }

    val lazyBase = (if (title != null) 1 else 0) + (if (entries.isEmpty() && emptyText != null) 1 else 0)
    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .fillMaxSize()
            .pinchToZoom(
                onZoom = { z ->
                    acc *= z
                    visual = acc.coerceIn(0.9f, 1.1f)
                    if (acc > 1.35f && cols > MIN_COLS) {          // pinch out -> bigger thumbnails
                        change(cols - 1); acc = 1f; visual = 1f
                    } else if (acc < 0.72f && cols < MAX_COLS) {   // pinch in -> more thumbnails
                        change(cols + 1); acc = 1f; visual = 1f
                    }
                },
                onEnd = {
                    acc = 1f
                    scope.launch { animate(visual, 1f) { v, _ -> visual = v } }
                },
            )
            .dragSelect(
                state = state, scope = scope,
                items = { mediaItems }, selected = { currentSelected }, onSetSelection = onSetSelection,
                onHaptic = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
            )
            .graphicsLayer { scaleX = visual; scaleY = visual },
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
    Box(
        modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        Thumb(
            m, 256,
            Modifier
                .sharedMedia("$origin-${m.id}")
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
