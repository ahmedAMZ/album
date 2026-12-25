package com.album.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.album.app.R
import com.album.app.data.Media
import com.album.app.mediaStoreId
import com.album.app.util.ExifUtil
import com.album.app.util.hasMediaPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shows a picture / video another app asked us to open. When it is part of the phone's library the normal viewer is used
 * (swipe through the same folder, edit, share, delete...); otherwise a plain viewer for just that file.
 */
@Composable
fun ExternalViewer(vm: MainViewModel, uri: Uri, name: String, mime: String, isVideo: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var looking by remember { mutableStateOf(true) }
    var request by remember { mutableStateOf<ViewerRequest?>(null) }
    var editing by remember { mutableStateOf<Media?>(null) }

    LaunchedEffect(uri) {
        val id = mediaStoreId(uri)
        val path = if (uri.scheme == "file") uri.path else null
        if (ctx.hasMediaPermission() && (id != null || path != null)) {
            vm.refresh()
            fun same(m: Media) = if (id != null) m.id == id && m.isVideo == isVideo else m.path == path
            val all = withTimeoutOrNull(3000L) { vm.media.first { list -> list.any(::same) } }
            val found = all?.firstOrNull(::same)
            if (all != null && found != null) {
                val ids = all.filter { it.bucketId == found.bucketId }.map { it.id }
                vm.byId.first { it.containsKey(found.id) }
                request = ViewerRequest(ids, ids.indexOf(found.id), "external", false)
            }
        }
        looking = false
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val req = request
        when {
            req != null -> {
                ViewerScreen(
                    vm, req, ready = true, onClose = onClose, onDragClose = { onClose() },
                    onCurrent = {}, onEdit = { editing = it }, editorOpen = editing != null,
                )
                editing?.let { m ->
                    val done = { editing = null; vm.refresh(); Unit }
                    if (m.isVideo) VideoEditorScreen(m, onClose = { editing = null }, onSaved = done)
                    else EditorScreen(m, onClose = { editing = null }, onSaved = done)
                }
            }
            looking -> {
                BackHandler(onBack = onClose)
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            }
            else -> SingleFileViewer(uri, name, mime, isVideo, onClose)
        }
        // "did you know" cards, also above the editors opened from here
        TipHost(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 104.dp))
    }
}

@Composable
private fun SingleFileViewer(uri: Uri, name: String, mime: String, isVideo: Boolean, onClose: () -> Unit) {
    var chrome by remember { mutableStateOf(false) }
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize()) {
        if (isVideo) {
            val media = remember(uri) {
                // negative id: cannot collide with a library item's saved playback position
                Media(
                    id = -(uri.toString().hashCode().toLong() and 0xffffffffL) - 1, uri = uri, name = name, isVideo = true,
                    durationMs = 0L, dateTaken = 0L, size = 0L, width = 0, height = 0, bucketId = 0L, bucketName = "",
                    path = "", mime = mime, isFavorite = false,
                )
            }
            VideoPlayerScreen(media, chrome, { chrome = it }, onInfo = {}, paused = false, onClose = onClose)
        } else {
            ZoomImage(uri) { chrome = !chrome }
        }
        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).statusBarsPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                Text(name, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ZoomImage(uri: Uri, onTap: () -> Unit) {
    val ctx = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val tap by rememberUpdatedState(onTap)
    LaunchedEffect(uri) {
        bitmap = withContext(Dispatchers.IO) { runCatching { ExifUtil.decodeDisplay(ctx, uri, 4096) }.getOrNull() }
        failed = bitmap == null
    }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(uri) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { zoom = if (zoom > 1f) 1f else 2.5f; pan = Offset.Zero },
                )
            }
            .pointerInput(uri) {
                detectTransformGestures { _, drag, factor, _ ->
                    zoom = (zoom * factor).coerceIn(1f, 6f)
                    val mx = size.width * (zoom - 1f) / 2f
                    val my = size.height * (zoom - 1f) / 2f
                    pan = Offset((pan.x + drag.x).coerceIn(-mx, mx), (pan.y + drag.y).coerceIn(-my, my))
                }
            },
    ) {
        val m = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }
        val b = bitmap
        if (b != null) Image(b.asImageBitmap(), null, m, contentScale = ContentScale.Fit)
        else if (failed) AsyncImage(uri, null, m, contentScale = ContentScale.Fit)
    }
}
