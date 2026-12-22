package com.album.app.ui

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.audiofx.LoudnessEnhancer
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.CropRotate
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Transformer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.album.app.R
import com.album.app.data.Media
import com.album.app.util.VideoEditSpec
import com.album.app.util.VideoExport
import com.album.app.util.formatDuration
import com.album.app.util.saveJpeg
import com.album.app.util.saveVideoCopy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.log10
import kotlin.math.roundToInt

private val PanelColor = Color(0xFF1F1F23)
private val EditorBg = Color(0xFF101010)

private enum class Tool { NONE, CROP, VOLUME }

private class VideoEditorApp(val label: String, val icon: ImageBitmap?, val pkg: String, val cls: String)

/** Video-editing apps installed on the phone (ACTION_EDIT), excluding Album itself. */
private fun queryVideoEditors(ctx: Context, m: Media): List<VideoEditorApp> {
    val pm = ctx.packageManager
    val i = Intent(Intent.ACTION_EDIT).setDataAndType(m.uri, "video/*")
    return try {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(i, 0)
            .filter { it.activityInfo.packageName != ctx.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { r ->
                val icon = try { r.loadIcon(pm).toBitmap(96, 96).asImageBitmap() } catch (_: Throwable) { null }
                VideoEditorApp(r.loadLabel(pm).toString(), icon, r.activityInfo.packageName, r.activityInfo.name)
            }
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * Video editor (stage 1): trim on a thumbnail timeline, crop (aspect ratio / rotate / mirror) and volume (mute, quieter,
 * louder). Exported as a NEW video - the original is untouched and the copy keeps the original capture date.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoEditorScreen(media: Media, onClose: () -> Unit, onSaved: () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(), typography = MaterialTheme.typography) {
        Surface(Modifier.fillMaxSize(), color = EditorBg, contentColor = Color.White) {
            val ctx = LocalContext.current
            val scope = rememberCoroutineScope()

            val exo = remember {
                ExoPlayer.Builder(ctx).build().apply {
                    setMediaItem(MediaItem.fromUri(media.uri))
                    prepare()
                    playWhenReady = true
                }
            }
            val transformer = remember { arrayOfNulls<Transformer>(1) }
            val enhancer = remember { arrayOfNulls<LoudnessEnhancer>(1) }
            DisposableEffect(Unit) {
                onDispose {
                    exo.release()
                    transformer[0]?.cancel()
                    runCatching { enhancer[0]?.release() }
                }
            }

            var dur by remember { mutableLongStateOf(media.durationMs.coerceAtLeast(1000L)) }
            var trimStart by remember { mutableLongStateOf(0L) }
            var trimEnd by remember { mutableLongStateOf(dur) }
            var pos by remember { mutableLongStateOf(0L) }

            // what is applied
            var rotation by remember { mutableIntStateOf(0) }
            var mirror by remember { mutableStateOf(false) }
            var ratio by remember { mutableStateOf<Float?>(null) }
            var volume by remember { mutableFloatStateOf(1f) }
            var mute by remember { mutableStateOf(false) }

            // what the open tool is currently showing (applied with the check mark, dropped with the cross)
            var tool by remember { mutableStateOf(Tool.NONE) }
            var pRotation by remember { mutableIntStateOf(0) }
            var pMirror by remember { mutableStateOf(false) }
            var pRatio by remember { mutableStateOf<Float?>(null) }
            var pVolume by remember { mutableFloatStateOf(1f) }

            var playing by remember { mutableStateOf(true) }
            var exportProgress by remember { mutableStateOf<Int?>(null) }   // null = not exporting
            var box by remember { mutableStateOf(IntSize.Zero) }
            var vsize by remember { mutableStateOf(0 to 0) }
            var thumbs by remember { mutableStateOf<List<ImageBitmap?>>(emptyList()) }

            LaunchedEffect(Unit) { vsize = withContext(Dispatchers.IO) { VideoExport.videoSize(ctx, media.uri) } }
            DisposableEffect(exo) {
                val l = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY && exo.duration > 0 && exo.duration != dur) {
                            val keepAll = trimStart == 0L && trimEnd == dur
                            dur = exo.duration
                            if (keepAll) trimEnd = dur
                        }
                    }
                }
                exo.addListener(l)
                onDispose { exo.removeListener(l) }
            }

            // Thumbnails for the timeline.
            LaunchedEffect(vsize, dur) {
                if (vsize.first <= 0 || vsize.second <= 0) return@LaunchedEffect
                thumbs = withContext(Dispatchers.IO) {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(ctx, media.uri)
                        val h = 144
                        val w = (h * vsize.first / vsize.second.toFloat()).roundToInt().coerceIn(48, 288)
                        val n = 8
                        List(n) { i ->
                            val t = (((i + 0.5f) / n) * dur).toLong() * 1000
                            runCatching {
                                r.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)?.asImageBitmap()
                            }.getOrNull()
                        }
                    } catch (_: Throwable) {
                        emptyList()
                    } finally {
                        try { r.release() } catch (_: Exception) {}
                    }
                }
            }

            // Loop inside the chosen part only, and keep the play head up to date.
            LaunchedEffect(exo) {
                while (true) {
                    val p = exo.currentPosition
                    pos = p
                    if (exo.playbackState == Player.STATE_ENDED || p >= trimEnd - 40 || p < trimStart - 400) {
                        exo.seekTo(trimStart)
                        if (exo.playbackState == Player.STATE_ENDED) exo.play()
                    }
                    delay(50)
                }
            }
            LaunchedEffect(exportProgress != null) {
                while (exportProgress != null) {
                    transformer[0]?.let { t -> exportProgress = VideoExport.progress(t).coerceAtLeast(0) }
                    delay(250)
                }
            }

            // Live volume preview. The player itself cannot go above 100%, so the extra is added with a loudness enhancer.
            val shownVolume = if (mute) 0f else if (tool == Tool.VOLUME) pVolume else volume
            LaunchedEffect(shownVolume, playing) {
                exo.volume = shownVolume.coerceAtMost(1f)
                runCatching {
                    val boostDb = if (shownVolume > 1f) 20f * log10(shownVolume) else 0f
                    if (enhancer[0] == null && exo.audioSessionId != 0) enhancer[0] = LoudnessEnhancer(exo.audioSessionId)
                    enhancer[0]?.setTargetGain((boostDb * 100).toInt())
                    enhancer[0]?.enabled = boostDb > 0f
                }
            }

            fun requestClose() {
                when {
                    exportProgress != null -> { transformer[0]?.cancel(); transformer[0] = null; exportProgress = null }
                    tool != Tool.NONE -> tool = Tool.NONE
                    else -> onClose()
                }
            }
            BackHandler { requestClose() }

            fun openTool(t: Tool) {
                pRotation = rotation; pMirror = mirror; pRatio = ratio; pVolume = volume
                tool = t
            }
            fun applyTool() {
                when (tool) {
                    Tool.CROP -> { rotation = pRotation; mirror = pMirror; ratio = pRatio }
                    Tool.VOLUME -> volume = pVolume
                    Tool.NONE -> {}
                }
                tool = Tool.NONE
            }

            fun captureFrame() {
                val t = exo.currentPosition
                scope.launch(Dispatchers.IO) {
                    val ok = runCatching {
                        val r = MediaMetadataRetriever()
                        try {
                            r.setDataSource(ctx, media.uri)
                            val bmp = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                            if (bmp != null) saveJpeg(ctx, bmp, "Album_${System.currentTimeMillis()}.jpg")
                            bmp != null
                        } finally { r.release() }
                    }.getOrDefault(false)
                    if (ok) withContext(Dispatchers.Main) { Toast.makeText(ctx, R.string.ve_frame_saved, Toast.LENGTH_SHORT).show() }
                }
            }

            fun save() {
                exo.pause()
                val out = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
                val spec = VideoEditSpec(
                    trimStart, trimEnd, rotation, mirror, mute, ratio, vsize.first, vsize.second, volume = volume,
                )
                exportProgress = 0
                try {
                    transformer[0] = VideoExport.start(ctx, media.uri, spec, out) { ok ->
                        transformer[0] = null
                        scope.launch {
                            val saved = ok && withContext(Dispatchers.IO) {
                                saveVideoCopy(ctx, out, media.name.substringBeforeLast('.') + "_edited.mp4", media.dateTaken)
                            }
                            out.delete()
                            exportProgress = null
                            if (saved) {
                                Toast.makeText(ctx, R.string.ve_saved, Toast.LENGTH_SHORT).show()
                                onSaved()
                            } else {
                                Toast.makeText(ctx, R.string.ve_failed, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                } catch (_: Throwable) {
                    exportProgress = null
                    Toast.makeText(ctx, R.string.ve_failed, Toast.LENGTH_LONG).show()
                }
            }

            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                // ---- top bar ----
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton({ requestClose() }) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                    Spacer(Modifier.weight(1f))
                    Button(
                        { save() }, enabled = exportProgress == null && tool == Tool.NONE,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD0BCFF), contentColor = Color(0xFF1B1530)),
                    ) { Text(stringResource(R.string.save)) }
                }

                // ---- preview (rotation / mirror / crop are shown live) ----
                val showRotation = if (tool == Tool.CROP) pRotation else rotation
                val showMirror = if (tool == Tool.CROP) pMirror else mirror
                val showRatio = if (tool == Tool.CROP) pRatio else ratio
                Box(
                    Modifier.weight(1f).fillMaxWidth().onSizeChanged { box = it },
                    contentAlignment = Alignment.Center,
                ) {
                    val fit = if (showRotation % 180 != 0 && box.width > 0 && box.height > 0)
                        minOf(box.width.toFloat() / box.height, box.height.toFloat() / box.width) else 1f
                    Box(
                        (if (showRatio != null) Modifier.aspectRatio(showRatio) else Modifier.fillMaxSize())
                            .graphicsLayer {
                                rotationZ = showRotation.toFloat()
                                scaleX = fit * (if (showMirror) -1f else 1f)
                                scaleY = fit
                            }
                            .clip(RectangleShape)
                            .clickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                            ) { if (exo.isPlaying) exo.pause() else exo.play() },
                    ) {
                        AndroidView(
                            factory = { c ->
                                PlayerView(c).apply {
                                    useController = false
                                    setShutterBackgroundColor(0)
                                    player = exo
                                }
                            },
                            update = { it.resizeMode = if (showRatio != null) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                // ---- play / frame capture + time / mute ----
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton({ if (exo.isPlaying) exo.pause() else exo.play() }) {
                        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null, Modifier.size(28.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    Surface(onClick = { captureFrame() }, shape = CircleShape, color = PanelColor) {
                        Row(
                            Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Filled.PhotoCamera, null, Modifier.size(22.dp))
                            Text(
                                formatDuration(pos.coerceIn(0L, dur)),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                "/ " + formatDuration(dur),
                                style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.6f),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton({ mute = !mute }) {
                        Icon(if (mute) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp, null, Modifier.size(26.dp))
                    }
                }

                // ---- trim timeline ----
                TrimTimeline(
                    thumbs = thumbs, dur = dur, start = trimStart, end = trimEnd, pos = pos,
                    onRange = { s, e, startMoved ->
                        trimStart = s; trimEnd = e
                        exo.seekTo(if (startMoved) s else (e - 600L).coerceAtLeast(s))
                    },
                    onSeek = { exo.seekTo(it) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )

                // ---- tools ----
                when (tool) {
                    Tool.NONE -> {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ToolTile(Icons.Outlined.CropRotate, stringResource(R.string.ve_tool_crop)) { openTool(Tool.CROP) }
                            ToolTile(Icons.Outlined.VolumeUp, stringResource(R.string.ve_tool_volume)) { openTool(Tool.VOLUME) }
                        }
                        // Other video editors installed on the phone.
                        val editors = remember(media.id) { queryVideoEditors(ctx, media) }
                        if (editors.isNotEmpty()) {
                            Text(
                                stringResource(R.string.ve_other_apps), Modifier.padding(start = 16.dp),
                                style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.7f),
                            )
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                editors.forEach { e ->
                                    Column(
                                        Modifier.clickable {
                                            exo.pause()
                                            val i = Intent(Intent.ACTION_EDIT).setDataAndType(media.uri, "video/*")
                                                .setClassName(e.pkg, e.cls)
                                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                            try { ctx.startActivity(i) } catch (_: Exception) {
                                                Toast.makeText(ctx, R.string.no_editor, Toast.LENGTH_SHORT).show()
                                            }
                                        }.padding(horizontal = 10.dp, vertical = 6.dp).widthIn(max = 72.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        if (e.icon != null) Image(e.icon, e.label, Modifier.size(32.dp)) else Icon(Icons.Outlined.Edit, null)
                                        Text(e.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = Color.White.copy(alpha = 0.75f))
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    Tool.CROP -> {
                        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                PanelButton(Icons.Outlined.Flip, stringResource(R.string.ve_mirror), pMirror) { pMirror = !pMirror }
                                Row(
                                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    listOf<Pair<Float?, String>>(
                                        null to stringResource(R.string.ve_original), 1f to "1:1", 16f / 9f to "16:9",
                                        9f / 16f to "9:16", 4f / 5f to "4:5", 3f / 4f to "3:4",
                                    ).forEach { (rv, label) ->
                                        FilterChip(pRatio == rv, { pRatio = rv }, { Text(label) })
                                    }
                                }
                                PanelButton(Icons.Outlined.RotateRight, stringResource(R.string.ve_rotate), false) { pRotation = (pRotation + 90) % 360 }
                            }
                            ToolActions(stringResource(R.string.ve_tool_crop), onCancel = { tool = Tool.NONE }, onApply = { applyTool() })
                        }
                    }

                    Tool.VOLUME -> {
                        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                            Column(Modifier.padding(horizontal = 24.dp)) {
                                Text(
                                    stringResource(R.string.ve_volume_value, (pVolume * 100).roundToInt()),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Slider(value = pVolume, onValueChange = { pVolume = (it * 20).roundToInt() / 20f }, valueRange = 0f..2f)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        stringResource(R.string.ve_volume_hint), Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f),
                                    )
                                    TextButton({ pVolume = 1f }) { Text(stringResource(R.string.ve_reset)) }
                                }
                            }
                            ToolActions(stringResource(R.string.ve_tool_volume), onCancel = { tool = Tool.NONE }, onApply = { applyTool() })
                        }
                    }
                }
            }

            exportProgress?.let { p ->
                AlertDialog(
                    onDismissRequest = {},
                    title = { Text(stringResource(R.string.ve_saving, p)) },
                    text = { LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth()) },
                    confirmButton = { TextButton({ requestClose() }) { Text(stringResource(R.string.cancel)) } },
                )
            }
        }
    }
}

