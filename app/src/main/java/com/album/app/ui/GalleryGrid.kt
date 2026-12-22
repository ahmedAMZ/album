package com.album.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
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
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.album.app.data.Media
import com.album.app.util.ImageVersion
import com.album.app.util.ThumbKey
import com.album.app.util.formatDuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.math.hypot
import kotlinx.coroutines.launch

private class PinchJobs { var settle: Job? = null; var fade: Job? = null }

const val PINCH_ANIM_MS = 320

/** Ripple: thumbnails nearest to the fingers start moving first, the farthest ones up to this much later. */
const val RIPPLE_MAX_DELAY = 160
private const val RIPPLE_TOTAL = PINCH_ANIM_MS + RIPPLE_MAX_DELAY

/** Delay (ms) of one thumbnail = its distance from the pinch point (position in the grid BEFORE the change). */
private fun rippleDelay(state: LazyGridState, key: Any, pivot: Offset): Int = Snapshot.withoutReadObservation {
    val info = state.layoutInfo
    val shift = -info.viewportStartOffset
    val i = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return@withoutReadObservation 0
    val cx = i.offset.x + i.size.width / 2f
    val cy = i.offset.y + shift + i.size.height / 2f
    (hypot(cx - pivot.x, cy - pivot.y) * 0.35f).toInt().coerceIn(0, RIPPLE_MAX_DELAY)
}

