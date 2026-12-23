package com.album.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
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
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.spring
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
import com.album.app.util.TierState
import com.album.app.util.formatDuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.math.hypot
import kotlinx.coroutines.launch

/**
 * Adapts fling distance to the velocity of the user's finger.
 * Slow gestures retain the platform's precise default feel; fast gestures get a modest,
 * smoothly ramped boost so long galleries are quicker to browse without abrupt jumps.
 */
private class AdaptiveFlingBehavior(
    private val delegate: FlingBehavior,
    private val density: Float,
) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        val speedDpPerSecond = kotlin.math.abs(initialVelocity) / density.coerceAtLeast(0.1f)
        val progress = ((speedDpPerSecond - 900f) / (6500f - 900f)).coerceIn(0f, 1f)
        val eased = progress * progress * (3f - 2f * progress)
        val multiplier = 1f + 0.32f * eased
        val remaining = with(delegate) { performFling(initialVelocity * multiplier) }
        return remaining / multiplier
    }
}

private class PinchJobs { var settle: Job? = null; var fade: Job? = null }

const val PINCH_ANIM_MS = 320

/** Scroll-speed thresholds used only for fast-scroll telemetry; thumbnails are always requested. */
private const val FAST_ON_ROWS = 4.5f
private const val FAST_OFF_ROWS = 2.5f

/** How long the thumbnails glide to their new places after the grid re-flows to another column count. */
internal const val SETTLE_MS = 240

/**
 * Live pinch state. While the fingers move, [live] is the size factor of every thumbnail (1 = as laid out) around
 * the pinch point [pivot]. When the grid re-flows to another column count the thumbnails would jump, so each one
 * remembers where it was ([from], on screen) and glides from there to its new place ([settle] goes 0 -> 1),
 * while [live] keeps following the fingers.
 */
@Stable
internal class PinchFx {
    var live by mutableFloatStateOf(1f)
    var pivot by mutableStateOf(Offset.Zero)
    var newCellW by mutableFloatStateOf(0f)
    val settle = Animatable(1f)
    var from: Map<Any, FloatArray> = emptyMap()

    val idle: Boolean get() = live == 1f && settle.value >= 1f

    /** Where (x, y, size) a thumbnail whose layout rect is [x],[y],[size] is drawn on screen right now. */
    fun displayed(key: Any, x: Float, y: Float, size: Float): FloatArray {
        val s = live
        val lx = pivot.x + s * (x - pivot.x)
        val ly = pivot.y + s * (y - pivot.y)
        val ls = size * s
        val f = from[key]
        val p = settle.value
        if (f != null && p < 1f) {
            if (kotlin.math.abs(size - newCellW) > 2f) return f      // layout not re-measured yet: still where it was
            val e = EmphasizedEasing.transform(p)
            return floatArrayOf(f[0] + (lx - f[0]) * e, f[1] + (ly - f[1]) * e, f[2] + (ls - f[2]) * e)
        }
        return floatArrayOf(lx, ly, ls)
    }

    /** Called from each thumbnail's graphicsLayer: moves / scales it to its [displayed] rect. */
    fun applyTo(scope: GraphicsLayerScope, state: LazyGridState, key: Any) {
        if (idle) return
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val x = item.offset.x.toFloat()
        val y = (item.offset.y - info.viewportStartOffset).toFloat()
        val w = item.size.width.toFloat()
        if (w <= 0f) return
        val d = displayed(key, x, y, w)
        scope.transformOrigin = TransformOrigin(0f, 0f)
        val k = d[2] / w
        scope.scaleX = k
        scope.scaleY = k
        scope.translationX = d[0] - x
        scope.translationY = d[1] - y
    }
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
    val req = remember(m.uri, m.modified, px, v) {
        // A placeholder from another size is only looked for right after the column count changed (that is the only time
        // it is wanted); looking in the memory cache for every new cell while scrolling was wasted work on the main thread.
        val ph = if (android.os.SystemClock.elapsedRealtime() - TierState.changedAt < 4000L)
            com.album.app.util.otherTierKey(ctx, m.uri, v, px) else null
        ImageRequest.Builder(ctx).data(ThumbKey(m.uri, px, v, m.id, m.size, m.modified)).size(px).crossfade(false)
            .apply { if (ph != null) placeholderMemoryCacheKey(ph) }.build()
    }
    // Always keep the image request active, including during fast flings. Coil cancels requests for
    // cells that leave composition and reuses memory/disk cache when they return; suppressing requests
    // based on scroll velocity caused visible blank tiles during rapid scrolling.
    AsyncImage(model = req, contentDescription = null, modifier = modifier, contentScale = scale)
}

