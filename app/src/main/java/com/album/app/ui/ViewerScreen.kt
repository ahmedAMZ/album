package com.album.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import com.album.app.util.MediaInfo
import com.album.app.util.MediaDetails
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.album.app.R
import com.album.app.data.FileOps
import com.album.app.data.Media
import com.album.app.data.MediaActions
import com.album.app.util.FullKey
import com.album.app.util.ImageVersion
import com.album.app.util.ThumbKey
import com.album.app.util.thumbCacheKey
import com.album.app.util.formatDuration
import com.album.app.util.rememberIntentSenderLauncher
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.album.app.util.findActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ViewerScreen(
    vm: MainViewModel, req: ViewerRequest, ready: Boolean, onClose: () -> Unit, onDragClose: (Float) -> Unit,
    onCurrent: (Long) -> Unit, onEdit: (Media) -> Unit, editorOpen: Boolean = false,
) {
    val ctx = LocalContext.current
    val byId by vm.byId.collectAsStateWithLifecycle()
    var removed by remember(req) { mutableStateOf(emptySet<Long>()) }   // pictures deleted / restored while viewing
    // The one being deleted is held here: the library drops it (for a moment or for good) before we have moved on.
    var held by remember(req) { mutableStateOf<com.album.app.data.Media?>(null) }
    val items = remember(byId, req, removed, held) {
        req.ids.filter { it !in removed }.mapNotNull { id -> byId[id] ?: held?.takeIf { it.id == id } }
    }
    BackHandler(onBack = onClose)

    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }

    val pager = rememberPagerState(initialPage = req.index.coerceIn(0, items.lastIndex)) { items.size }
    var chrome by remember { mutableStateOf(false) }   // first open: only the photo / video
    var info by remember { mutableStateOf(false) }
    val cur = items[pager.currentPage.coerceIn(0, items.lastIndex)]
    // The first time a picture / video is opened: the gestures it understands.
    LaunchedEffect(ready, pager.settledPage, cur.isVideo, req.trash) {
        if (!ready || req.trash) return@LaunchedEffect
        delay(1400)
        Tips.request(ctx, if (cur.isVideo) "view_video" else "view_image")
    }
    // Background: small previews of the neighbouring pictures, so swiping to them shows the right picture at once.
    LaunchedEffect(pager.settledPage, items.size) {
        for (d in intArrayOf(1, -1)) {
            val n = items.getOrNull(pager.settledPage + d) ?: continue
            if (!n.isVideo) ctx.imageLoader.enqueue(com.album.app.util.previewRequest(ctx, n.uri, ImageVersion.of(n.id)))
        }
    }
    val scope = rememberCoroutineScope()
    val latestItems by rememberUpdatedState(items)
    var pendingRemove by remember { mutableStateOf<Long?>(null) }
    /** Glide to the next picture first (the previous one if this was the last), then drop [id] from the pager. */
    fun removeAndAdvance(id: Long, after: () -> Unit = {}) {
        scope.launch {
            val list = latestItems
            val idx = list.indexOfFirst { it.id == id }
            // chosen by id, not by position: the library reloads while this runs and positions shift
            val target = (list.getOrNull(idx + 1) ?: list.getOrNull(idx - 1))?.id
            val watching = idx >= 0 && pager.currentPage == idx && target != null
            if (idx >= 0) held = list[idx]                   // stays in the pager until the glide is over
            if (watching) {
                try { pager.animateScrollToPage(list.indexOfFirst { it.id == target }) } catch (_: Exception) {}
            }
            removed = removed + id
            held = null
            after()
            if (watching) {
                withFrameNanos { }                           // the list is rebuilt
                val now = latestItems.indexOfFirst { it.id == target }
                if (now >= 0 && now != pager.currentPage) pager.scrollToPage(now)
            }
        }
    }
    val launchSender = rememberIntentSenderLauncher {
        val id = pendingRemove
        pendingRemove = null
        if (id != null) removeAndAdvance(id)
        vm.refresh()
    }
    /** Launches a consent dialog for an action that makes the current picture disappear from this list. */
    fun launchRemoving(sender: android.content.IntentSender) { held = cur; pendingRemove = cur.id; launchSender(sender) }
    var menu by remember { mutableStateOf(false) }
    var confirmForever by remember { mutableStateOf(false) }
    val view = LocalView.current
    val activity = remember { ctx.findActivity() }
    // Immersive: with the buttons hidden the status bar / navigation bar are hidden too; one tap brings everything back.
    DisposableEffect(chrome, ready) {
        val c = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chrome || !ready) c?.show(WindowInsetsCompat.Type.systemBars()) else c?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { }
    }
    LaunchedEffect(cur.id) { onCurrent(cur.id) }
    DisposableEffect(Unit) {
        val c = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        onDispose { c?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    var renaming by remember { mutableStateOf(false) }
    var transfer by remember { mutableStateOf<Boolean?>(null) }
    val albumDirs = remember(items) {
        (items.mapNotNull { File(it.path).parentFile } +
            listOf(Environment.DIRECTORY_DCIM, Environment.DIRECTORY_PICTURES).map { Environment.getExternalStoragePublicDirectory(it) })
            .distinctBy { it.path }
    }
    fun startTransfer(move: Boolean) {
        if (FileOps.hasAccess()) transfer = move
        else { Toast.makeText(ctx, ctx.getString(R.string.access_body), Toast.LENGTH_LONG).show(); FileOps.openAccessSettings(ctx) }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // video is drawn on its own surface, which cannot be seen through: glass is used on pictures only
        val glassLayer = rememberGlassSource()
        val glass = glassLayer.takeUnless { cur.isVideo }
        HorizontalPager(
            state = pager, modifier = Modifier.fillMaxSize().glassSource(glass), pageSpacing = 12.dp,
            key = { items[it].id },
        ) { i ->
            val m = items[i]
            ViewerPage(
                m = m, settled = ready,
                onTap = { chrome = !chrome }, active = pager.settledPage == i, chrome = chrome, onControls = { v -> chrome = v },
                onSwipeUp = { info = true }, onDismiss = onDragClose, rotateEnabled = true, paused = editorOpen,   // two-finger rotation is always on and auto-saved
                onRotated = { deg ->
                    if (!FileOps.hasAccess()) {
                        Toast.makeText(ctx, ctx.getString(R.string.access_body), Toast.LENGTH_LONG).show()
                        FileOps.openAccessSettings(ctx)
                        false
                    } else {
                        val ok = FileOps.rotateImage(ctx, m, deg)
                        if (ok) {
                            ImageVersion.bump(m.id)        // thumbnails + full image of this picture reload from the new file
                            ctx.imageLoader.memoryCache?.clear()
                            ctx.imageLoader.diskCache?.clear()
                            vm.refresh()
                        }
                        ok
                    }
                },
            )
        }

        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(tween(140)), exit = fadeOut(tween(90))) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)))
                    .statusBarsPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                Text(
                    cur.name, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }

        AnimatedVisibility(
            chrome, Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(160)) { it } + fadeIn(tween(140)), exit = slideOutVertically(tween(110)) { it } + fadeOut(tween(90)),
        ) {
            Surface(
                Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).liquidGlass(CircleShape, glass),
                shape = CircleShape, color = glassColor(MaterialTheme.colorScheme.surfaceContainerHigh, glass),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (req.trash) {
                        BarButton(Icons.Outlined.Restore, R.string.restore) { launchRemoving(MediaActions.trash(ctx, listOf(cur), false)) }
                        BarButton(Icons.Outlined.DeleteForever, R.string.delete_forever) { launchRemoving(MediaActions.deleteForever(ctx, listOf(cur))) }
                    } else {
                        BarButton(Icons.Outlined.Share, R.string.share) { MediaActions.share(ctx, listOf(cur)) }
                        BarButton(if (cur.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, R.string.favorite, tint = if (cur.isFavorite) Color(0xFFFF1744) else Color.Unspecified) {
                            launchSender(MediaActions.favorite(ctx, listOf(cur), !cur.isFavorite))
                        }
                        BarButton(Icons.Outlined.Edit, R.string.edit) { onEdit(cur) }
                        // hide from the gallery: the next picture appears (it is hidden once the glide is over, so nothing jumps)
                        BarButton(Icons.Outlined.VisibilityOff, R.string.hide) {
                            val id = cur.id
                            scope.launch { delay(700); Tips.request(ctx, "hide", urgent = true) }
                            removeAndAdvance(id) {
                                vm.hideMedia(id)
                                Toast.makeText(ctx, R.string.hidden_one, Toast.LENGTH_SHORT).show()
                            }
                        }
                        // tap: move to the recycle bin; press and hold: delete for good (the system asks to confirm)
                        DeleteButton(
                            onTap = {
                                launchRemoving(MediaActions.trash(ctx, listOf(cur), true))
                                scope.launch { delay(900); Tips.request(ctx, "delete", urgent = true) }     // explains tap vs press-and-hold
                            },
                            onHold = { confirmForever = true },
                        )
                                        Box {
                    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more), tint = MaterialTheme.colorScheme.onSurface) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.details)) }, { menu = false; info = true })
                        DropdownMenuItem({ Text(stringResource(R.string.rename)) }, { menu = false; renaming = true })
                        DropdownMenuItem({ Text(stringResource(R.string.copy_clipboard)) }, {
                            menu = false
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newUri(ctx.contentResolver, cur.name, cur.uri))
                            Toast.makeText(ctx, R.string.copied_clip, Toast.LENGTH_SHORT).show()
                        })
                        DropdownMenuItem({ Text(stringResource(R.string.copy_to)) }, { menu = false; startTransfer(false) })
                        DropdownMenuItem({ Text(stringResource(R.string.move_to)) }, { menu = false; startTransfer(true) })
                        DropdownMenuItem({ Text(stringResource(R.string.open_with)) }, {
                            menu = false
                            val i = Intent(Intent.ACTION_VIEW).setDataAndType(cur.uri, cur.mime.ifEmpty { if (cur.isVideo) "video/*" else "image/*" })
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            try { ctx.startActivity(Intent.createChooser(i, null)) } catch (_: Exception) {}
                        })
                        if (!cur.isVideo) {
                            DropdownMenuItem({ Text(stringResource(R.string.set_as)) }, {
                                menu = false
                                val i = Intent(Intent.ACTION_ATTACH_DATA).setDataAndType(cur.uri, "image/*")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                try { ctx.startActivity(Intent.createChooser(i, null)) } catch (_: Exception) {}
                            })
                        }
                        DropdownMenuItem({ Text(stringResource(R.string.show_on_map)) }, {
                            menu = false
                            val ll = FloatArray(2)
                            val has = try { android.media.ExifInterface(cur.path).getLatLong(ll) } catch (_: Exception) { false }
                            if (has) {
                                val g = Uri.parse("geo:${ll[0]},${ll[1]}?q=${ll[0]},${ll[1]}")
                                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, g)) } catch (_: Exception) {}
                            } else Toast.makeText(ctx, R.string.no_location, Toast.LENGTH_SHORT).show()
                        })
                    }
                }
                    }
                }
            }
        }
    }

    InfoPanel(info, cur) { info = false }

    if (confirmForever) {
        val item = cur
        AlertDialog(
            onDismissRequest = { confirmForever = false },
            icon = { Icon(Icons.Outlined.DeleteForever, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.delete_forever)) },
            text = { Text(stringResource(R.string.delete_forever_confirm, item.name)) },
            confirmButton = {
                TextButton({ confirmForever = false; launchRemoving(MediaActions.deleteForever(ctx, listOf(item))) }) {
                    Text(stringResource(R.string.delete_forever), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton({ confirmForever = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (renaming) {
        var text by remember(cur.id) { mutableStateOf(cur.name) }
        val item = cur
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.rename)) },
            text = { OutlinedTextField(text, { text = it }, singleLine = true) },
            confirmButton = {
                TextButton({
                    renaming = false
                    if (text != item.name) {
                        if (!FileOps.hasAccess()) { FileOps.openAccessSettings(ctx); return@TextButton }
                        scope.launch {
                            if (FileOps.rename(ctx, item, text)) vm.refresh()
                            else Toast.makeText(ctx, R.string.rename_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text(stringResource(R.string.rename)) }
            },
            dismissButton = { TextButton({ renaming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    transfer?.let { mv ->
        val item = cur
        TransferDialog(
            move = mv, count = 1, albumDirs = albumDirs,
            topInset = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding(),
            bottomInset = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding(),
            onConfirm = { dest ->
                transfer = null
                scope.launch {
                    val r = FileOps.transfer(ctx, listOf(item), dest, mv) { }
                    val msg = ctx.getString(if (mv) R.string.moved_done else R.string.copied_done, r.ok) +
                        if (r.failed > 0) " · " + ctx.getString(R.string.transfer_failed_some, r.failed) else ""
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    vm.refresh()
                }
            },
            onDismiss = { transfer = null },
        )
    }
}

/**
 * Tap handling without the double-tap wait: a single tap is reported the moment the finger lifts (so bars hide / show
 * at once), instead of ~300 ms later when the system is sure it was not the first half of a double tap.
 * A second tap within the double-tap time is reported as [onDoubleTap] only (it does not toggle again).
 */
internal fun Modifier.instantTap(
    key: Any?, onTap: () -> Unit, onDoubleTap: (Offset, IntSize) -> Unit, onSecondTap: () -> Unit = {},
): Modifier = pointerInput(key) {
    var lastUp = 0L
    var lastPos = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var ok = !down.isConsumed
        var up: androidx.compose.ui.input.pointer.PointerInputChange? = null
        while (true) {
            val ev = awaitPointerEvent()
            if (ev.changes.size > 1 || ev.changes.any { it.isConsumed }) ok = false
            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
            if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) ok = false
            if (!c.pressed) { up = c; break }
        }
        val u = up
        if (!ok || u == null || u.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) {
            lastUp = 0L
            return@awaitEachGesture
        }
        u.consume()
        if (lastUp != 0L && u.uptimeMillis - lastUp <= viewConfiguration.doubleTapTimeoutMillis &&
            (u.position - lastPos).getDistance() < viewConfiguration.touchSlop * 6
        ) {
            lastUp = 0L
            onSecondTap()
            onDoubleTap(u.position, size)
        } else {
            lastUp = u.uptimeMillis
            lastPos = u.position
            onTap()
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun DeleteButton(onTap: () -> Unit, onHold: () -> Unit) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(
        Modifier.size(48.dp).clip(CircleShape).combinedClickable(
            onClick = onTap,
            onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onHold() },
        ),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete), tint = MaterialTheme.colorScheme.onSurface) }
}

@Composable
internal fun BarButton(icon: ImageVector, label: Int, tint: Color = Color.Unspecified, onClick: () -> Unit) {
    IconButton(onClick) {
        Icon(icon, stringResource(label), tint = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurface else tint)
    }
}

@Composable
internal fun ViewerPage(
    m: Media, settled: Boolean, onTap: () -> Unit, active: Boolean, chrome: Boolean, onControls: (Boolean) -> Unit, onSwipeUp: () -> Unit, onDismiss: (Float) -> Unit,
    rotateEnabled: Boolean, paused: Boolean = false, onRotated: suspend (Int) -> Boolean,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var rotation by remember { mutableFloatStateOf(0f) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var zoomJob by remember { mutableStateOf<Job?>(null) }
    var ver by remember { mutableIntStateOf(0) }
    var resetOnLoad by remember { mutableStateOf(false) }   // keep the rotated look until the re-saved picture has loaded
    val imgVer = ImageVersion.of(m.id)

    fun clampOffset(o: Offset, s: Float): Offset {
        val mx = size.width * (s - 1f).coerceAtLeast(0f) / 2f
        val my = size.height * (s - 1f).coerceAtLeast(0f) / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }

    /** Smoothly animates scale, offset and rotation to the given target. */
    fun animateTo(targetScale: Float, targetOffset: Offset, targetRotation: Float = rotation, ms: Int = 280) {
        zoomJob?.cancel()
        val s0 = scale
        val o0 = offset
        val r0 = rotation
        zoomJob = scope.launch {
            animate(0f, 1f, animationSpec = tween(ms, easing = FastOutSlowInEasing)) { t, _ ->
                scale = s0 + (targetScale - s0) * t
                offset = Offset(o0.x + (targetOffset.x - o0.x) * t, o0.y + (targetOffset.y - o0.y) * t)
                rotation = r0 + (targetRotation - r0) * t
            }
        }
    }

    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { size = it }
            .instantTap(
                m.id,
                onTap = { onTap() },
                // the first tap of a double tap already toggled the bars: hide them for good while zooming
                onSecondTap = { if (!m.isVideo) onControls(false) },
                onDoubleTap = { tap, _ ->
                    if (!m.isVideo) {
                        if (scale > 1.05f) {
                            animateTo(1f, Offset.Zero)
                        } else {
                            val ns = 2.5f
                            val c = Offset(size.width / 2f, size.height / 2f)
                            val q = (tap - c - offset) / scale          // tapped point relative to the image centre
                            animateTo(ns, clampOffset((tap - c) - q * ns, ns))
                        }
                    }
                },
            )
            .pointerInput(m.id, rotateEnabled) {
                if (m.isVideo) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    zoomJob?.cancel()
                    var touched = false
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.size > 1 || scale > 1f) {
                            touched = true
                            val z = ev.calculateZoom()
                            val p = ev.calculatePan()
                            val newScale = (scale * z).coerceIn(0.7f, 6f)   // slight overscroll, settles back on release
                            if (ev.changes.size > 1) {
                                val c = Offset(size.width / 2f, size.height / 2f)
                                val centroid = ev.calculateCentroid(useCurrent = false)
                                val base = (centroid - c) - ((centroid - c - offset) / scale) * newScale
                                offset = base + p
                                if (rotateEnabled) rotation += ev.calculateRotation()
                            } else {
                                offset = offset + p
                            }
                            scale = newScale
                            if (scale <= 1f) offset = Offset.Zero else offset = clampOffset(offset, scale)
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                    if (touched) {
                        val ts = scale.coerceIn(1f, 5f)
                        val snapped = Math.round(rotation / 90f) * 90f
                        val needRot = rotateEnabled && rotation != snapped
                        if (ts != scale || needRot) {
                            animateTo(ts, clampOffset(offset, ts), if (rotateEnabled) snapped else rotation, 220)
                            if (needRot) {
                                scope.launch {
                                    zoomJob?.join()
                                    val deg = ((snapped.toInt() % 360) + 360) % 360
                                    if (deg == 0) rotation = 0f
                                    else if (onRotated(deg)) { resetOnLoad = true; ver++ }
                                }
                            }
                        } else {
                            offset = clampOffset(offset, scale)
                        }
                    }
                }
            }
            .pointerInput(scale > 1f) {
                if (scale > 1f) return@pointerInput
                detectVerticalDragGestures(
                    onDragEnd = {
                        val y = dragY
                        when {
                            y < -120f -> onSwipeUp()
                            y > 220f -> { onDismiss(dragY * 0.6f); return@detectVerticalDragGestures }
                        }
                        scope.launch { animate(dragY, 0f) { v, _ -> dragY = v } }
                    },
                    onDragCancel = { scope.launch { animate(dragY, 0f) { v, _ -> dragY = v } } },
                    onVerticalDrag = { _, d -> dragY += d },
                )
            },
    ) {
        if (m.isVideo) {
            Thumb(
                m, 1024,
                Modifier.offset { IntOffset(0, (dragY * 0.6f).roundToInt()) }.fillMaxSize(),
                ContentScale.Fit,
            )
            // The player is part of this very page (one window): it starts once the open animation has settled.
            var ready by remember(m.id) { mutableStateOf(false) }
            LaunchedEffect(active) {
                if (active) { delay(VIEWER_ANIM_MS + 60L); ready = true } else ready = false
            }
            // with an editor on top there is no player here at all: it cannot sound, and its decoder is free
            if (ready && !paused) VideoPlayerScreen(m, chrome, onControls, onSwipeUp, paused) { onDismiss(0f) }
        } else {
            // Work out (once per picture, then remembered) whether it must be shown mirrored, in the background while the
            // open animation runs, so the big decode that follows is just a decode and does not hitch the screen.
            LaunchedEffect(m.uri, imgVer) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.album.app.util.ExifUtil.needsMirror(ctx, m.uri, m.size) }
            }
            // While the open animation runs only the (already cached) thumbnail is shown - decoding a 2048px bitmap
            // in the middle of the animation is what made it stutter. The sharp version loads once it has settled.
            // (The first picture is our own small decode, not the system thumbnail: that one can be framed differently
            // for mirrored photos, which showed up as a sudden "zoom" when the sharp version arrived.)
            val thumbReq = remember(m.uri, imgVer) {
                com.album.app.util.previewRequest(ctx, m.uri, imgVer, com.album.app.util.bestThumbKey(ctx, m.uri, imgVer))
            }
            // ImageRequest.equals() ignores nothing: without a changing key/parameter an identical request would never reload.
            val fullReq = remember(m.uri, ver, imgVer) {
                ImageRequest.Builder(ctx).data(FullKey(m.uri, 2048, imgVer * 1000 + ver)).size(2048)
                    .memoryCacheKey("full:${m.uri}:$imgVer:$ver").setParameter("v", imgVer * 1000 + ver)
                    .placeholderMemoryCacheKey(com.album.app.util.previewCacheKey(m.uri, imgVer)).crossfade(false).build()
            }
            AsyncImage(
                model = if (settled) fullReq else thumbReq, contentDescription = m.name, contentScale = ContentScale.Fit,
                onSuccess = { if (resetOnLoad) { rotation = 0f; resetOnLoad = false } },
                onError = { if (resetOnLoad) { rotation = 0f; resetOnLoad = false } },
                modifier = Modifier
                    .offset { IntOffset(0, (dragY * 0.6f).roundToInt()) }
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale; scaleY = scale
                        translationX = offset.x; translationY = offset.y
                        rotationZ = rotation
                    },
            )
        }
    }
}

/**
 * Details panel. A plain overlay (not a ModalBottomSheet): the dimmer fades in while the panel glides up with the same
 * soft curve as the viewer itself, so it never "jumps" into place. Drag the handle down, tap outside or press back to close.
 */
@Composable
internal fun InfoPanel(visible: Boolean, m: Media, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(enabled = visible, onBack = onDismiss)
    val panelScope = rememberCoroutineScope()
    var drag by remember { mutableFloatStateOf(0f) }
    val dismiss by rememberUpdatedState(onDismiss)
    // Pulling the content down (when it is already scrolled to the top) drags the whole card down; letting go past a
    // threshold - or with a quick flick - closes it, otherwise it springs back.
    val pullToClose = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (drag > 0f && available.y < 0f) {
                    val c = maxOf(available.y, -drag)
                    drag += c
                    return Offset(0f, c)
                }
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f && source == NestedScrollSource.UserInput) {
                    drag += available.y
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (drag <= 0f) return Velocity.Zero
                if (drag > 140f || available.y > 1800f) dismiss() else animate(drag, 0f) { v, _ -> drag = v }
                return available
            }
        }
    }
    LaunchedEffect(visible) { if (!visible) { delay(350); drag = 0f } }
    var details by remember(m.id) { mutableStateOf<MediaDetails?>(null) }
    LaunchedEffect(visible, m.id) { if (visible && details == null) details = MediaInfo.load(ctx, m) }

    AnimatedVisibility(visible, enter = fadeIn(tween(260)), exit = fadeOut(tween(220))) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f))
                .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { onDismiss() },
        )
    }
    AnimatedVisibility(
        visible, Modifier.fillMaxSize(),
        enter = slideInVertically(tween(380, easing = ViewerEasing)) { it },
        exit = slideOutVertically(tween(280, easing = ViewerEasing)) { it },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Surface(
                Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.82f).dp)
                    .nestedScroll(pullToClose)
                    .offset { IntOffset(0, drag.roundToInt()) }
                    .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {},
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 3.dp,
            ) {
                Column(Modifier.navigationBarsPadding()) {
                    Box(
                        Modifier.fillMaxWidth().pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onVerticalDrag = { _, d -> drag = (drag + d).coerceAtLeast(0f) },
                                onDragEnd = { if (drag > 140f) onDismiss() else panelScope.launch { animate(drag, 0f) { v, _ -> drag = v } } },
                                onDragCancel = { panelScope.launch { animate(drag, 0f) { v, _ -> drag = v } } },
                            )
                        }.padding(vertical = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(width = 36.dp, height = 4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant))
                    }
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp).animateContentSize(),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Text(m.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val d = details
                        InfoRow(Icons.Outlined.CalendarMonth, R.string.date,
                            DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(Date(m.dateTaken)))
                        d?.phone?.let { InfoRow(Icons.Outlined.PhoneAndroid, R.string.info_phone, it) }
                        if (d != null && (d.shooting != null || d.lens != null)) {
                            InfoRow(
                                Icons.Outlined.PhotoCamera, R.string.info_camera, d.shooting ?: d.lens.orEmpty(),
                                secondary = if (d.shooting != null) d.lens else null,
                            )
                        }
                        if (d != null && d.flash) InfoRow(Icons.Outlined.FlashOn, R.string.info_flash, stringResource(R.string.info_flash_on))
                        d?.orientation?.let { InfoRow(Icons.Outlined.Flip, R.string.info_orientation, it) }
                        val lat = d?.lat
                        val lon = d?.lon
                        if (d != null && lat != null && lon != null) {
                            val coords = String.format(java.util.Locale.US, "%.5f, %.5f", lat, lon)
                            InfoRow(
                                Icons.Outlined.LocationOn, R.string.info_location, d.place ?: coords,
                                secondary = if (d.place != null) coords else null,
                                onClick = {
                                    val g = Uri.parse("geo:$lat,$lon?q=$lat,$lon")
                                    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, g)) } catch (_: Exception) {}
                                },
                            )
                        }
                        if (m.width > 0) {
                            val mp = m.width.toLong() * m.height / 1_000_000.0
                            InfoRow(
                                Icons.Outlined.AspectRatio, R.string.dimensions,
                                "${m.width} × ${m.height}" + if (!m.isVideo && mp >= 0.1) "  ·  ${String.format(java.util.Locale.US, "%.1f", mp)} MP" else "",
                            )
                        }
                        if (m.isVideo) {
                            InfoRow(Icons.Outlined.Timer, R.string.duration, formatDuration(m.durationMs))
                            d?.videoInfo?.let { InfoRow(Icons.Outlined.Movie, R.string.info_video, it) }
                        }
                        InfoRow(Icons.Outlined.Storage, R.string.size, Formatter.formatShortFileSize(ctx, m.size))
                        InfoRow(Icons.Outlined.Folder, R.string.folder, m.bucketName, secondary = m.path)
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(icon: ImageVector, label: Int, value: String, secondary: String? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, stringResource(label), Modifier.padding(top = 2.dp).size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(value, style = MaterialTheme.typography.bodyLarge)
            if (secondary != null) Text(secondary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
