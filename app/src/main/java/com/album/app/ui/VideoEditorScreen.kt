package com.album.app.ui

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropRotate
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhotoFilter
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Transformer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.album.app.R
import com.album.app.data.Media
import com.album.app.util.MutableRgbMatrix
import com.album.app.util.VideoColor
import com.album.app.util.VideoEdits
import com.album.app.util.VideoExport
import com.album.app.util.formatDuration
import com.album.app.util.saveVideoCopy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

private enum class VTool { Crop, Adjust, Filters, Effects, Audio, Speed }

private val PanelBg = Color(0xFF1C1C1E)

/**
 * Video editor in the style of the Google Photos one: a trim strip with frames, a row of tools
 * (quick fix, crop / rotate / mirror, adjust, filters, effects, sound, speed) and a panel for each tool
 * with cancel / apply. The result is saved as a NEW video that keeps the original capture date.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoEditorScreen(media: Media, onClose: () -> Unit, onSaved: () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(), typography = MaterialTheme.typography) {
        Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
            val ctx = LocalContext.current
            val scope = rememberCoroutineScope()
            val density = LocalDensity.current

            // Keep one effect instance for the lifetime of the player. Replacing the effects
            // list for every slider tick forces Media3 to rebuild its GL processing chain and
            // can stall playback. Only the matrix data is changed while the video is running.
            val liveColorMatrix = remember { MutableRgbMatrix() }
            val exo = remember {
                ExoPlayer.Builder(ctx).build().apply {
                    setVideoEffects(listOf<Effect>(liveColorMatrix))
                    setMediaItem(MediaItem.fromUri(media.uri))
                    prepare()
                    playWhenReady = true
                }
            }
            val transformer = remember { arrayOfNulls<Transformer>(1) }
            DisposableEffect(Unit) {
                onDispose {
                    exo.release()
                    transformer[0]?.cancel()
                }
            }

            var dur by remember { mutableLongStateOf(media.durationMs.coerceAtLeast(1000L)) }
            var ed by remember { mutableStateOf(VideoEdits(endMs = media.durationMs.coerceAtLeast(1000L))) }
            var tool by remember { mutableStateOf<VTool?>(null) }
            var snapshot by remember { mutableStateOf(ed) }
            var playing by remember { mutableStateOf(true) }
            var pos by remember { mutableLongStateOf(0L) }
            var frames by remember { mutableStateOf<List<ImageBitmap?>>(emptyList()) }
            var exportProgress by remember { mutableStateOf<Int?>(null) }
            val latest by rememberUpdatedState(ed)

            LaunchedEffect(Unit) {
                val size = withContext(Dispatchers.IO) { VideoExport.videoSize(ctx, media.uri) }
                ed = ed.copy(srcW = size.first, srcH = size.second)
                val aspect = if (size.first > 0 && size.second > 0) size.first.toFloat() / size.second else 1f
                val fh = 128
                val fw = (fh * aspect).roundToInt().coerceIn(64, 256)
                val list = withContext(Dispatchers.IO) { VideoExport.filmstrip(ctx, media.uri, dur, 8, fw, fh) }
                frames = list.map { it?.asImageBitmap() }
            }
            DisposableEffect(exo) {
                val l = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY && exo.duration > 0 && exo.duration != dur) {
                            val keepAll = ed.startMs == 0L && ed.endMs >= dur
                            dur = exo.duration
                            if (keepAll) ed = ed.copy(endMs = dur)
                        }
                    }
                }
                exo.addListener(l)
                onDispose { exo.removeListener(l) }
            }
            // Loop inside the chosen part only; keep the playhead up to date.
            LaunchedEffect(exo) {
                while (true) {
                    val p = exo.currentPosition
                    pos = p
                    val s = latest.startMs
                    val en = latest.endMs
                    if (exo.playbackState == Player.STATE_ENDED || p >= en - 40 || p < s - 400) {
                        exo.seekTo(s)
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
            // Live playback uses one stable Media3 effect instance. A paused SurfaceView may
            // retain its previously rendered buffer even after the matrix changes; seeking to
            // the exact same timestamp is not guaranteed to request another frame. Therefore,
            // while paused, render the current source frame into a Compose Image and apply the
            // same colour matrix there. Playback continues to use the Media3 GL effect.
            val gl = VideoColor.glMatrix(ed)
            val glKey = gl?.contentHashCode() ?: 0
            LaunchedEffect(glKey) {
                liveColorMatrix.update(gl)
            }
            var pausedPreview by remember(media.uri) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(playing, pos, glKey, media.uri) {
                if (!playing && exo.playbackState == Player.STATE_READY) {
                    // Avoid extracting a frame for every rapid slider event; the latest state wins.
                    delay(45)
                    val frame = withContext(Dispatchers.IO) {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(ctx, media.uri)
                            retriever.getFrameAtTime(
                                pos.coerceAtLeast(0L) * 1000L,
                                MediaMetadataRetriever.OPTION_CLOSEST,
                            )?.asImageBitmap()
                        } catch (_: Throwable) {
                            null
                        } finally {
                            try { retriever.release() } catch (_: Throwable) { }
                        }
                    }
                    if (!playing) pausedPreview = frame
                } else {
                    pausedPreview = null
                }
            }
            val pausedColorFilter = remember(glKey) {
                gl?.let { m ->
                    // Convert Media3's column-major 4x4 matrix to Compose's row-major 4x5 matrix.
                    val cm = floatArrayOf(
                        m[0], m[4], m[8],  m[12], 0f,
                        m[1], m[5], m[9],  m[13], 0f,
                        m[2], m[6], m[10], m[14], 0f,
                        m[3], m[7], m[11], m[15], 0f,
                    )
                    ColorFilter.colorMatrix(ColorMatrix(cm))
                }
            }
            LaunchedEffect(ed.speed) { exo.setPlaybackSpeed(ed.speed) }
            LaunchedEffect(ed.mute, ed.volume) { exo.volume = if (ed.mute) 0f else min(1f, ed.volume) }

            fun openTool(t: VTool) { snapshot = ed; tool = t }
            fun cancelTool() { ed = snapshot; tool = null }
            fun applyTool() { tool = null }

            fun requestClose() {
                if (exportProgress != null) {
                    transformer[0]?.cancel(); transformer[0] = null; exportProgress = null
                } else if (tool != null) cancelTool()
                else onClose()
            }
            BackHandler { requestClose() }

            fun save() {
                exo.pause()
                val out = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
                exportProgress = 0
                try {
                    transformer[0] = VideoExport.start(ctx, media.uri, ed, out) { ok ->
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
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton({ requestClose() }) { Icon(Icons.Outlined.Close, stringResource(R.string.close)) }
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier.clip(RoundedCornerShape(24.dp))
                            .background(if (exportProgress == null && tool == null) Color(0xFF2B2D33) else PanelBg)
                            .clickable(enabled = exportProgress == null && tool == null) { save() }
                            .padding(horizontal = 28.dp, vertical = 12.dp),
                    ) {
                        Text(
                            stringResource(R.string.save), style = MaterialTheme.typography.titleMedium,
                            color = if (tool == null) Color.White else Color.White.copy(alpha = 0.4f),
                        )
                    }
                }

                // ---- preview: rotation, mirror and crop are shown live ----
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val aw = constraints.maxWidth.toFloat()
                    val ah = constraints.maxHeight.toFloat()
                    val w = if (ed.srcW > 0) ed.srcW else 16
                    val h = if (ed.srcH > 0) ed.srcH else 9
                    val rw = (if (ed.oddTurn) h else w).toFloat()
                    val rh = (if (ed.oddTurn) w else h).toFloat()
                    val aspect = ed.ratio ?: (rw / rh)
                    var cw = aw
                    var ch = cw / aspect
                    if (ch > ah) { ch = ah; cw = ch * aspect }
                    val q = min(cw / rw, ch / rh)
                    val dw = w * q
                    val dh = h * q
                    val k = max(cw / (rw * q), ch / (rh * q))
                    with(density) {
                        Box(
                            Modifier.size(cw.toDp(), ch.toDp()).clip(RectangleShape)
                                .then(if (tool == VTool.Crop) Modifier.border(2.dp, Color.White) else Modifier)
                                .clickable(
                                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                    indication = null,
                                ) { if (exo.isPlaying) exo.pause() else exo.play() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.requiredSize(dw.toDp(), dh.toDp()).graphicsLayer {
                                    rotationZ = ed.rotation.toFloat()
                                    scaleX = k * ed.flipX
                                    scaleY = k * ed.flipY
                                },
                            ) {
                                AndroidView(
                                    factory = { c ->
                                        PlayerView(c).apply {
                                            useController = false
                                            setShutterBackgroundColor(0)
                                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                            player = exo
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                                // This overlay is the authoritative paused preview. It updates
                                // for every filter/adjustment without starting playback.
                                if (!playing && pausedPreview != null) {
                                    Image(
                                        bitmap = pausedPreview!!,
                                        contentDescription = null,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Fit,
                                        colorFilter = pausedColorFilter,
                                    )
                                }
                            }
                        }
                    }
                }

                // ---- play, time, sound ----
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton({ if (exo.isPlaying) exo.pause() else exo.play() }) {
                        Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null, Modifier.size(30.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.clip(RoundedCornerShape(24.dp)).background(PanelBg).padding(horizontal = 18.dp, vertical = 10.dp)) {
                        val rel = (pos.coerceIn(ed.startMs, ed.endMs) - ed.startMs)
                        Text(
                            formatDuration(rel) + " / " + formatDuration(ed.endMs - ed.startMs),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton({ ed = ed.copy(mute = !ed.mute) }) {
                        Icon(if (ed.mute) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp, stringResource(R.string.ve_mute), Modifier.size(28.dp))
                    }
                }

                if (tool == null) {
                    // ---- trim strip + tools ----
                    TrimBar(
                        frames = frames, durMs = dur, startMs = ed.startMs, endMs = ed.endMs, posMs = pos,
                        onRange = { s, e2 -> ed = ed.copy(startMs = s, endMs = e2) },
                        onSeek = { exo.seekTo(it) },
                    )
                    Spacer(Modifier.height(10.dp))
                    val quick = ed.brightness == 0.04f && ed.contrast == 0.15f && ed.saturation == 0.2f
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ToolTile(Icons.Outlined.AutoFixHigh, stringResource(R.string.ve_quickfix), quick) {
                            ed = if (quick) ed.copy(brightness = 0f, contrast = 0f, saturation = 0f)
                            else ed.copy(brightness = 0.04f, contrast = 0.15f, saturation = 0.2f)
                        }
                        ToolTile(Icons.Outlined.CropRotate, stringResource(R.string.ve_crop), ed.rotation != 0 || ed.mirror || ed.ratio != null) { openTool(VTool.Crop) }
                        ToolTile(Icons.Outlined.Tune, stringResource(R.string.ve_adjust), ed.hasAdjust && !quick) { openTool(VTool.Adjust) }
                        ToolTile(Icons.Outlined.PhotoFilter, stringResource(R.string.ve_filters), ed.filter != 0) { openTool(VTool.Filters) }
                        ToolTile(Icons.Outlined.AutoAwesome, stringResource(R.string.ve_effects), ed.fadeIn || ed.fadeOut) { openTool(VTool.Effects) }
                        ToolTile(Icons.Outlined.GraphicEq, stringResource(R.string.ve_audio), ed.mute || ed.volume != 1f || ed.denoise > 0) { openTool(VTool.Audio) }
                        ToolTile(Icons.Outlined.Speed, stringResource(R.string.ve_speed), ed.speed != 1f) { openTool(VTool.Speed) }
                    }

                    // Other video editors installed on the phone.
                    val editors = remember(media.id) { queryVideoEditors(ctx, media) }
                    if (editors.isNotEmpty()) {
                        Text(
                            stringResource(R.string.ve_other_apps), Modifier.padding(start = 16.dp, top = 8.dp),
                            style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.7f),
                        )
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            editors.forEach { app ->
                                Column(
                                    Modifier.clickable {
                                        exo.pause()
                                        val i = Intent(Intent.ACTION_EDIT).setDataAndType(media.uri, "video/*")
                                            .setClassName(app.pkg, app.cls)
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                        try { ctx.startActivity(i) } catch (_: Exception) {
                                            Toast.makeText(ctx, R.string.no_editor, Toast.LENGTH_SHORT).show()
                                        }
                                    }.padding(horizontal = 10.dp, vertical = 6.dp).widthIn(max = 72.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    if (app.icon != null) Image(app.icon, app.label, Modifier.size(32.dp)) else Icon(Icons.Outlined.Edit, null)
                                    Text(app.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = Color.White.copy(alpha = 0.75f))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                } else {
                    // ---- tool panel ----
                    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        when (tool) {
                            VTool.Crop -> CropPanel(ed) { ed = it }
                            VTool.Adjust -> AdjustPanel(ed) { ed = it }
                            VTool.Filters -> FiltersPanel(ed, frames.firstOrNull { it != null }) { ed = it }
                            VTool.Effects -> EffectsPanel(ed) { ed = it }
                            VTool.Audio -> AudioPanel(ed) { ed = it }
                            VTool.Speed -> SpeedPanel(ed) { ed = it }
                            null -> {}
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PillButton(Icons.Outlined.Close, stringResource(R.string.cancel)) { cancelTool() }
                            Text(
                                when (tool) {
                                    VTool.Crop -> stringResource(R.string.ve_crop)
                                    VTool.Adjust -> stringResource(R.string.ve_adjust)
                                    VTool.Filters -> stringResource(R.string.ve_filters)
                                    VTool.Effects -> stringResource(R.string.ve_effects)
                                    VTool.Audio -> stringResource(R.string.ve_audio)
                                    VTool.Speed -> stringResource(R.string.ve_speed)
                                    null -> ""
                                },
                                Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge,
                            )
                            PillButton(Icons.Outlined.Check, stringResource(R.string.save)) { applyTool() }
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

// ------------------------------------------------------------------ pieces

@Composable
private fun ToolTile(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(88.dp).height(84.dp).clip(RoundedCornerShape(20.dp))
            .background(if (active) Color(0xFF3A3560) else PanelBg)
            .clickable { onClick() }.padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(28.dp))
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun PillButton(icon: ImageVector, desc: String, onClick: () -> Unit) {
    Box(
        Modifier.width(100.dp).height(54.dp).clip(RoundedCornerShape(27.dp)).background(PanelBg).clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, desc) }
}

/** Frames of the video with two handles that choose the part to keep, and a playhead. Drag elsewhere to scrub. */
@Composable
private fun TrimBar(
    frames: List<ImageBitmap?>, durMs: Long, startMs: Long, endMs: Long, posMs: Long,
    onRange: (Long, Long) -> Unit, onSeek: (Long) -> Unit,
) {
    val dur = durMs.coerceAtLeast(1L)
    val cs by rememberUpdatedState(startMs)
    val ce by rememberUpdatedState(endMs)
    val cd by rememberUpdatedState(dur)
    val rr by rememberUpdatedState(onRange)
    val rs by rememberUpdatedState(onSeek)
    var mode by remember { mutableIntStateOf(0) }   // 1 = start handle, 2 = end handle, 3 = scrub

    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(64.dp).clip(RoundedCornerShape(14.dp))
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o ->
                        val sx = cs.toFloat() / cd * size.width
                        val ex = ce.toFloat() / cd * size.width
                        val slop = 40.dp.toPx()
                        val ds = abs(o.x - sx)
                        val de = abs(o.x - ex)
                        mode = if (ds <= slop && ds <= de) 1 else if (de <= slop) 2 else 3
                    },
                    onDragEnd = { mode = 0 },
                    onDragCancel = { mode = 0 },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val t = (change.position.x / size.width * cd).toLong().coerceIn(0L, cd)
                        when (mode) {
                            1 -> { val ns = min(t, ce - 500L).coerceAtLeast(0L); rr(ns, ce); rs(ns) }
                            2 -> { val ne = max(t, cs + 500L).coerceAtMost(cd); rr(cs, ne); rs((ne - 600L).coerceAtLeast(cs)) }
                            else -> rs(t.coerceIn(cs, ce))
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures { o -> rs((o.x / size.width * cd).toLong().coerceIn(cs, ce)) }
            },
    ) {
        Row(Modifier.fillMaxSize()) {
            frames.forEach { f ->
                Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF2A2A2C))) {
                    if (f != null) Image(f, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val sx = startMs.toFloat() / dur * w
            val ex = endMs.toFloat() / dur * w
            val dim = Color(0xAA000000)
            drawRect(dim, Offset(0f, 0f), Size(sx, h))
            drawRect(dim, Offset(ex, 0f), Size(w - ex, h))
            drawRect(Color.White, Offset(sx, 0f), Size(ex - sx, h), style = Stroke(width = 3.dp.toPx()))
            val hw = 12.dp.toPx()
            drawRoundRect(Color.White, Offset(sx, 0f), Size(hw, h), CornerRadius(6.dp.toPx()))
            drawRoundRect(Color.White, Offset(ex - hw, 0f), Size(hw, h), CornerRadius(6.dp.toPx()))
            val grip = Color(0xFF303034)
            drawRoundRect(grip, Offset(sx + hw / 2 - 1.5.dp.toPx(), h * 0.3f), Size(3.dp.toPx(), h * 0.4f), CornerRadius(2.dp.toPx()))
            drawRoundRect(grip, Offset(ex - hw / 2 - 1.5.dp.toPx(), h * 0.3f), Size(3.dp.toPx(), h * 0.4f), CornerRadius(2.dp.toPx()))
            val px = (posMs.toFloat() / dur * w).coerceIn(sx, ex)
            drawRect(Color.White, Offset(px - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), h))
        }
    }
}

