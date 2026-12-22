package com.album.app.ui

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.audiofx.LoudnessEnhancer
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.CropRotate
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.roundToInt

private val PanelColor = Color(0xFF1F1F23)
private val EditorBg = Color(0xFF101010)

private enum class Tool { NONE, CROP, SPEED, VOLUME }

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
            var angle by remember { mutableFloatStateOf(0f) }
            var speed by remember { mutableFloatStateOf(1f) }
            var volume by remember { mutableFloatStateOf(1f) }
            var mute by remember { mutableStateOf(false) }

            // what the open tool is currently showing (applied with the check mark, dropped with the cross)
            var tool by remember { mutableStateOf(Tool.NONE) }
            var pRotation by remember { mutableIntStateOf(0) }
            var pMirror by remember { mutableStateOf(false) }
            var pRatio by remember { mutableStateOf<Float?>(null) }
            var pVolume by remember { mutableFloatStateOf(1f) }
            var pAngle by remember { mutableFloatStateOf(0f) }
            var pSpeed by remember { mutableFloatStateOf(1f) }
            var cropTab by remember { mutableIntStateOf(0) }     // 0 = straighten / rotate / mirror, 1 = aspect ratio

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

            // Live speed preview.
            val shownSpeed = if (tool == Tool.SPEED) pSpeed else speed
            LaunchedEffect(shownSpeed) { exo.setPlaybackSpeed(shownSpeed) }

            fun requestClose() {
                when {
                    exportProgress != null -> { transformer[0]?.cancel(); transformer[0] = null; exportProgress = null }
                    tool != Tool.NONE -> tool = Tool.NONE
                    else -> onClose()
                }
            }
            BackHandler { requestClose() }

            fun openTool(t: Tool) {
                pRotation = rotation; pMirror = mirror; pRatio = ratio; pVolume = volume; pAngle = angle; pSpeed = speed
                tool = t
            }
            fun commitTool() {
                when (tool) {
                    Tool.CROP -> {
                        rotation = pRotation
                        mirror = pMirror
                        ratio = pRatio
                        angle = pAngle
                    }
                    Tool.SPEED -> speed = pSpeed
                    Tool.VOLUME -> volume = pVolume
                    Tool.NONE -> Unit
                }
                tool = Tool.NONE
            }

            @Composable
            fun renderToolPanel() {
                when (tool) {
                    Tool.NONE -> Unit
                    Tool.CROP -> {
                        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                            if (cropTab == 0) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    PanelButton(Icons.Outlined.Flip, stringResource(R.string.ve_mirror), pMirror) { pMirror = !pMirror }
                                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("${pAngle.roundToInt()}°", style = MaterialTheme.typography.labelLarge)
                                        AngleDial(pAngle, { pAngle = it })
                                    }
                                    PanelButton(Icons.Outlined.RotateRight, stringResource(R.string.ve_rotate), false) { pRotation = (pRotation + 90) % 360 }
                                }
                            } else {
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    listOf<Pair<Float?, String>>(
                                        null to stringResource(R.string.ve_original), 1f to "1:1", 16f / 9f to "16:9",
                                        9f / 16f to "9:16", 4f / 3f to "4:3", 3f / 4f to "3:4", 5f / 4f to "5:4", 4f / 5f to "4:5",
                                    ).forEach { (rv, label) ->
                                        FilterChip(pRatio == rv, { pRatio = rv }, { Text(label) })
                                    }
                                }
                            }
                            ToolBar(onCancel = { tool = Tool.NONE }, onApply = { commitTool() }) {
                                Surface(shape = CircleShape, color = PanelColor) {
                                    Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TabIcon(Icons.Outlined.CropRotate, stringResource(R.string.ve_straighten), cropTab == 0) { cropTab = 0 }
                                        TabIcon(Icons.Outlined.AspectRatio, stringResource(R.string.ve_aspect), cropTab == 1) { cropTab = 1 }
                                    }
                                }
                            }
                        }
                    }

                    Tool.SPEED -> {
                        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                            Column(Modifier.padding(horizontal = 24.dp)) {
                                Text(
                                    stringResource(R.string.ve_speed_value, if (pSpeed == pSpeed.toInt().toFloat()) pSpeed.toInt().toString() else pSpeed.toString()),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f).forEach { v ->
                                        FilterChip(
                                            pSpeed == v, { pSpeed = v },
                                            { Text(if (v == v.toInt().toFloat()) "${v.toInt()}×" else "$v×") },
                                        )
                                    }
                                }
                                Text(
                                    stringResource(R.string.ve_result_length, formatDuration(((trimEnd - trimStart) / pSpeed).toLong())),
                                    style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.7f),
                                )
                            }
                            ToolActions(stringResource(R.string.ve_tool_speed), onCancel = { tool = Tool.NONE }, onApply = { commitTool() })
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
                            ToolActions(stringResource(R.string.ve_tool_volume), onCancel = { tool = Tool.NONE }, onApply = { commitTool() })
                        }
                    }
                }
            }

            if (tool == Tool.NONE) {
                Column(Modifier.fillMaxSize().background(EditorBg), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
                        Text(stringResource(R.string.ve_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(enabled = exportProgress == null, onClick = {
                            val out = File(ctx.cacheDir, "album-video-${System.currentTimeMillis()}.mp4")
                            val spec = VideoEditSpec(trimStart, trimEnd, rotation, mirror, mute, ratio, vsize.first, vsize.second, volume, angle, speed)
                            exportProgress = 0
                            exo.pause()
                            try {
                                transformer[0] = VideoExport.start(ctx, media.uri, spec, out) { ok ->
                                    scope.launch {
                                        val saved = if (ok && out.exists() && out.length() > 0L) withContext(Dispatchers.IO) {
                                            saveVideoCopy(ctx, out, "Album_${System.currentTimeMillis()}.mp4", media.dateTaken)
                                        } else false
                                        runCatching { out.delete() }
                                        transformer[0] = null
                                        exportProgress = null
                                        if (saved) {
                                            Toast.makeText(ctx, R.string.ve_saved, Toast.LENGTH_SHORT).show()
                                            onSaved()
                                        } else {
                                            Toast.makeText(ctx, R.string.ve_failed, Toast.LENGTH_LONG).show()
                                            exo.play()
                                        }
                                    }
                                }
                            } catch (_: Throwable) {
                                transformer[0] = null
                                exportProgress = null
                                Toast.makeText(ctx, R.string.ve_failed, Toast.LENGTH_LONG).show()
                                exo.play()
                            }
                        }) { Text(stringResource(R.string.save)) }
                    }
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp).clip(RoundedCornerShape(16.dp)).clipToBounds()
                            .graphicsLayer { rotationZ = rotation.toFloat() + angle; scaleX = if (mirror) -1f else 1f },
                        factory = { viewContext -> PlayerView(viewContext).apply {
                            player = exo; useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        } },
                        update = { it.player = exo }
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        IconButton(onClick = { if (exo.isPlaying) exo.pause() else exo.play() }) {
                            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null)
                        }
                        Text(formatDuration(pos), style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = pos.coerceIn(0L, dur.coerceAtLeast(1L)).toFloat(),
                            modifier = Modifier.weight(1f),
                            onValueChange = { exo.seekTo(it.toLong()) },
                            valueRange = 0f..dur.coerceAtLeast(1L).toFloat()
                        )
                        Text(formatDuration(dur), style = MaterialTheme.typography.labelMedium)
                    }
                    TrimTimeline(thumbs, dur, trimStart, trimEnd, pos,
                        onRange = { a, b, _ -> trimStart = a; trimEnd = b; exo.seekTo(a) },
                        onSeek = { exo.seekTo(it) }, modifier = Modifier.padding(horizontal = 12.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToolTile(Icons.Outlined.CropRotate, stringResource(R.string.ve_crop)) { openTool(Tool.CROP) }
                        ToolTile(Icons.Outlined.Speed, stringResource(R.string.ve_tool_speed)) { openTool(Tool.SPEED) }
                        ToolTile(Icons.Outlined.VolumeUp, stringResource(R.string.ve_tool_volume)) { openTool(Tool.VOLUME) }
                    }
                }
            } else {
                renderToolPanel()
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
    ToolBar(onCancel, onApply) {
        Text(title, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
    }
}

/** Cross on the left, check on the right, whatever [center] shows in the middle. */
@Composable
private fun ToolBar(onCancel: () -> Unit, onApply: () -> Unit, center: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(onClick = onCancel, shape = CircleShape, color = PanelColor, modifier = Modifier.weight(1f).height(52.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Close, null) }
        }
        Box(Modifier.weight(1.4f), contentAlignment = Alignment.Center) { center() }
        Surface(onClick = onApply, shape = CircleShape, color = Color(0xFFD0BCFF), contentColor = Color(0xFF1B1530), modifier = Modifier.weight(1f).height(52.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Check, null) }
        }
    }
}