internal fun Modifier.pinchToZoom(onStart: (Offset) -> Unit, onZoom: (Float) -> Unit, onEnd: () -> Unit): Modifier = pointerInput(Unit) {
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
    onTap: (Offset) -> Unit,
): Modifier = pointerInput(state) {
    val edge = 90.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val downFree = !down.isConsumed                // a touch that only stops a fling is not a tap
        val slop = viewConfiguration.touchSlop
        var tapped = false
        val isLong = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val ev = awaitPointerEvent()
                val c = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                if (ev.changes.size > 1 || c.isConsumed || (c.position - down.position).getDistance() > slop) {
                    return@withTimeoutOrNull false
                }
                if (!c.pressed) { tapped = true; return@withTimeoutOrNull false }
            }
            true
        }
        if (isLong != null) {      // released / moved before the long press -> normal tap or scroll
            if (tapped && downFree) onTap(down.position)
            return@awaitEachGesture
        }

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

/** Key of the grid item under [pos] (same maths as the drag-select hit test). */
private fun LazyGridState.keyAt(pos: Offset): Any? {
    val shift = -layoutInfo.viewportStartOffset
    return layoutInfo.visibleItemsInfo.firstOrNull {
        pos.x >= it.offset.x && pos.x < it.offset.x + it.size.width &&
            pos.y >= it.offset.y + shift && pos.y < it.offset.y + shift + it.size.height
    }?.key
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
    val platformFling = ScrollableDefaults.flingBehavior()
    val adaptiveFling = remember(platformFling, density) {
        AdaptiveFlingBehavior(platformFling, density.density)
    }
    val selecting = selected.isNotEmpty()
    // tells the background jobs (see PerfGate) when the grid is moving
    LaunchedEffect(state) { snapshotFlow { state.isScrollInProgress }.collect { com.album.app.util.PerfGate.scrolling.value = it } }
    DisposableEffect(Unit) { onDispose { com.album.app.util.PerfGate.scrolling.value = false; com.album.app.util.PerfGate.fast = false } }
    // Speed of the scrolling (rows per second). This is now telemetry only: thumbnails are never
    // withheld based on velocity. The expiry watcher also clears the flag after abrupt quick-scroll jumps.
    val colsForSpeed = columns.coerceAtLeast(1)
    LaunchedEffect(state) {
        var lastPos = 0f
        var lastT = 0L
        var speed = 0f
        var racing = false
        fun calm() {
            speed = 0f
            lastT = 0L
            if (racing) {
                racing = false
                com.album.app.util.PerfGate.fast = false
            }
        }
        kotlinx.coroutines.coroutineScope {
            launch {
                while (true) {
                    kotlinx.coroutines.delay(80)
                    val now = android.os.SystemClock.uptimeMillis()
                    if (racing && lastT != 0L && now - lastT > 220L) calm()
                }
            }
            snapshotFlow { Triple(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, state.isScrollInProgress) }
                .collect { (i, o, active) ->
                    val now = android.os.SystemClock.uptimeMillis()
                    val cell = (state.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.height ?: 300).coerceAtLeast(1)
                    val pos = i.toFloat() / colsForSpeed * cell + o
                    val moved = lastT != 0L && pos != lastPos
                    if (moved && now > lastT) {
                        val rowsPerSec = kotlin.math.abs(pos - lastPos) / (now - lastT) * 1000f / cell
                        speed = speed * 0.6f + rowsPerSec * 0.4f
                        val f = if (racing) speed > FAST_OFF_ROWS else speed > FAST_ON_ROWS
                        if (f != racing) {
                            racing = f
                            com.album.app.util.PerfGate.fast = f
                        }
                    }
                    lastPos = pos
                    if (moved || active) lastT = now
                    if (!active && !racing) {
                        speed = 0f
                        lastT = 0L
                    }
                }
        }
    }
    val haptic = LocalHapticFeedback.current
    val currentSelected by rememberUpdatedState(selected)
    // 1-based position of every selected item in selection order: shown as a number instead of a tick.
    val selNumbers = remember(selected) { HashMap<Long, Int>(selected.size * 2).also { m -> selected.forEachIndexed { i, id -> m[id] = i + 1 } } }
    val mediaItems = remember(entries) { entries.mapNotNull { (it as? Entry.Item)?.media } }
    val mediaNow by rememberUpdatedState(mediaItems)
    val clickNow by rememberUpdatedState(onClick)
    // One tap handler for the whole grid instead of a clickable per thumbnail: with 6-8 columns hundreds of cells
    // are alive at once and a clickable (ripple, focus, semantics) is by far the heaviest modifier of a cell.
    val byId = remember(mediaItems) { HashMap<Long, Media>(mediaItems.size * 2).also { m -> mediaItems.forEach { m[it.id] = it } } }
    val byIdNow by rememberUpdatedState(byId)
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
    // The thumbnails follow the fingers: while pinching they grow / shrink continuously around the pinch point.
    // When they have become as big (or small) as the next column count needs, the grid re-flows to that count and
    // every thumbnail glides from where it is on screen to its new place (no jump) while the pinch just continues.
    // Letting go snaps to the nearest column count. Only thumbnails move: headers, title and the rest are untouched.
    val change by rememberUpdatedState(onColumnsChange)
    var localCols by remember { mutableIntStateOf(columns) }
    var pinching by remember { mutableStateOf(false) }
    // Thumbnail size follows the column count (2-3 columns need bigger ones to stay sharp). It changes once the
    // pinch is over, not on every step of it.
    val screenW = LocalContext.current.resources.displayMetrics.widthPixels
    var thumbPx by remember { mutableIntStateOf(com.album.app.util.thumbTierFor(screenW / columns.coerceAtLeast(1))) }
    LaunchedEffect(localCols, pinching) {
        if (!pinching) {
            val t = com.album.app.util.thumbTierFor(screenW / localCols.coerceAtLeast(1))
            if (t != thumbPx) { TierState.changedAt = android.os.SystemClock.elapsedRealtime(); thumbPx = t }
        }
    }
    var lastLocalChange by remember { mutableLongStateOf(0L) }
    var acc by remember { mutableFloatStateOf(1f) }          // pinch factor since the last re-flow
    val fx = remember { PinchFx() }
    val liveJob = remember { arrayOfNulls<Job>(1) }

    LaunchedEffect(columns) {
        if (!pinching && columns != localCols && System.nanoTime() - lastLocalChange > 1_500_000_000L) localCols = columns
    }

    fun showScale() {
        val c = localCols
        val blocked = (acc > 1f && c <= MIN_COLS) || (acc < 1f && c >= MAX_COLS)
        // at the smallest / biggest size the grid only stretches a little (rubber band) and springs back
        fx.live = if (blocked) (1f + (acc - 1f) * 0.3f).coerceIn(0.88f, 1.15f) else acc
    }

    /** True once the grid has really been re-measured with the latest column count. */
    fun layoutReady(): Boolean {
        if (fx.newCellW <= 0f) return true
        val first = state.layoutInfo.visibleItemsInfo.firstOrNull { val k = it.key; k is String && k.startsWith("m-") } ?: return true
        return kotlin.math.abs(first.size.width - fx.newCellW) <= 2f
    }

    fun findAnchor(): Pair<Int, Float>? {
        val p = fx.pivot
        val shift = -state.layoutInfo.viewportStartOffset
        var best: LazyGridItemInfo? = null
        var bestRect: FloatArray? = null
        var bestD = Float.MAX_VALUE
        for (i in state.layoutInfo.visibleItemsInfo) {
            val k = i.key
            if (k !is String || !k.startsWith("m-")) continue
            val d = fx.displayed(k, i.offset.x.toFloat(), (i.offset.y + shift).toFloat(), i.size.width.toFloat())
            val dx = maxOf(d[0] - p.x, 0f, p.x - (d[0] + d[2]))
            val dy = maxOf(d[1] - p.y, 0f, p.y - (d[1] + d[2]))
            val dist = dx * dx + dy * dy
            if (dist < bestD) { bestD = dist; best = i; bestRect = d }
        }
        val b = best ?: return null
        val r = bestRect ?: return null
        return b.index to ((p.y - r[1]) / r[2].coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    fun commit(newCols: Int) {
        val oldCols = localCols
        val anchor = findAnchor()
        val info = state.layoutInfo
        val shift = -info.viewportStartOffset
        // remember where every thumbnail is drawn right now, so it can glide from there to its new place
        val snap = HashMap<Any, FloatArray>()
        for (i in info.visibleItemsInfo) {
            val k = i.key
            if (k is String && k.startsWith("m-")) {
                snap[k] = fx.displayed(k, i.offset.x.toFloat(), (i.offset.y + shift).toFloat(), i.size.width.toFloat())
            }
        }
        val w = info.viewportSize.width.toFloat()
        val gap = with(density) { 2.dp.toPx() }
        fx.from = snap
        fx.newCellW = (w - gap * (newCols - 1)) / newCols
        localCols = newCols
        lastLocalChange = System.nanoTime()
        change(newCols)
        acc = acc * newCols / oldCols         // cells now are oldCols/newCols as big: the fingers' factor carries over
        showScale()
        scope.launch {
            fx.settle.snapTo(0f)
            fx.settle.animateTo(1f, tween(SETTLE_MS, easing = LinearEasing))
        }
        if (anchor != null) {
            val (idx, fracY) = anchor
            scope.launch {
                withFrameNanos { }          // the grid has been recomposed with the new column count
                val top = fx.pivot.y - fracY * fx.newCellW
                val padTop = with(density) { padding.calculateTopPadding().toPx() }
                state.scrollToItem(idx, (padTop - top).roundToInt())
            }
        }
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { originPos.value = it.positionInRoot() }) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(localCols),
        state = state,
        flingBehavior = adaptiveFling,
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .fillMaxSize()
            .pinchToZoom(
                onStart = { c ->
                    liveJob[0]?.cancel()
                    pinching = true
                    fx.pivot = c
                    acc = fx.live                    // continue from the current look (e.g. while springing back)
                },
                onZoom = { z ->
                    acc = (acc * z).coerceIn(0.45f, 2.2f)
                    val c = localCols
                    if (layoutReady()) {
                        if (c > MIN_COLS && acc >= c.toFloat() / (c - 1)) commit(c - 1)          // big enough: one column less
                        else if (c < MAX_COLS && acc <= c.toFloat() / (c + 1)) commit(c + 1)     // small enough: one column more
                    }
                    showScale()
                },
                onEnd = {
                    pinching = false
                    val c = localCols
                    // let go half way to the next size or further: go there, otherwise fall back
                    if (layoutReady()) {
                        if (c > MIN_COLS && acc >= 1f + (c.toFloat() / (c - 1) - 1f) * 0.5f) commit(c - 1)
                        else if (c < MAX_COLS && acc <= 1f - (1f - c.toFloat() / (c + 1)) * 0.5f) commit(c + 1)
                    }
                    showScale()
                    liveJob[0]?.cancel()
                    liveJob[0] = scope.launch {
                        animate(fx.live, 1f, animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f)) { v, _ ->
                            fx.live = v
                            acc = v
                        }
                        fx.live = 1f
                        acc = 1f
                    }
                },
            )
            .dragSelect(
                state = state, scope = scope,
                items = { mediaNow }, selected = { currentSelected }, onSetSelection = onSetSelection,
                onHaptic = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                onTap = { pos ->
                    val key = state.keyAt(pos) as? String
                    if (key != null && key.startsWith("m-")) {
                        key.substring(2).toLongOrNull()?.let { id -> byIdNow[id]?.let { clickNow(it) } }
                    }
                },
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
                    val cellFx = remember(fx, state, e.key) { { gl: GraphicsLayerScope -> fx.applyTo(gl, state, e.key) } }
                    MediaCell(
                        m = e.media, origin = origin,
                        selected = e.media.id in selected, number = selNumbers[e.media.id] ?: 0, selecting = selecting,
                        fx = cellFx,
                        thumbPx = thumbPx,
                        modifier = Modifier,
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
            Row(
                // read inside the lambda: moving the handle redraws only, it does not recompose
                Modifier.offset { IntOffset(0, ((if (dragging) dragFraction else fraction) * range).roundToInt()) }.height(64.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(dragging, enter = fadeIn(), exit = fadeOut()) {
                    androidx.compose.material3.Surface(
                        shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shadowElevation = 4.dp,
                    ) {
                        Text(
                            label((dragFraction * (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)).toInt()), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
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
    fx: (GraphicsLayerScope) -> Unit, thumbPx: Int, modifier: Modifier,
) {
    // no animation object per cell while nothing is selected: cheaper to scroll on weak phones
    val pad = if (selecting) animateDpAsState(if (selected) 12.dp else 0.dp, label = "selPad").value else 0.dp
    val registry = LocalCellRegistry.current
    val hideKey = remember(origin, m.id) { "$origin-${m.id}" }
    Box(
        modifier
            .graphicsLayer {
                alpha = if (registry?.hiddenKey == hideKey) 0f else 1f
                fx(this)                          // pinch: follows the fingers (see PinchFx)
            }
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        // no padding / clip layer per cell unless the cell is being selected: fewer render nodes while scrolling
        Thumb(
            m, thumbPx,
            if (selecting) Modifier.fillMaxSize().padding(pad).clip(RoundedCornerShape(if (selected) 14.dp else 0.dp))
            else Modifier.fillMaxSize(),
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
            Icon(Icons.Filled.Favorite, null, Modifier.align(Alignment.BottomEnd).padding(6.dp).size(14.dp), tint = Color(0xFFFF1744))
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
