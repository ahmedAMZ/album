package com.album.app.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import com.album.app.util.saveVideoCopy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
 * Video editor: trim, rotate, mirror, crop to a ratio and mute - exported as a NEW video (the original is untouched,
 * and the copy keeps the original capture date). Other video editors installed on the phone are listed at the bottom.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoEditorScreen(media: Media, onClose: () -> Unit, onSaved: () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(), typography = MaterialTheme.typography) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF101010), contentColor = Color.White) {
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
            DisposableEffect(Unit) {
                onDispose {
                    exo.release()
                    transformer[0]?.cancel()
                }
            }

            var dur by remember { mutableLongStateOf(media.durationMs.coerceAtLeast(1000L)) }
            var range by remember { mutableStateOf(0f..dur.toFloat()) }
            var rotation by remember { mutableIntStateOf(0) }
            var mirror by remember { mutableStateOf(false) }
            var mute by remember { mutableStateOf(false) }
            var ratio by remember { mutableStateOf<Float?>(null) }
            var playing by remember { mutableStateOf(true) }
            var exportProgress by remember { mutableStateOf<Int?>(null) }   // null = not exporting
            var box by remember { mutableStateOf(IntSize.Zero) }
            var vsize by remember { mutableStateOf(0 to 0) }

            LaunchedEffect(Unit) { vsize = withContext(Dispatchers.IO) { VideoExport.videoSize(ctx, media.uri) } }
            DisposableEffect(exo) {
                val l = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY && exo.duration > 0 && exo.duration != dur) {
                            val keepAll = range.start == 0f && range.endInclusive == dur.toFloat()
                            dur = exo.duration
                            if (keepAll) range = 0f..dur.toFloat()
                        }
                    }
                }
                exo.addListener(l)
                onDispose { exo.removeListener(l) }
            }
            // Loop inside the chosen part only.
            LaunchedEffect(exo) {
                while (true) {
                    val p = exo.currentPosition
                    if (exo.playbackState == Player.STATE_ENDED || p >= range.endInclusive - 40 || p < range.start - 400) {
                        exo.seekTo(range.start.toLong())
                        if (exo.playbackState == Player.STATE_ENDED) exo.play()
                    }
                    delay(80)
                }
            }
            LaunchedEffect(exportProgress != null) {
                while (exportProgress != null) {
                    transformer[0]?.let { t -> exportProgress = VideoExport.progress(t).coerceAtLeast(0) }
                    delay(250)
                }
            }
            LaunchedEffect(mute) { exo.volume = if (mute) 0f else 1f }

            fun requestClose() {
                if (exportProgress != null) {
                    transformer[0]?.cancel(); transformer[0] = null; exportProgress = null
                } else onClose()
            }
            BackHandler { requestClose() }

            fun save() {
                exo.pause()
                val out = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
                val spec = VideoEditSpec(
                    range.start.toLong(), range.endInclusive.toLong(), rotation, mirror, mute, ratio, vsize.first, vsize.second,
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
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ requestClose() }) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                    Text(stringResource(R.string.ve_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Button({ save() }, enabled = exportProgress == null, modifier = Modifier.padding(end = 8.dp)) {
                        Text(stringResource(R.string.save))
                    }
                }

                // ---- preview (rotation / mirror / crop are shown live) ----
                Box(
                    Modifier.weight(1f).fillMaxWidth().onSizeChanged { box = it },
                    contentAlignment = Alignment.Center,
                ) {
                    val fit = if (rotation % 180 != 0 && box.width > 0 && box.height > 0)
                        minOf(box.width.toFloat() / box.height, box.height.toFloat() / box.width) else 1f
                    val r = ratio
                    Box(
                        (if (r != null) Modifier.aspectRatio(r) else Modifier.fillMaxSize())
                            .graphicsLayer {
                                rotationZ = rotation.toFloat()
                                scaleX = fit * (if (mirror) -1f else 1f)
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
                            update = { it.resizeMode = if (ratio != null) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                // ---- tools ----
                Column(Modifier.fillMaxWidth().background(Color(0xFF1C1C1E)).padding(top = 8.dp, bottom = 8.dp)) {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.ContentCut, null, Modifier.size(18.dp))
                        Text(
                            stringResource(R.string.ve_trim), Modifier.padding(start = 8.dp).weight(1f),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            formatDuration(range.start.toLong()) + "  –  " + formatDuration(range.endInclusive.toLong()) +
                                "   (" + formatDuration((range.endInclusive - range.start).toLong()) + ")",
                            style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.75f),
                        )
                    }
                    RangeSlider(
                        value = range,
                        onValueChange = { nr ->
                            if (nr.endInclusive - nr.start >= 500f) {
                                val startMoved = nr.start != range.start
                                range = nr
                                exo.seekTo((if (startMoved) nr.start else (nr.endInclusive - 600f).coerceAtLeast(nr.start)).toLong())
                            }
                        },
                        valueRange = 0f..dur.toFloat(),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )

                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AssistChip(
                            { rotation = (rotation + 90) % 360 }, { Text(stringResource(R.string.ve_rotate)) },
                            leadingIcon = { Icon(Icons.Outlined.RotateRight, null, Modifier.size(18.dp)) },
                        )
                        FilterChip(
                            mirror, { mirror = !mirror }, { Text(stringResource(R.string.ve_mirror)) },
                            leadingIcon = { Icon(Icons.Outlined.Flip, null, Modifier.size(18.dp)) },
                        )
                        FilterChip(
                            mute, { mute = !mute }, { Text(stringResource(R.string.ve_mute)) },
                            leadingIcon = { Icon(Icons.Outlined.VolumeOff, null, Modifier.size(18.dp)) },
                        )
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.ve_crop), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 4.dp))
                        listOf<Pair<Float?, String>>(
                            null to stringResource(R.string.ve_original), 1f to "1:1", 16f / 9f to "16:9", 9f / 16f to "9:16", 4f / 5f to "4:5", 3f / 4f to "3:4",
                        ).forEach { (rv, label) ->
                            FilterChip(ratio == rv, { ratio = rv }, { Text(label) })
                        }
                    }

                    // Other video editors installed on the phone.
                    val editors = remember(media.id) { queryVideoEditors(ctx, media) }
                    if (editors.isNotEmpty()) {
                        Text(
                            stringResource(R.string.ve_other_apps), Modifier.padding(start = 16.dp, top = 6.dp),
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
