package com.album.app.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.foundation.background
import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SdCard
import androidx.compose.foundation.shape.CircleShape
import com.album.app.data.FileOps
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.data.Folder
import com.album.app.data.Media

/** How the Folders page is shown: a grid (pinch to change the columns) or a list. Remembered between launches. */
object FolderPrefs {
    const val MIN_COLS = 2
    const val MAX_COLS = 5
    var list by mutableStateOf(false)
    var cols by mutableIntStateOf(2)
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.getSharedPreferences("folderview", Context.MODE_PRIVATE)
        list = p.getBoolean("list", false)
        cols = p.getInt("cols", 2).coerceIn(MIN_COLS, MAX_COLS)
    }

    fun setList(ctx: Context, v: Boolean) {
        list = v
        ctx.getSharedPreferences("folderview", Context.MODE_PRIVATE).edit().putBoolean("list", v).apply()
    }

    fun setCols(ctx: Context, n: Int) {
        cols = n.coerceIn(MIN_COLS, MAX_COLS)
        ctx.getSharedPreferences("folderview", Context.MODE_PRIVATE).edit().putInt("cols", cols).apply()
    }
}

@Composable
fun FolderList(
    folders: List<Folder>, onOpen: (FolderKey) -> Unit, padding: PaddingValues,
    state: LazyGridState, title: String, subtitle: String,
    selectedFolders: Set<Long>, onToggle: (Long) -> Unit,
    listMode: Boolean, columns: Int, onColumnsChange: (Int) -> Unit,
) {
    val selecting = selectedFolders.isNotEmpty()
    // Camera first, then the rest alphabetically (the list is already sorted by name).
    // pinned folders go before all the others
    val pinContext = LocalContext.current
    remember { PinnedFolders.load(pinContext) }
    val pinned = PinnedFolders.ids
    val sorted = remember(folders, pinned) {
        folders.sortedBy { if (it.name.equals("Camera", ignoreCase = true)) 0 else 1 }.sortedByDescending { it.id in pinned }
    }

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val change by rememberUpdatedState(onColumnsChange)
    val fx = remember { PinchFx() }
    var localCols by remember { mutableIntStateOf(columns) }
    var pinching by remember { mutableStateOf(false) }
    var lastLocalChange by remember { mutableLongStateOf(0L) }
    var acc by remember { mutableFloatStateOf(1f) }
    val liveJob = remember { arrayOfNulls<Job>(1) }
    val minC = FolderPrefs.MIN_COLS
    val maxC = FolderPrefs.MAX_COLS

    LaunchedEffect(columns) {
        if (!pinching && columns != localCols && System.nanoTime() - lastLocalChange > 1_500_000_000L) localCols = columns
    }

    fun showScale() {
        val c = localCols
        val blocked = (acc > 1f && c <= minC) || (acc < 1f && c >= maxC)
        fx.live = if (blocked) (1f + (acc - 1f) * 0.3f).coerceIn(0.88f, 1.15f) else acc
    }

    fun layoutReady(): Boolean {
        if (fx.newCellW <= 0f) return true
        val first = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key is Long } ?: return true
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
            if (k !is Long) continue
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

    // Same behaviour as the photo grid: the folder cards follow the fingers, re-flow to the next column count and glide
    // from where they were to their new places.
    fun commit(newCols: Int) {
        val oldCols = localCols
        val anchor = findAnchor()
        val info = state.layoutInfo
        val shift = -info.viewportStartOffset
        val snap = HashMap<Any, FloatArray>()
        for (i in info.visibleItemsInfo) {
            val k = i.key
            if (k is Long) snap[k] = fx.displayed(k, i.offset.x.toFloat(), (i.offset.y + shift).toFloat(), i.size.width.toFloat())
        }
        val w = info.viewportSize.width.toFloat()
        val gap = with(density) { 8.dp.toPx() }
        fx.from = snap
        fx.newCellW = (w - gap * (newCols - 1)) / newCols
        localCols = newCols
        lastLocalChange = System.nanoTime()
        change(newCols)
        acc = acc * newCols / oldCols
        showScale()
        scope.launch {
            fx.settle.snapTo(0f)
            fx.settle.animateTo(1f, tween(SETTLE_MS, easing = LinearEasing))
        }
        if (anchor != null) {
            val (idx, fracY) = anchor
            scope.launch {
                withFrameNanos { }
                val top = fx.pivot.y - fracY * fx.newCellW
                val padTop = with(density) { padding.calculateTopPadding().toPx() }
                state.scrollToItem(idx, (padTop - top).roundToInt())
            }
        }
    }

    val cols = if (listMode) 1 else localCols
    LazyVerticalGrid(
        columns = GridCells.Fixed(cols),
        state = state,
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp).let { m ->
            if (listMode) m else m.pinchToZoom(
                onStart = { c ->
                    liveJob[0]?.cancel()
                    pinching = true
                    fx.pivot = c
                    acc = fx.live
                },
                onZoom = { z ->
                    acc = (acc * z).coerceIn(0.45f, 2.2f)
                    val c = localCols
                    if (layoutReady()) {
                        if (c > minC && acc >= c.toFloat() / (c - 1)) commit(c - 1)
                        else if (c < maxC && acc <= c.toFloat() / (c + 1)) commit(c + 1)
                    }
                    showScale()
                },
                onEnd = {
                    pinching = false
                    val c = localCols
                    if (layoutReady()) {
                        if (c > minC && acc >= 1f + (c.toFloat() / (c - 1) - 1f) * 0.5f) commit(c - 1)
                        else if (c < maxC && acc <= 1f - (1f - c.toFloat() / (c + 1)) * 0.5f) commit(c + 1)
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
        },
    ) {
        item(key = "__title", span = { GridItemSpan(maxLineSpan) }, contentType = "title") { LargeTitle(title, subtitle) }
        items(sorted, key = { it.id }, contentType = { if (listMode) "row" else "tile" }) { f ->
            val removable = FileOps.isRemovablePath(f.cover.path)
            val open = { if (selecting) onToggle(f.id) else onOpen(FolderKey(f.id, f.name, false)) }
            if (listMode) {
                FolderRow(f.cover, f.name, f.count, removable, f.id in selectedFolders, { onToggle(f.id) }, open, f.id in pinned)
            } else {
                val cellFx = remember(fx, state, f.id) { { gl: GraphicsLayerScope -> fx.applyTo(gl, state, f.id) } }
                FolderTile(
                    f.cover, f.name, f.count, null, removable,
                    selected = f.id in selectedFolders,
                    onLongClick = { onToggle(f.id) },
                    cols = localCols, fx = cellFx, pinned = f.id in pinned,
                ) { open() }
            }
        }
    }
}

/** One folder as a list row: small cover, name, item count and where it is stored. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun FolderRow(
    cover: Media, name: String, count: Int, removable: Boolean, selected: Boolean,
    onLongClick: () -> Unit, onClick: () -> Unit, pinned: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(bg)
            .combinedClickable(onClick = onClick, onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() })
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(68.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            Thumb(cover, 256, Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.items_count, count), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (pinned) Icon(Icons.Filled.PushPin, stringResource(R.string.folder_pinned), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Icon(
            if (removable) Icons.Outlined.SdCard else Icons.Outlined.PhoneAndroid,
            stringResource(if (removable) R.string.storage_sd else R.string.storage_phone),
            Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (selected) Icon(Icons.Filled.CheckCircle, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

/** Square folder card: cover photo, dark scrim, and the folder name + item count centred on top. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun FolderTile(
    cover: Media?, name: String, count: Int, icon: ImageVector?, removable: Boolean?,
    selected: Boolean, onLongClick: (() -> Unit)?, cols: Int = 2, fx: ((GraphicsLayerScope) -> Unit)? = null, pinned: Boolean = false,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(if (selected) 0.92f else 1f, label = "folderSel")
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f)
            .graphicsLayer { scaleX = scale; scaleY = scale; fx?.invoke(this) }
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick?.let { f -> { haptic.performHapticFeedback(HapticFeedbackType.LongPress); f() } },
            ),
    ) {
        if (cover != null) Thumb(cover, if (cols <= 3) 384 else 256, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)))
        if (removable != null) {
            Box(
                Modifier.align(Alignment.TopStart).padding(8.dp).size(24.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (removable) Icons.Outlined.SdCard else Icons.Outlined.PhoneAndroid,
                    stringResource(if (removable) R.string.storage_sd else R.string.storage_phone),
                    Modifier.size(15.dp), tint = Color.White,
                )
            }
        }
        if (pinned) {
            Icon(
                Icons.Filled.PushPin, stringResource(R.string.folder_pinned),
                Modifier.align(Alignment.BottomStart).padding(8.dp).size(18.dp), tint = Color.White,
            )
        }
        if (selected) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)))
            Icon(
                Icons.Filled.CheckCircle, null,
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp), tint = MaterialTheme.colorScheme.primary,
            )
        }
        Column(
            Modifier.align(Alignment.Center).padding(if (cols <= 3) 12.dp else 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(28.dp).padding(bottom = 4.dp), tint = Color.White)
            Text(
                name, color = Color.White,
                style = when { cols <= 2 -> MaterialTheme.typography.titleLarge; cols == 3 -> MaterialTheme.typography.titleMedium; else -> MaterialTheme.typography.labelLarge },
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.items_count, count), color = Color.White.copy(alpha = 0.85f),
                style = if (cols <= 3) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
            )
        }
    }
}
