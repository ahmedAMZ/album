package com.album.app.ui

import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.gestures.detectDragGestures
import com.album.app.ui.theme.albumDarkScheme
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
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.TextFields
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
import com.album.app.util.previewAdjustEffect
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

private enum class VTool { Crop, Adjust, Filters, Text, Draw, Effects, Audio, Speed }

/** The "quick fix" values of the three adjustments it touches. */
private val QuickFix = Adjustments(brightness = 0.012f, contrast = 1.105f, saturation = 1.2f)


/**
 * Video editor in the style of the Google Photos one: a trim strip with frames, a row of tools
 * (quick fix, crop / rotate / mirror, adjust, filters, effects, sound, speed) and a panel for each tool
 * with cancel / apply. The result is saved as a NEW video that keeps the original capture date.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VideoEditorScreen(media: Media, onClose: () -> Unit, onSaved: () -> Unit) {
    MaterialTheme(colorScheme = albumDarkScheme(), typography = MaterialTheme.typography) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest, contentColor = MaterialTheme.colorScheme.onSurface) {
            val ctx = LocalContext.current
            val scope = rememberCoroutineScope()
            val density = LocalDensity.current

            // The colour changes are NOT applied through Media3's GL effect chain in the preview any more (it did not
            // reliably redraw, and never while paused). The picture is drawn on a TextureView and the colour matrix is
            // set as that view's layer paint, which re-draws the current frame immediately - playing or paused.
            val exo = remember {
                com.album.app.util.PlayerFactory.create(ctx, 0, handleAudioFocus = false).apply {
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
            var cutting by remember { mutableStateOf(false) }          // the enhanced crop screen is open
            var snapshot by remember { mutableStateOf(ed) }
            var playing by remember { mutableStateOf(true) }
            var pos by remember { mutableLongStateOf(0L) }
            var frames by remember { mutableStateOf<List<ImageBitmap?>>(emptyList()) }
            var exportProgress by remember { mutableStateOf<Int?>(null) }
            var exportError by remember { mutableStateOf<String?>(null) }
            val latest by rememberUpdatedState(ed)
            val annotate = remember { AnnotateState() }
            var confirmClear by remember { mutableStateOf<VTool?>(null) }   // texts / drawings have no undo: ask first
            fun resetDone(to: VideoEdits) {
                ed = to
                Toast.makeText(ctx, R.string.hold_reset_done, Toast.LENGTH_SHORT).show()
            }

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
                    if (cutting) { delay(50); continue }                    // that screen drives the player itself
                    val gaps = latest.parts
                    if (gaps != null && exo.isPlaying && gaps.none { p in it }) {
                        exo.seekTo(gaps.firstOrNull { it.first > p }?.first ?: gaps.first().first)
                    }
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
            val gl = VideoColor.glMatrix(ed)
            val glKey = gl?.contentHashCode() ?: 0
            val colorPaint = remember(glKey) {
                gl?.let { m ->
                    // Media3's column-major 4x4 colour matrix -> Android's row-major 4x5 colour matrix (offsets in 0..255).
                    val cm = floatArrayOf(
                        m[0], m[4], m[8], 0f, m[12] * 255f,
                        m[1], m[5], m[9], 0f, m[13] * 255f,
                        m[2], m[6], m[10], 0f, m[14] * 255f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                    android.graphics.Paint().apply {
                        colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(cm))
                    }
                }
            }
            LaunchedEffect(ed.speed) { exo.setPlaybackSpeed(ed.speed) }
            if (cutting) {
                EnhancedCutScreen(
                    exo, media.uri, dur, if (ed.srcW > 0 && ed.srcH > 0) ed.srcW.toFloat() / ed.srcH else 16f / 9f,
                    ed.parts ?: listOf(ed.startMs..minOf(ed.endMs, dur)), ed.speed,
                    onCancel = { cutting = false },
                    onDone = { list ->
                        ed = ed.copy(startMs = list.first().first, endMs = list.last().last, parts = list.takeIf { it.size > 1 })
                        cutting = false
                        exo.seekTo(list.first().first)
                    },
                )
            }
            LaunchedEffect(ed.mute, ed.volume) { exo.volume = if (ed.mute) 0f else min(1f, ed.volume) }

            fun openTool(t: VTool) { snapshot = ed; tool = t }
            fun cancelTool() { ed = snapshot; tool = null }
            fun applyTool() { tool = null }

            fun requestClose() {
                if (exportProgress != null) {
                    transformer[0]?.cancel(); transformer[0] = null; exportProgress = null
                    exo.prepare()                   // the preview gets its decoder back
                } else if (tool != null) cancelTool()
                else onClose()
            }
            BackHandler { requestClose() }

            val joins = remember { arrayOf<List<android.graphics.Bitmap?>>(emptyList()) }

            fun export(attempt: Int) {
                val out = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
                exportProgress = 0
                fun failed(reason: String) {
                    out.delete()
                    if (attempt + 1 < VideoExport.ATTEMPTS) scope.launch {          // try again with other settings
                        delay(700)                                                  // the codecs need a moment to be freed
                        if (exportProgress != null) export(attempt + 1)             // unless cancelled meanwhile
                    }
                    else {
                        exportProgress = null
                        exo.prepare()
                        exportError = reason
                    }
                }
                try {
                    transformer[0] = VideoExport.start(ctx, media.uri, ed, out, attempt, joins[0]) { error ->
                        transformer[0] = null
                        if (error != null) failed(error)
                        else scope.launch {
                            val saved = withContext(Dispatchers.IO) {
                                runCatching {
                                    saveVideoCopy(ctx, out, media.name.substringBeforeLast('.') + "_edited.mp4", media.dateTaken)
                                }
                            }
                            out.delete()
                            exportProgress = null
                            exo.prepare()
                            if (saved.getOrDefault(false)) {
                                Toast.makeText(ctx, R.string.ve_saved, Toast.LENGTH_SHORT).show()
                                onSaved()
                            } else {
                                exportError = "GALLERY\n" + saved.exceptionOrNull()?.message.orEmpty()
                            }
                        }
                    }
                } catch (t: Throwable) {
                    failed("${t.javaClass.simpleName}: ${t.message.orEmpty().take(200)}")
                }
            }
            fun save() {
                // the preview lets go of its video decoder: many phones cannot run it and the export at the same time
                exo.pause()
                exo.stop()
                exportProgress = 0
                scope.launch {
                    delay(300)
                    val edit = ed
                    joins[0] = withContext(Dispatchers.IO) { VideoExport.joinFrames(ctx, media.uri, edit) }
                    if (exportProgress != null) export(0)
                }
            }
            // what went wrong, so that it can be read (or screenshotted) instead of only "failed"
            exportError?.let { reason ->
                AlertDialog(
                    onDismissRequest = { exportError = null },
                    title = { Text(stringResource(R.string.ve_failed)) },
                    text = { androidx.compose.foundation.text.selection.SelectionContainer { Text(reason) } },
                    confirmButton = { TextButton({ exportError = null }) { Text(stringResource(R.string.ok)) } },
                )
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
                            .background(if (exportProgress == null && tool == null) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer)
                            .clickable(enabled = exportProgress == null && tool == null) { save() }
                            .padding(horizontal = 28.dp, vertical = 12.dp),
                    ) {
                        Text(
                            stringResource(R.string.save), style = MaterialTheme.typography.titleMedium,
                            color = if (tool == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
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
                    // while cropping freely the whole picture is shown with the box on it, otherwise only what is in the box
                    val box = ed.box
                    val cut = box?.takeIf { tool != VTool.Crop }
                    val aspect = if (cut != null) (cut[2] - cut[0]) * rw / ((cut[3] - cut[1]) * rh) else ed.ratio ?: (rw / rh)
                    var cw = aw
                    var ch = cw / aspect
                    if (ch > ah) { ch = ah; cw = ch * aspect }
                    val q = if (cut != null) cw / (rw * (cut[2] - cut[0])) else min(cw / rw, ch / rh)
                    val dw = w * q
                    val dh = h * q
                    val k = if (box != null) 1f else max(cw / (rw * q), ch / (rh * q))
                    val annotating = when (tool) {
                        VTool.Text -> Annotating.TEXT
                        VTool.Draw -> Annotating.DRAW
                        else -> Annotating.NONE
                    }
                    // the pixel adjustments in the preview (Android 13+); the vignette goes around the part that is kept
                    val pixelEffect = if (android.os.Build.VERSION.SDK_INT >= 33) {
                        remember(ed.adjust, ed.rotation, ed.mirror, ed.ratio, box, tool == VTool.Crop, dw, dh) {
                            if (!ed.adjust.needsPixels || dw < 1f || dh < 1f) null
                            else previewAdjustEffect(ed.adjust, dw.roundToInt().toFloat(), dh.roundToInt().toFloat(), keptPart(ed, tool == VTool.Crop))
                        }
                    } else null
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
                                    if (cut != null) {
                                        translationX = (0.5f - (cut[0] + cut[2]) / 2) * rw * q
                                        translationY = (0.5f - (cut[1] + cut[3]) / 2) * rh * q
                                    }
                                },
                            ) {
                                // made again when that screen closes, so that the player gets this view back
                                if (!cutting) AndroidView(
                                    factory = { c -> android.view.TextureView(c).also { exo.setVideoTextureView(it) } },
                                    update = { tv ->
                                        tv.setLayerPaint(colorPaint)
                                        if (android.os.Build.VERSION.SDK_INT >= 33) tv.setRenderEffect(pixelEffect)
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            if (box != null && tool == VTool.Crop) FreeCropBox(box, Modifier.matchParentSize()) { ed = ed.copy(box = it) }
                            // texts and drawings belong to the finished picture, so they are hidden while cropping
                            if (tool != VTool.Crop && (annotating != Annotating.NONE || ed.texts.isNotEmpty() || ed.strokes.isNotEmpty())) {
                                AnnotationLayer(ed, annotating, annotate, Modifier.matchParentSize()) { ed = it }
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
                    Box(Modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 18.dp, vertical = 10.dp)) {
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
                        onRange = { s, e2 ->
                            // the trim handles also cut the pieces chosen in the enhanced crop
                            val left = ed.parts?.mapNotNull { r ->
                                (maxOf(r.first, s)..minOf(r.last, e2)).takeIf { it.last - it.first >= 200 }
                            }?.takeIf { it.isNotEmpty() }
                            ed = ed.copy(startMs = left?.first()?.first ?: s, endMs = left?.last()?.last ?: e2, parts = left?.takeIf { it.size > 1 })
                        },
                        onSeek = { exo.seekTo(it) },
                    )
                    Spacer(Modifier.height(10.dp))
                    val quick = ed.adjust.brightness == QuickFix.brightness && ed.adjust.contrast == QuickFix.contrast &&
                        ed.adjust.saturation == QuickFix.saturation
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ToolTile(Icons.Outlined.AutoFixHigh, stringResource(R.string.ve_quickfix), quick, onReset = {
                            resetDone(ed.copy(adjust = ed.adjust.copy(brightness = 0f, contrast = 1f, saturation = 1f)))
                        }) {
                            val to = if (quick) Adjustments() else QuickFix
                            ed = ed.copy(adjust = ed.adjust.copy(brightness = to.brightness, contrast = to.contrast, saturation = to.saturation))
                        }
                        ToolTile(Icons.Outlined.CropRotate, stringResource(R.string.ve_crop), ed.rotation != 0 || ed.mirror || ed.ratio != null || ed.box != null, onReset = { resetDone(ed.copy(rotation = 0, mirror = false, ratio = null, box = null)) }) { openTool(VTool.Crop) }
                        ToolTile(Icons.Outlined.ContentCut, stringResource(R.string.ve_enhanced_cut), ed.parts != null, onReset = { resetDone(ed.copy(parts = null, startMs = 0L, endMs = dur)) }) { exo.pause(); cutting = true }
                        ToolTile(Icons.Outlined.Tune, stringResource(R.string.ve_adjust), ed.hasAdjust && ed.adjust != QuickFix, onReset = { resetDone(ed.copy(adjust = Adjustments())) }) { openTool(VTool.Adjust) }
                        ToolTile(Icons.Outlined.PhotoFilter, stringResource(R.string.ve_filters), ed.filter != 0, onReset = { resetDone(ed.copy(filter = 0, filterStrength = 1f)) }) { openTool(VTool.Filters) }
                        ToolTile(Icons.Outlined.TextFields, stringResource(R.string.tool_text), ed.texts.isNotEmpty(), onReset = { confirmClear = VTool.Text }) { openTool(VTool.Text) }
                        ToolTile(Icons.Outlined.Brush, stringResource(R.string.tool_draw), ed.strokes.isNotEmpty(), onReset = { confirmClear = VTool.Draw }) { openTool(VTool.Draw) }
                        ToolTile(Icons.Outlined.AutoAwesome, stringResource(R.string.ve_effects), ed.fadeIn || ed.fadeOut, onReset = { resetDone(ed.copy(fadeIn = false, fadeOut = false, fadeMs = 1000L)) }) { openTool(VTool.Effects) }
                        ToolTile(Icons.Outlined.GraphicEq, stringResource(R.string.ve_audio), ed.mute || ed.volume != 1f || ed.denoise > 0, onReset = { resetDone(ed.copy(mute = false, volume = 1f, denoise = 0)) }) { openTool(VTool.Audio) }
                        ToolTile(Icons.Outlined.Speed, stringResource(R.string.ve_speed), ed.speed != 1f, onReset = { resetDone(ed.copy(speed = 1f)) }) { openTool(VTool.Speed) }
                    }

                    RequestTip("hold_reset")

                    // Other video editors installed on the phone.
                    val editors = remember(media.id) { queryVideoEditors(ctx, media) }
                    if (editors.isNotEmpty()) {
                        Text(
                            stringResource(R.string.ve_other_apps), Modifier.padding(start = 16.dp, top = 8.dp),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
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
                                    Text(app.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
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
                            VTool.Adjust -> Column(Modifier.padding(horizontal = 12.dp)) {
                                AdjustPanel(ed.adjust) { ed = ed.copy(adjust = it) }
                                if (android.os.Build.VERSION.SDK_INT < 33 && ed.adjust.needsPixels) {
                                    Text(stringResource(R.string.ve_adjust_note), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            VTool.Text -> VideoTextPanel(ed, annotate) { ed = it }
                            VTool.Draw -> VideoDrawPanel(ed, annotate) { ed = it }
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
                                    VTool.Text -> stringResource(R.string.tool_text)
                                    VTool.Draw -> stringResource(R.string.tool_draw)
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

            confirmClear?.let { which ->
                AlertDialog(
                    onDismissRequest = { confirmClear = null },
                    title = { Text(stringResource(if (which == VTool.Text) R.string.hold_clear_texts else R.string.hold_clear_drawing)) },
                    confirmButton = {
                        TextButton({
                            resetDone(if (which == VTool.Text) ed.copy(texts = emptyList()) else ed.copy(strokes = emptyList()))
                            annotate.selected = null
                            confirmClear = null
                        }) { Text(stringResource(R.string.ok)) }
                    },
                    dismissButton = { TextButton({ confirmClear = null }) { Text(stringResource(R.string.cancel)) } },
                )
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ToolTile(icon: ImageVector, label: String, active: Boolean, onReset: () -> Unit, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Column(
        Modifier.width(88.dp).height(84.dp).clip(RoundedCornerShape(20.dp))
            .background(if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (active) onReset()
                },
            ).padding(8.dp),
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
        Modifier.width(100.dp).height(54.dp).clip(RoundedCornerShape(27.dp)).background(MaterialTheme.colorScheme.surfaceContainer).clickable { onClick() },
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
                Box(Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    if (f != null) Image(f, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
        }
        val handleColor = MaterialTheme.colorScheme.primary
        val gripColor = MaterialTheme.colorScheme.onPrimary
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val sx = startMs.toFloat() / dur * w
            val ex = endMs.toFloat() / dur * w
            val dim = Color(0xAA000000)
            drawRect(dim, Offset(0f, 0f), Size(sx, h))
            drawRect(dim, Offset(ex, 0f), Size(w - ex, h))
            drawRect(handleColor, Offset(sx, 0f), Size(ex - sx, h), style = Stroke(width = 3.dp.toPx()))
            val hw = 12.dp.toPx()
            drawRoundRect(handleColor, Offset(sx, 0f), Size(hw, h), CornerRadius(6.dp.toPx()))
            drawRoundRect(handleColor, Offset(ex - hw, 0f), Size(hw, h), CornerRadius(6.dp.toPx()))
            val grip = gripColor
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
                ed.mirror, { onChange(ed.copy(mirror = !ed.mirror, box = ed.box?.let { (l, t, r, b) -> listOf(1 - r, t, 1 - l, b) })) }, { Text(stringResource(R.string.ve_mirror)) },
                leadingIcon = { Icon(Icons.Outlined.Flip, null, Modifier.size(18.dp)) },
            )
            AssistChip(
                { onChange(ed.copy(rotation = (ed.rotation + 90) % 360, box = ed.box?.let { (l, t, r, b) -> listOf(1 - b, l, 1 - t, r) })) }, { Text(stringResource(R.string.ve_rotate)) },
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
                FilterChip(ed.box == null && ed.ratio == rv, { onChange(ed.copy(ratio = rv, box = null)) }, { Text(label) })
                if (rv == null) {
                    FilterChip(
                        ed.box != null, { if (ed.box == null) onChange(ed.copy(ratio = null, box = listOf(0.1f, 0.1f, 0.9f, 0.9f))) },
                        { Text(stringResource(R.string.ve_free_crop)) },
                    )
                }
            }
        }
    }
}

/**
 * The part of the (not yet turned) video that survives the crop, as l, t, r, b fractions. The crop is set on the
 * picture as seen (turned, then mirrored), so both are undone here.
 */