/** Size factor of a thumbnail during the ripple: starts at [from] (its old look), eases to 1 after its own delay. */
private fun rippleScale(clock: Float, delayMs: Int, from: Float): Float {
    val t = ((clock - delayMs) / PINCH_ANIM_MS).coerceIn(0f, 1f)
    return from + (1f - from) * EmphasizedEasing.transform(t)
}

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
    val v = ImageVersion.of(m.id)
    val req = remember(m.uri, px, v) { ImageRequest.Builder(ctx).data(ThumbKey(m.uri, px, v)).size(px).build() }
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
            val shift = -state.layoutInfo.viewportStartOffset
            val info = state.layoutInfo.visibleItemsInfo.firstOrNull {
                pos.x >= it.offset.x && pos.x < it.offset.x + it.size.width &&
                    pos.y >= it.offset.y + shift && pos.y < it.offset.y + shift + it.size.height
            } ?: return null
            val key = info.key as? String ?: return null
            if (!key.startsWith("m-")) return null
            return index[key.substring(2).toLongOrNull() ?: return null]
        }

        val anchor = hit(down.position) ?: return@awaitEachGesture
        val base = selected()
        val selectMode = flat[anchor].id !in base
        fun applyRange(j: Int) {
            val range = LinkedHashSet<Long>()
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
    // 1-based position of every selected item in selection order: shown as a number instead of a tick.
    val selNumbers = remember(selected) { HashMap<Long, Int>(selected.size * 2).also { m -> selected.forEachIndexed { i, id -> m[id] = i + 1 } } }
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
            val shift = -state.layoutInfo.viewportStartOffset      // = top content padding
            state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let { i ->
                val o = originPos.value
                val top = o.y + shift + i.offset.y
                Rect(o.x + i.offset.x, top, o.x + i.offset.x + i.size.width, top + i.size.height)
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
    // Only the thumbnails animate: each one glides from its old place/size to its new one (they gather together or
    // spread apart). Headers, title and the rest of the screen are untouched. The per-item animation modifier is only
    // attached while a pinch is going on, so normal scrolling pays nothing for it.
    val change by rememberUpdatedState(onColumnsChange)
    var localCols by remember { mutableIntStateOf(columns) }
    var pinching by remember { mutableStateOf(false) }
    var animateOn by remember { mutableStateOf(false) }
    var lastLocalChange by remember { mutableLongStateOf(0L) }
    var lockUntil by remember { mutableLongStateOf(0L) }
    var pivot by remember { mutableStateOf(Offset.Zero) }
    var acc by remember { mutableFloatStateOf(1f) }
    val cellAnim = remember { Animatable(RIPPLE_TOTAL.toFloat()) }   // ripple clock in ms (0 .. RIPPLE_TOTAL), rests at the end
    var startFactor by remember { mutableFloatStateOf(1f) }        // old-size / new-size of a thumbnail at the start of the ripple
    val jobs = remember { PinchJobs() }

    LaunchedEffect(columns) {
        if (!pinching && columns != localCols && System.nanoTime() - lastLocalChange > 1_500_000_000L) localCols = columns
    }

    fun findAnchor(): Pair<Int, Float>? {
        val p = pivot
        val shift = -state.layoutInfo.viewportStartOffset
        var best: androidx.compose.foundation.lazy.grid.LazyGridItemInfo? = null
        var bestD = Float.MAX_VALUE
        for (i in state.layoutInfo.visibleItemsInfo) {
            val k = i.key
            if (k !is String || !k.startsWith("m-")) continue
            val top = i.offset.y + shift
            val dx = maxOf(i.offset.x - p.x, 0f, p.x - (i.offset.x + i.size.width))
            val dy = maxOf(top - p.y, 0f, p.y - (top + i.size.height))
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        val b = best ?: return null
        return b.index to ((p.y - (b.offset.y + shift)) / b.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    fun commit(newCols: Int) {
        val oldCols = localCols
        val anchor = findAnchor()
        localCols = newCols
        lastLocalChange = System.nanoTime()
        lockUntil = lastLocalChange + RIPPLE_TOTAL * 1_000_000L
        change(newCols)
        // new cells are bigger/smaller than the old ones by oldCols/newCols: every thumbnail starts from its old look
        // and eases to the new size, the ones near the fingers first (ripple)
        jobs.fade?.cancel()
        jobs.fade = scope.launch {
            startFactor = newCols.toFloat() / oldCols
            cellAnim.snapTo(0f)
            cellAnim.animateTo(RIPPLE_TOTAL.toFloat(), tween(RIPPLE_TOTAL, easing = LinearEasing))
        }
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
                    jobs.settle?.cancel()
                    pinching = true
                    animateOn = true
                    acc = 1f
                    pivot = c
                },
                onZoom = { z ->
                    if (System.nanoTime() < lockUntil) {
                        acc = 1f                              // still animating the last step
                    } else {
                        acc = (acc * z).coerceIn(0.3f, 3f)
                        val c = localCols
                        if (acc >= 1.22f && c > MIN_COLS) { acc = 1f; commit(c - 1) }          // pinch out: spread apart
                        else if (acc <= 0.82f && c < MAX_COLS) { acc = 1f; commit(c + 1) }     // pinch in: gather together
                    }
                },
                onEnd = {
                    pinching = false
                    jobs.settle?.cancel()
                    jobs.settle = scope.launch {
                        delay(PINCH_ANIM_MS + 350L)           // let the last animation finish, then detach the item animators
                        animateOn = false
                    }
                },
            )
            .dragSelect(
                state = state, scope = scope,
                items = { mediaItems }, selected = { currentSelected }, onSetSelection = onSetSelection,
                onHaptic = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
            ),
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
                is Entry.Item -> {
                    @Suppress("UNUSED_VARIABLE") val colsNow = localCols   // re-evaluate the delay after every column change
                    val delayMs = if (animateOn) rippleDelay(state, e.key, pivot) else 0
                    MediaCell(
                        m = e.media, origin = origin,
                        selected = e.media.id in selected, number = selNumbers[e.media.id] ?: 0, selecting = selecting,
                        onClick = { onClick(e.media) },
                        cellScale = { rippleScale(cellAnim.value, delayMs, startFactor) },
                        // only thumbnails glide; headers, title and the rest of the screen are never animated
                        modifier = if (animateOn) {
                            Modifier.animateItem(
                                fadeInSpec = null, fadeOutSpec = null,
                                placementSpec = tween<androidx.compose.ui.unit.IntOffset>(PINCH_ANIM_MS, delayMs, EmphasizedEasing),
                            )
                        } else Modifier,
                    )
                }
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
    m: Media, origin: String, selected: Boolean, number: Int, selecting: Boolean,
    onClick: () -> Unit, cellScale: () -> Float, modifier: Modifier,
) {
    val pad by animateDpAsState(if (selected) 12.dp else 0.dp, label = "selPad")
    val registry = LocalCellRegistry.current
    val hideKey = remember(origin, m.id) { "$origin-${m.id}" }
    Box(
        modifier
            .graphicsLayer {
                alpha = if (registry?.hiddenKey == hideKey) 0f else 1f
                val f = cellScale()
                if (f != 1f) {                       // pinch: this thumbnail grows/shrinks from its own top-left corner
                    scaleX = f; scaleY = f
                    transformOrigin = TransformOrigin(0f, 0f)
                }
            }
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
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopStart).padding(6.dp).size(24.dp)
                        .clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        number.toString(), color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold,
                        fontSize = if (number > 99) 9.sp else if (number > 9) 11.sp else 13.sp, maxLines = 1,
                    )
                }
            } else {
                Icon(Icons.Outlined.RadioButtonUnchecked, null, Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp), tint = Color.White)
            }
        }
    }
}
