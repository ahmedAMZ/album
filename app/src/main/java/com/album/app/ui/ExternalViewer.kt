package com.album.app.ui

import com.album.app.data.MediaActions
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Info
import androidx.compose.foundation.shape.CircleShape
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.os.Environment
import android.os.Build
import android.app.Activity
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
        val path = if (uri.scheme == "file") uri.path else storagePath(uri)
        val id = mediaStoreId(uri) ?: if (path == null && Build.VERSION.SDK_INT >= 29 && DocumentsContract.isDocumentUri(ctx, uri)) {
            runCatching { MediaStore.getMediaUri(ctx, uri)?.lastPathSegment?.toLongOrNull() }.getOrNull()
        } else null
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

/** A file the library does not know (a chat, mail, a file manager): the same page and bars as inside the app. */
@Composable
private fun SingleFileViewer(uri: Uri, name: String, mime: String, isVideo: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var chrome by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val media = remember(uri) {
        val size = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L }
        }.getOrNull() ?: 0L
        // negative id: cannot collide with a library item's saved playback position
        Media(
            id = -(uri.toString().hashCode().toLong() and 0xffffffffL) - 1, uri = uri, name = name, isVideo = isVideo,
            durationMs = 0L, dateTaken = 0L, size = size, width = 0, height = 0, bucketId = 0L, bucketName = "",
            path = if (uri.scheme == "file") uri.path.orEmpty() else "", mime = mime.ifEmpty { if (isVideo) "video/*" else "image/*" }, isFavorite = false,
        )
    }
    // bars of the system hide together with ours, as in the app's viewer
    val view = LocalView.current
    DisposableEffect(chrome) {
        val c = (ctx as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chrome) c?.show(WindowInsetsCompat.Type.systemBars()) else c?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { }
    }
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize()) {
        ViewerPage(
            m = media, settled = true, onTap = { chrome = !chrome }, active = true, chrome = chrome, onControls = { chrome = it },
            onSwipeUp = { info = true }, onDismiss = { onClose() }, rotateEnabled = false, onRotated = { false },
        )
        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)))
                    .statusBarsPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                Text(name, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            }
        }
        AnimatedVisibility(chrome, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Surface(
                Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    BarButton(Icons.Outlined.Share, R.string.share) { runCatching { MediaActions.share(ctx, listOf(media)) } }
                    BarButton(Icons.Outlined.Info, R.string.details) { info = true }
                }
            }
        }
        InfoPanel(info, media) { info = false }
    }
}

/** "primary:DCIM/a.jpg" of the system's file picker as a real path. */
private fun storagePath(uri: Uri): String? {
    if (uri.authority != "com.android.externalstorage.documents") return null
    val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
    if (!id.startsWith("primary:")) return null
    @Suppress("DEPRECATION")
    return Environment.getExternalStorageDirectory().path + "/" + id.substringAfter(':')
}