private fun keptPart(ed: VideoEdits, cropping: Boolean): FloatArray {
    var box = floatArrayOf(0f, 0f, 1f, 1f)
    val free = ed.box
    val ratio = ed.ratio
    if (free != null) {
        if (!cropping) box = free.toFloatArray()
    } else if (ratio != null && ed.rotatedW > 0 && ed.rotatedH > 0) {
        box = cropFor(ed.rotatedW, ed.rotatedH, ratio)
    }
    fun local(x: Float, y: Float): Pair<Float, Float> {
        val mx = if (ed.mirror) 1f - x else x
        return when (ed.rotation) {
            90 -> y to 1f - mx
            180 -> 1f - mx to 1f - y
            270 -> 1f - y to mx
            else -> mx to y
        }
    }
    val (x0, y0) = local(box[0], box[1])
    val (x1, y1) = local(box[2], box[3])
    return floatArrayOf(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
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
                        Modifier.size(78.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp)) else Modifier),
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
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f), maxLines = 1,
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
        Text(stringResource(R.string.ve_fade_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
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
            Text(stringResource(R.string.ve_denoise_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            if (ed.volume > 1f || ed.denoise > 0) {
                Text(stringResource(R.string.ve_preview_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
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

/** The free crop box over the video: drag a corner or a side to resize it, or its inside to move it. */
@Composable
private fun FreeCropBox(box: List<Float>, modifier: Modifier, onChange: (List<Float>) -> Unit) {
    val current by rememberUpdatedState(box)
    val change by rememberUpdatedState(onChange)
    Canvas(
        modifier.pointerInput(Unit) {
            var grip = 0
            detectDragGestures(
                onDragStart = { grip = cropGrip(current.toFloatArray(), it.x, it.y, size.width.toFloat(), size.height.toFloat(), 32.dp.toPx()) },
                onDrag = { p, d ->
                    p.consume()
                    if (grip != 0) change(dragCrop(current.toFloatArray(), grip, d.x / size.width, d.y / size.height, 0.1f, 0.1f).toList())
                },
            )
        },
    ) {
        val l = box[0] * size.width
        val t = box[1] * size.height
        val r = box[2] * size.width
        val b = box[3] * size.height
        val dim = Color.Black.copy(alpha = 0.6f)
        drawRect(dim, size = Size(size.width, t))
        drawRect(dim, Offset(0f, b), Size(size.width, size.height - b))
        drawRect(dim, Offset(0f, t), Size(l, b - t))
        drawRect(dim, Offset(r, t), Size(size.width - r, b - t))
        drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
        for (x in listOf(l, r)) for (y in listOf(t, b)) drawCircle(Color.White, 8.dp.toPx(), Offset(x, y))
    }
}
