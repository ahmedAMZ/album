package com.album.app.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.album.app.R
import com.album.app.data.Media
import com.album.app.data.MediaActions
import com.album.app.util.formatDuration
import com.album.app.util.rememberIntentSenderLauncher
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(vm: MainViewModel, req: ViewerRequest, onClose: () -> Unit, onPlay: (Media) -> Unit, onEdit: (Media) -> Unit) {
    val ctx = LocalContext.current
    val byId by vm.byId.collectAsStateWithLifecycle()
    val items = remember(byId, req) { req.ids.mapNotNull { byId[it] } }
    BackHandler(onBack = onClose)

    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }

    val pager = rememberPagerState(initialPage = req.index.coerceIn(0, items.lastIndex)) { items.size }
    var chrome by remember { mutableStateOf(true) }
    var info by remember { mutableStateOf(false) }
    val cur = items[pager.currentPage.coerceIn(0, items.lastIndex)]
    val launchSender = rememberIntentSenderLauncher { vm.refresh() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pager, modifier = Modifier.fillMaxSize(), pageSpacing = 12.dp,
            key = { items[it].id },
        ) { i ->
            val m = items[i]
            ViewerPage(
                m = m, sharedKey = "${req.origin}-${m.id}",
                onTap = { chrome = !chrome }, onPlay = { onPlay(m) },
                onSwipeUp = { info = true }, onDismiss = onClose,
            )
        }

        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)))
                    .statusBarsPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                Text(cur.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            }
        }

        AnimatedVisibility(
            chrome, Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
        ) {
            Surface(
                Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (req.trash) {
                        BarButton(Icons.Outlined.Restore, R.string.restore) { launchSender(MediaActions.trash(ctx, listOf(cur), false)) }
                        BarButton(Icons.Outlined.DeleteForever, R.string.delete_forever) { launchSender(MediaActions.deleteForever(ctx, listOf(cur))) }
                    } else {
                        BarButton(Icons.Outlined.Share, R.string.share) { MediaActions.share(ctx, listOf(cur)) }
                        BarButton(if (cur.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, R.string.favorite) {
                            launchSender(MediaActions.favorite(ctx, listOf(cur), !cur.isFavorite))
                        }
                        if (!cur.isVideo) BarButton(Icons.Outlined.Edit, R.string.edit) { onEdit(cur) }
                        BarButton(Icons.Outlined.Delete, R.string.delete) { launchSender(MediaActions.trash(ctx, listOf(cur), true)) }
                        BarButton(Icons.Outlined.Info, R.string.details) { info = true }
                    }
                }
            }
        }
    }

    if (info) InfoSheet(cur) { info = false }
}

@Composable
private fun BarButton(icon: ImageVector, label: Int, onClick: () -> Unit) {
    IconButton(onClick) { Icon(icon, stringResource(label)) }
}

@Composable
private fun ViewerPage(
    m: Media, sharedKey: String, onTap: () -> Unit, onPlay: () -> Unit, onSwipeUp: () -> Unit, onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var dragY by remember { mutableFloatStateOf(0f) }

    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(m.id) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (!m.isVideo) {
                            if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                        }
                    },
                )
            }
            .pointerInput(m.id) {
                if (m.isVideo) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.size > 1 || scale > 1f) {
                            val z = ev.calculateZoom()
                            val p = ev.calculatePan()
                            scale = (scale * z).coerceIn(1f, 5f)
                            val maxX = size.width * (scale - 1) / 2
                            val maxY = size.height * (scale - 1) / 2
                            offset = if (scale <= 1f) Offset.Zero else Offset(
                                (offset.x + p.x).coerceIn(-maxX, maxX),
                                (offset.y + p.y).coerceIn(-maxY, maxY),
                            )
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            }
            .pointerInput(scale > 1f) {
                if (scale > 1f) return@pointerInput
                detectVerticalDragGestures(
                    onDragEnd = {
                        val y = dragY
                        when {
                            y < -120f -> onSwipeUp()
                            y > 220f -> { onDismiss(); return@detectVerticalDragGestures }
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
                Modifier.offset { IntOffset(0, (dragY * 0.6f).roundToInt()) }.sharedMedia(sharedKey).fillMaxSize(),
                ContentScale.Fit,
            )
            Surface(
                onClick = onPlay, shape = CircleShape, color = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.Center).size(72.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, stringResource(R.string.play), Modifier.padding(16.dp), tint = Color.White)
            }
            Text(
                formatDuration(m.durationMs), color = Color.White,
                modifier = Modifier.align(Alignment.Center).padding(top = 110.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        } else {
            val req = remember(m.uri) {
                ImageRequest.Builder(ctx).data(m.uri).size(2048)
                    .placeholderMemoryCacheKey("thumb:${m.uri}:256").crossfade(true).build()
            }
            AsyncImage(
                model = req, contentDescription = m.name, contentScale = ContentScale.Fit,
                modifier = Modifier
                    .offset { IntOffset(0, (dragY * 0.6f).roundToInt()) }
                    .sharedMedia(sharedKey)
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale; scaleY = scale
                        translationX = offset.x; translationY = offset.y
                    },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoSheet(m: Media, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.details), style = MaterialTheme.typography.titleLarge)
            InfoRow(R.string.name, m.name)
            InfoRow(R.string.date, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(m.dateTaken)))
            InfoRow(R.string.size, Formatter.formatShortFileSize(ctx, m.size))
            if (m.width > 0) InfoRow(R.string.dimensions, "${m.width} × ${m.height}")
            if (m.isVideo) InfoRow(R.string.duration, formatDuration(m.durationMs))
            InfoRow(R.string.folder, m.bucketName)
            InfoRow(R.string.path, m.path)
        }
    }
}

@Composable
private fun InfoRow(label: Int, value: String) {
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