@Composable
private fun CropPanel(ed: VideoEdits, onChange: (VideoEdits) -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                ed.mirror, { onChange(ed.copy(mirror = !ed.mirror)) }, { Text(stringResource(R.string.ve_mirror)) },
                leadingIcon = { Icon(Icons.Outlined.Flip, null, Modifier.size(18.dp)) },
            )
            AssistChip(
                { onChange(ed.copy(rotation = (ed.rotation + 90) % 360)) }, { Text(stringResource(R.string.ve_rotate)) },
                leadingIcon = { Icon(Icons.Outlined.RotateRight, null, Modifier.size(18.dp)) },
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf<Pair<Float?, String>>(
                null to stringResource(R.string.ve_original), 1f to "1:1", 16f / 9f to "16:9", 9f / 16f to "9:16",
                4f / 3f to "4:3", 3f / 4f to "3:4", 4f / 5f to "4:5", 21f / 9f to "21:9",
            ).forEach { (rv, label) ->
                FilterChip(ed.ratio == rv, { onChange(ed.copy(ratio = rv)) }, { Text(label) })
            }
        }
    }
}

@Composable
private fun AdjustPanel(ed: VideoEdits, onChange: (VideoEdits) -> Unit) {
    var sel by remember { mutableIntStateOf(0) }
    val names = listOf(
        stringResource(R.string.ve_brightness), stringResource(R.string.ve_contrast), stringResource(R.string.ve_saturation),
        stringResource(R.string.ve_warmth), stringResource(R.string.ve_tint),
    )
    val values = listOf(ed.brightness, ed.contrast, ed.saturation, ed.warmth, ed.tint)
    fun set(i: Int, v: Float): VideoEdits = when (i) {
        0 -> ed.copy(brightness = v)
        1 -> ed.copy(contrast = v)
        2 -> ed.copy(saturation = v)
        3 -> ed.copy(warmth = v)
        else -> ed.copy(tint = v)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            names.forEachIndexed { i, n ->
                Column(
                    Modifier.width(92.dp).height(76.dp).clip(RoundedCornerShape(18.dp))
                        .background(if (i == sel) Color(0xFF3A3560) else PanelBg)
                        .clickable { sel = i }.padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Text(n, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "%+d".format((values[i] * 100f).roundToInt()), style = MaterialTheme.typography.titleMedium,
                        color = if (values[i] != 0f) Color(0xFFD0BCFF) else Color.White.copy(alpha = 0.6f),
                    )
                }
            }
        }
        Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = values[sel], onValueChange = { onChange(set(sel, (it * 100f).roundToInt() / 100f)) },
                valueRange = -1f..1f, modifier = Modifier.weight(1f),
            )
            TextButton({ onChange(set(sel, 0f)) }) { Text(stringResource(R.string.ve_reset)) }
        }
    }
}