@Composable
private fun ToolTile(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(18.dp), color = PanelColor) {
        Column(
            Modifier.width(92.dp).padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, Modifier.size(28.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun PanelButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(18.dp),
        color = if (active) Color(0xFF4F378B) else PanelColor,
    ) {
        Column(Modifier.size(width = 68.dp, height = 60.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, label, Modifier.size(24.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}

/** The cross / title / check row at the bottom of an open tool. */
@Composable
private fun ToolActions(title: String, onCancel: () -> Unit, onApply: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(onClick = onCancel, shape = CircleShape, color = PanelColor, modifier = Modifier.weight(1f).height(52.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Close, null) }
        }
        Text(title, Modifier.weight(1.2f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        Surface(onClick = onApply, shape = CircleShape, color = Color(0xFFD0BCFF), contentColor = Color(0xFF1B1530), modifier = Modifier.weight(1f).height(52.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Check, null) }
        }
    }
}

/**
 * The strip under the video: thumbnails of the video inside a rounded frame, two handles that trim the start and the end,
 * the play head, and tap / drag anywhere on the thumbnails to move the play head.
 */
@Composable
private fun TrimTimeline(
    thumbs: List<ImageBitmap?>, dur: Long, start: Long, end: Long, pos: Long,
    onRange: (Long, Long, Boolean) -> Unit, onSeek: (Long) -> Unit, modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val handleW = 22.dp
    val minLen = 500L
    BoxWithConstraints(modifier.fillMaxWidth().height(68.dp)) {
        val totalPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { handleW.toPx() }
        val trackPx = (totalPx - 2 * hPx).coerceAtLeast(1f)
        val safeDur = dur.coerceAtLeast(1L)
        fun xOf(ms: Long) = hPx + trackPx * (ms.toFloat() / safeDur)

        val curStart by rememberUpdatedState(start)
        val curEnd by rememberUpdatedState(end)
        val curDur by rememberUpdatedState(safeDur)
        val curTrack by rememberUpdatedState(trackPx)
        val curRange by rememberUpdatedState(onRange)
        val curSeek by rememberUpdatedState(onSeek)
        val curHandle by rememberUpdatedState(hPx)

        fun seekAt(x: Float) {
            val ms = (((x - curHandle) / curTrack) * curDur).toLong().coerceIn(curStart, curEnd)
            curSeek(ms)
        }

        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)).background(Color.White)) {
            // thumbnails
            Row(Modifier.padding(horizontal = handleW, vertical = 4.dp).fillMaxSize()) {
                thumbs.forEach { t ->
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        if (t != null) Image(t, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
            }
            // dim everything outside the kept part
            Box(
                Modifier.offset { IntOffset(hPx.roundToInt(), 0) }
                    .width(with(density) { (xOf(start) - hPx).coerceAtLeast(0f).toDp() })
                    .fillMaxHeight().background(Color.Black.copy(alpha = 0.6f)),
            )
            Box(
                Modifier.offset { IntOffset(xOf(end).roundToInt(), 0) }
                    .width(with(density) { (hPx + trackPx - xOf(end)).coerceAtLeast(0f).toDp() })
                    .fillMaxHeight().background(Color.Black.copy(alpha = 0.6f)),
            )
            // tap / drag to move the play head
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { o -> seekAt(o.x) } }
                    .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> change.consume(); seekAt(change.position.x) } },
            )
            // play head
            if (pos in start..end) {
                Box(
                    Modifier.offset { IntOffset((xOf(pos) - with(density) { 1.5.dp.toPx() }).roundToInt(), 0) }
                        .width(3.dp).fillMaxHeight().background(Color(0xFF6750A4)),
                )
            }
            // start handle
            Box(
                Modifier.offset { IntOffset((xOf(start) - hPx).roundToInt(), 0) }
                    .width(handleW).fillMaxHeight()
                    .background(Color.White, RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp))
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { change, dx ->
                            change.consume()
                            val d = (dx / curTrack * curDur).toLong()
                            val ns = (curStart + d).coerceIn(0L, curEnd - minLen)
                            curRange(ns, curEnd, true)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(width = 4.dp, height = 30.dp).background(Color(0xFF3C3C3E), CircleShape)) }
            // end handle
            Box(
                Modifier.offset { IntOffset(xOf(end).roundToInt(), 0) }
                    .width(handleW).fillMaxHeight()
                    .background(Color.White, RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp))
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { change, dx ->
                            change.consume()
                            val d = (dx / curTrack * curDur).toLong()
                            val ne = (curEnd + d).coerceIn(curStart + minLen, curDur)
                            curRange(curStart, ne, false)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(width = 4.dp, height = 30.dp).background(Color(0xFF3C3C3E), CircleShape)) }
        }
    }
}