@Composable
private fun TabIcon(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape)
            .background(if (selected) Color(0xFFD0BCFF) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Icon(icon, label, tint = if (selected) Color(0xFF1B1530) else Color.White)
    }
}

/** A ruler you drag sideways to turn the picture a little (-45 to +45 degrees); it clicks to 0 near the middle. */
@Composable
private fun AngleDial(value: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    val cur by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val pxPerDeg = with(LocalDensity.current) { 6.dp.toPx() }
    var raw by remember { mutableFloatStateOf(value) }
    Canvas(
        modifier.fillMaxWidth().height(44.dp)
            .clip(RoundedCornerShape(18.dp)).background(PanelColor)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragStart = { raw = cur }) { c, dx ->
                    c.consume()
                    raw = (raw - dx / pxPerDeg).coerceIn(-45f, 45f)
                    change(if (abs(raw) < 0.7f) 0f else raw)
                }
            },
    ) {
        val cx = size.width / 2f
        for (k in -15..15) {
            val x = cx + (k * 3f - cur) * pxPerDeg
            if (x < 0f || x > size.width) continue
            val tall = k % 5 == 0
            drawLine(
                Color.White.copy(alpha = if (tall) 0.85f else 0.4f),
                Offset(x, size.height * (if (tall) 0.26f else 0.36f)), Offset(x, size.height * (if (tall) 0.74f else 0.64f)),
                strokeWidth = 2f,
            )
        }
        drawLine(Color.White, Offset(cx, 5f), Offset(cx, size.height - 5f), strokeWidth = 4f, cap = StrokeCap.Round)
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