@Composable
private fun FiltersPanel(ed: VideoEdits, thumb: ImageBitmap?, onChange: (VideoEdits) -> Unit) {
    val names = listOf(
        R.string.ve_original, R.string.ve_f_mono, R.string.ve_f_noir, R.string.ve_f_sepia, R.string.ve_f_vivid,
        R.string.ve_f_warm, R.string.ve_f_cool, R.string.ve_f_fade, R.string.ve_f_vintage, R.string.ve_f_drama,
    )
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (id in 0 until VideoColor.FILTER_COUNT) {
                val selected = ed.filter == id
                Column(
                    Modifier.clickable { onChange(ed.copy(filter = id)) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(78.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF2A2A2C))
                            .then(if (selected) Modifier.border(3.dp, Color(0xFFD0BCFF), RoundedCornerShape(14.dp)) else Modifier),
                    ) {
                        if (thumb != null) {
                            Image(
                                thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                                colorFilter = if (id == 0) null else ColorFilter.colorMatrix(ColorMatrix(VideoColor.previewMatrix4x5(id))),
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(names[id]), style = MaterialTheme.typography.labelMedium,
                        color = if (selected) Color(0xFFD0BCFF) else Color.White.copy(alpha = 0.8f), maxLines = 1,
                    )
                }
            }
        }
        if (ed.filter != 0) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ve_strength), style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = ed.filterStrength, onValueChange = { onChange(ed.copy(filterStrength = it)) },
                    valueRange = 0f..1f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text("${(ed.filterStrength * 100f).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun EffectsPanel(ed: VideoEdits, onChange: (VideoEdits) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(ed.fadeIn, { onChange(ed.copy(fadeIn = !ed.fadeIn)) }, { Text(stringResource(R.string.ve_fade_in)) })
            FilterChip(ed.fadeOut, { onChange(ed.copy(fadeOut = !ed.fadeOut)) }, { Text(stringResource(R.string.ve_fade_out)) })
        }
        Text(stringResource(R.string.ve_fade_len), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(500L to "0.5s", 1000L to "1s", 2000L to "2s").forEach { (ms, label) ->
                FilterChip(ed.fadeMs == ms, { onChange(ed.copy(fadeMs = ms)) }, { Text(label) })
            }
        }
        Text(stringResource(R.string.ve_fade_hint), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.65f))
    }
}

