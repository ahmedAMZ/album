package com.album.app.ui

import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.album.app.R
import com.album.app.data.Media
import com.album.app.util.PlayerFactory
import com.album.app.util.findActivity
import com.album.app.util.formatDuration
import com.album.app.util.saveJpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class Hud(val icon: ImageVector?, val text: String)

@Composable
fun VideoPlayerScreen(
    media: Media, controls: Boolean, onControls: (Boolean) -> Unit, onInfo: () -> Unit, paused: Boolean, onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val activity = remember { ctx.findActivity() }
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("positions", Context.MODE_PRIVATE) }
    val audio = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // level 0 = hardware decoders; if the phone's chip refuses the video the player is rebuilt with software decoders
    // first (level 1) and carries on from the same spot. [retry] rebuilds it on request.
    var level by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var resumeAt by remember { mutableLongStateOf(-1L) }
    var error by remember { mutableStateOf<PlaybackException?>(null) }
    val player = remember(level, retry) {
        PlayerFactory.create(ctx, level).apply {
            setMediaItem(MediaItem.fromUri(media.uri))
            prepare()
            val saved = if (resumeAt >= 0) resumeAt else prefs.getLong(media.id.toString(), 0L)
            if (saved > 0) seekTo(saved)
            playWhenReady = true
        }
    }

    var playing by remember { mutableStateOf(true) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(media.durationMs.coerceAtLeast(1L)) }
    var locked by remember { mutableStateOf(false) }
    var landscape by remember { mutableStateOf(false) }
    var hud by remember { mutableStateOf<Hud?>(null) }
    var speedMenu by remember { mutableStateOf(false) }
    var scrub by remember { mutableStateOf<Float?>(null) }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) { dur = player.duration.coerceAtLeast(1L); error = null }
            }
            override fun onPlayerError(e: PlaybackException) {
                val decoderProblem = e.errorCode in intArrayOf(
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                )
                if (decoderProblem && level == 0) {
                    resumeAt = player.currentPosition
                    level = 1                      // rebuild with software decoders and continue
                } else {
                    error = e
                }
            }
        }
        player.addListener(l)
        onDispose {
            val p = player.currentPosition
            prefs.edit().putLong(media.id.toString(), if (dur - p > 5000) p else 0L).apply()
            player.removeListener(l)
            player.release()
        }
    }

    DisposableEffect(Unit) {
        val w = activity?.window
        onDispose {
            w?.let { win -> win.attributes = win.attributes.also { it.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(level) { if (level > 0) hud = Hud(null, ctx.getString(R.string.vp_software)) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    LaunchedEffect(player) { while (true) { pos = player.currentPosition; delay(250) } }
    LaunchedEffect(controls, playing, scrub) { if (controls && playing && scrub == null) { delay(3500); onControls(false) } }
    LaunchedEffect(hud) { if (hud != null) { delay(900); hud = null } }
    LaunchedEffect(paused) { if (paused) player.pause() }
    BackHandler { if (!locked) onClose() }

    fun curBrightness(): Float {
        val b = activity?.window?.attributes?.screenBrightness ?: -1f
        return if (b >= 0f) b else Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
    }
    fun setBrightness(v: Float) {
        activity?.window?.let { w -> w.attributes = w.attributes.also { it.screenBrightness = v.coerceAtLeast(0.02f) } }
    }
    fun curVolume(): Float = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    fun setVolume(v: Float) {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt(), 0)
    }

    fun takeScreenshot() {
        val t = player.currentPosition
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
            if (ok) withContext(Dispatchers.Main) { Toast.makeText(ctx, R.string.screenshot_saved, Toast.LENGTH_SHORT).show() }
        }
    }

    Box(
        Modifier.fillMaxSize()   // transparent: the viewer's thumbnail shows until the first video frame
            .pointerInput(locked) {
                detectTapGestures(
                    onTap = { onControls(!controls) },
                    onDoubleTap = { o ->
                        if (!locked) {
                            val back = o.x < size.width / 2
                            player.seekTo((player.currentPosition + if (back) -10_000 else 10_000).coerceIn(0L, dur))
                            hud = Hud(if (back) Icons.Filled.Replay10 else Icons.Filled.Forward10, if (back) "−10s" else "+10s")
                        }
                    },
                )
            }
            .pointerInput(locked) {
                if (locked) return@pointerInput
                // Three vertical zones: left = brightness, right = volume, middle = swipe UP for the video's properties card
                // (swipe down on the card hides it), swipe DOWN with no card to close.
                var zone = 0            // 0 brightness, 1 volume, 2 middle
                var start = 0f
                var acc = 0f
                var closeDy = 0f
                detectVerticalDragGestures(
                    onDragStart = { o ->
                        zone = when {
                            o.x < size.width * 0.35f -> 0
                            o.x > size.width * 0.65f -> 1
                            else -> 2
                        }
                        acc = 0f
                        closeDy = 0f
                        if (zone == 0) start = curBrightness() else if (zone == 1) start = curVolume()
                    },
                    onDragEnd = {
                        if (zone == 2) {
                            if (closeDy < -size.height * 0.08f) onInfo()
                            else if (closeDy > size.height * 0.1f) onClose()
                        }
                    },
                    onVerticalDrag = { _, dy ->
                        if (zone == 2) {
                            closeDy += dy
                        } else {
                            acc += -dy / size.height * 1.3f
                            val v = (start + acc).coerceIn(0f, 1f)
                            if (zone == 0) setBrightness(v) else setVolume(v)
                            hud = Hud(if (zone == 0) Icons.Filled.BrightnessMedium else Icons.Filled.VolumeUp, "${(v * 100).roundToInt()}%")
                        }
                    },
                )
            },
    ) {
        AndroidView(
            factory = { c ->
                val exo = player
                PlayerView(c).apply {
                    useController = false
                    setShutterBackgroundColor(0)
                    this.player = exo
                    keepScreenOn = true
                }
            },
            update = { it.player = player },     // follows the player when it is rebuilt
            modifier = Modifier.fillMaxSize(),
        )

        error?.let {
            Column(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text(stringResource(R.string.vp_error_title), style = MaterialTheme.typography.titleLarge, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.vp_error_hint), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f))
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton({ error = null; resumeAt = player.currentPosition.coerceAtLeast(0L); retry++ }) { Text(stringResource(R.string.vp_retry)) }
                    Button({
                        try {
                            ctx.startActivity(
                                android.content.Intent.createChooser(
                                    android.content.Intent(android.content.Intent.ACTION_VIEW)
                                        .setDataAndType(media.uri, "video/*")
                                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    null,
                                ),
                            )
                        } catch (_: Exception) {
                            Toast.makeText(ctx, R.string.no_editor, Toast.LENGTH_SHORT).show()
                        }
                    }) { Text(stringResource(R.string.vp_open_external)) }
                }
            }
        }

        AnimatedVisibility(controls && !locked, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f))) {
                // Back button + title come from the viewer's top bar; the video tools sit together in one light pill just below it.
                Surface(
                    Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 80.dp),
                    shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        ToolButton({ takeScreenshot() }) { Icon(Icons.Filled.PhotoCamera, stringResource(R.string.screenshot), Modifier.size(20.dp)) }
                        ToolButton({
                            landscape = !landscape
                            activity?.requestedOrientation =
                                if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }) { Icon(Icons.Filled.ScreenRotation, stringResource(R.string.rotate), Modifier.size(20.dp)) }
                        Box {
                            ToolButton({ speedMenu = true }) { Icon(Icons.Filled.Speed, stringResource(R.string.playback_speed), Modifier.size(20.dp)) }
                            DropdownMenu(speedMenu, { speedMenu = false }) {
                                listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { sp ->
                                    DropdownMenuItem(
                                        text = { Text("${sp}x") },
                                        onClick = { player.setPlaybackSpeed(sp); speedMenu = false },
                                    )
                                }
                            }
                        }
                        ToolButton({ locked = true; onControls(false) }) { Icon(Icons.Filled.Lock, stringResource(R.string.lock), Modifier.size(20.dp)) }
                    }
                }

                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)) }, Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Replay10, null, Modifier.size(36.dp), tint = Color.White)
                    }
                    FilledIconButton({ if (playing) player.pause() else player.play() }, Modifier.size(72.dp)) {
                        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null, Modifier.size(40.dp))
                    }
                    IconButton({ player.seekTo((player.currentPosition + 10_000).coerceAtMost(dur)) }, Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Forward10, null, Modifier.size(36.dp), tint = Color.White)
                    }
                }

                // Sits right ABOVE the viewer's floating button bar.
                Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 76.dp)) {
                    Slider(
                        value = (scrub ?: pos.toFloat()).coerceIn(0f, dur.toFloat()),
                        onValueChange = { scrub = it },
                        onValueChangeFinished = { scrub?.let { player.seekTo(it.toLong()) }; scrub = null },
                        valueRange = 0f..dur.toFloat(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatDuration((scrub ?: pos.toFloat()).toLong()), color = Color.White, style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.weight(1f))
                        Text(formatDuration(dur), color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        if (locked && controls) {
            FilledTonalIconButton({ locked = false }, Modifier.align(Alignment.CenterStart).padding(24.dp).size(56.dp)) {
                Icon(Icons.Filled.LockOpen, stringResource(R.string.unlock))
            }
        }

        hud?.let { h ->
            Row(
                Modifier.align(Alignment.Center).clip(CircleShape).background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                h.icon?.let { Icon(it, null, tint = Color.White) }
                Text(h.text, color = Color.White, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** Compact 40dp icon button used by the player's tool pill. */
@Composable
private fun ToolButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    IconButton(onClick, Modifier.size(40.dp)) { content() }
}