@Composable
private fun AudioPanel(ed: VideoEdits, onChange: (VideoEdits) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ve_mute), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Switch(ed.mute, { onChange(ed.copy(mute = it)) })
        }
        if (!ed.mute) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ve_volume), style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = ed.volume, onValueChange = { onChange(ed.copy(volume = (it * 20f).roundToInt() / 20f)) },
                    valueRange = 0f..3f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text("${(ed.volume * 100f).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
            }
            Text(stringResource(R.string.ve_denoise), style = MaterialTheme.typography.titleSmall)
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    0 to R.string.ve_off, 1 to R.string.ve_low, 2 to R.string.ve_medium, 3 to R.string.ve_high,
                ).forEach { (lvl, res) ->
                    FilterChip(ed.denoise == lvl, { onChange(ed.copy(denoise = lvl)) }, { Text(stringResource(res)) })
                }
            }
            Text(stringResource(R.string.ve_denoise_hint), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.65f))
            if (ed.volume > 1f || ed.denoise > 0) {
                Text(stringResource(R.string.ve_preview_note), style = MaterialTheme.typography.bodySmall, color = Color(0xFFD0BCFF))
            }
        }
    }
}

@Composable
private fun SpeedPanel(ed: VideoEdits, onChange: (VideoEdits) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f).forEach { v ->
            val label = (if (v % 1f == 0f) v.toInt().toString() else v.toString()) + "×"
            FilterChip(ed.speed == v, { onChange(ed.copy(speed = v)) }, { Text(label) })
        }
    }
}
