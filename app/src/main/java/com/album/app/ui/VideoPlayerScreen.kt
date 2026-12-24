package com.album.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.animation.core.animate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.positionChanged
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
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import com.album.app.R
import com.album.app.data.Media
import com.album.app.util.PlayerFactory
import com.album.app.util.VideoProbe
import com.album.app.util.findActivity
import com.album.app.util.formatDuration
import com.album.app.util.saveJpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class Hud(val icon: ImageVector?, val text: String)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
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
    // The video is looked at first: a video the phone's chip cannot decode starts directly with the decoder that can.
    var level by remember(media.id) { mutableIntStateOf(VideoProbe.startLevel(ctx, media.uri, "${media.id}:${media.size}")) }
    var retry by remember { mutableIntStateOf(0) }
    var resumeAt by remember { mutableLongStateOf(-1L) }
    var userRate by remember(media.id) { mutableFloatStateOf(1f) }    // the speed chosen by press-and-hold / the menu; kept if the player is rebuilt
    val player = remember(level, retry) {
        PlayerFactory.create(ctx, level).apply {
            setMediaItem(MediaItem.fromUri(media.uri))
            if (userRate != 1f) setPlaybackSpeed(userRate)
            prepare()
            val saved = if (resumeAt >= 0) resumeAt else prefs.getLong(media.id.toString(), 0L)
            if (saved > 0) seekTo(saved)
            playWhenReady = true
        }
    }

    var playing by remember { mutableStateOf(true) }
    var ended by remember(player) { mutableStateOf(false) }         // reached the end: offer to play it again
    fun replay() { player.seekTo(0L); player.play() }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(media.durationMs.coerceAtLeast(1L)) }
    var locked by remember { mutableStateOf(false) }
    var landscape by remember { mutableStateOf(false) }
    var hud by remember { mutableStateOf<Hud?>(null) }
    // Press-and-hold changes the speed one step at a time (right half = faster, left half = slower) only WHILE the finger is
    // down; lifting it brings back the speed that was playing before. These drive the little effect that shows each change.
    var fxVisible by remember { mutableStateOf(false) }
    var fxDir by remember { mutableIntStateOf(1) }
    var fxRate by remember { mutableFloatStateOf(1f) }
    var zoom by remember { mutableFloatStateOf(1f) }                // two-finger zoom of the picture
    var pan by remember { mutableStateOf(Offset.Zero) }
    val playerNow by rememberUpdatedState(player)
    fun speedStep(dir: Int) {
        val p = playerNow
        val cur = p.playbackParameters.speed
        val next = if (dir > 0) (SpeedLadder.firstOrNull { it > cur + 0.01f } ?: SpeedLadder.last())
        else (SpeedLadder.lastOrNull { it < cur - 0.01f } ?: SpeedLadder.first())
        p.setPlaybackSpeed(next)
        fxDir = dir; fxRate = next; fxVisible = true
    }
    var speedMenu by remember { mutableStateOf(false) }
    var scrub by remember { mutableStateOf<Float?>(null) }

    // Heavy videos often do not fail with an error: the chip "accepts" them and then shows nothing, or a slide show.
    // So two watchdogs also move to the next decoder family when no picture appears, or when many frames are dropped.
    var gotFrame by remember(player) { mutableStateOf(false) }
    fun escalate() {
        if (level < 2) {
            resumeAt = player.currentPosition
            level += 1
            Toast.makeText(ctx, R.string.video_heavy_mode, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(player) {
        delay(4500)
        if (!gotFrame && player.playWhenReady && player.playbackState != Player.STATE_ENDED &&
            player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
        ) escalate()
    }

    DisposableEffect(player) {
        val drops = object : AnalyticsListener {
            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                if (droppedFrames >= 40 && elapsedMs <= 4000) escalate()        // at least ~10 frames a second lost: far too slow
            }
        }
        player.addAnalyticsListener(drops)
        val l = object : Player.Listener {
            override fun onPlaybackParametersChanged(pp: androidx.media3.common.PlaybackParameters) { userRate = pp.speed }
            override fun onRenderedFirstFrame() { gotFrame = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                ended = state == Player.STATE_ENDED
                if (state == Player.STATE_READY) { dur = player.duration.coerceAtLeast(1L) }
            }
            override fun onPlayerError(e: PlaybackException) {
                // No error page is shown. If the hardware decoder fails, quietly retry with software decoders, then with FFmpeg.
                if (level < 2) {
                    resumeAt = player.currentPosition
                    level += 1
                }
            }
        }
        player.addListener(l)
        onDispose {
            val p = player.currentPosition
            prefs.edit().putLong(media.id.toString(), if (dur - p > 5000) p else 0L).apply()
            player.removeListener(l)
            player.removeAnalyticsListener(drops)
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

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    LaunchedEffect(player) { while (true) { pos = player.currentPosition; delay(250) } }
    LaunchedEffect(controls, playing, scrub) { if (controls && playing && scrub == null) { delay(3500); onControls(false) } }
    LaunchedEffect(hud) { if (hud != null) { delay(900); hud = null } }
    LaunchedEffect(paused) { if (paused) player.pause() }
    BackHandler { if (!locked) onClose() }

    val controlsNow by rememberUpdatedState(controls)
    // A single tap shows the controls only after the double-tap window has passed, so seeking with a double tap never flashes them.
    var pendingShow by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val doubleTapWindow = androidx.compose.ui.platform.LocalViewConfiguration.current.doubleTapTimeoutMillis
    // in landscape the screen is short: the tool pill sits higher and the progress bar lower so neither touches the play buttons
    val landscapeScreen = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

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
            .instantTap(
                locked,
                onTap = {
                    pendingShow?.cancel()
                    if (controlsNow) onControls(false)          // hiding is still immediate
                    else pendingShow = scope.launch { delay(doubleTapWindow + 20); onControls(true) }
                },
                onSecondTap = { pendingShow?.cancel(); onControls(false) },     // seeking: keep the screen clear
                onDoubleTap = { o, sz ->
                    if (!locked) {
                        val back = o.x < sz.width / 2
                        player.seekTo((player.currentPosition + if (back) -10_000 else 10_000).coerceIn(0L, dur))
                        hud = Hud(if (back) Icons.Filled.Replay10 else Icons.Filled.Forward10, if (back) "−10s" else "+10s")
                    }
                },
            )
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
            }
            // press and hold: the RIGHT half speeds the video up one step, the LEFT half slows it down one step (holding on keeps
            // stepping). Lifting the finger puts the speed back to what it was before the press (normally 1x).
            .pointerInput(locked) {
                if (locked) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
                            if (ev.changes.size > 1 || c.isConsumed || !c.pressed || (c.position - down.position).getDistance() > slop) {
                                return@withTimeoutOrNull true
                            }
                        }
                        true
                    }
                    if (released != null) return@awaitEachGesture
                    val dir = if (down.position.x >= size.width / 2f) 1 else -1
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    val before = playerNow.playbackParameters.speed
                    try {
                        speedStep(dir)
                        while (true) {
                            val up = withTimeoutOrNull(900L) {
                                do { val ev = awaitPointerEvent() } while (ev.changes.any { it.pressed })
                                true
                            }
                            if (up != null) break
                            speedStep(dir)               // still holding: next step
                        }
                    } finally {
                        // also runs when the gesture is cancelled, so the video can never stay at the held speed
                        playerNow.setPlaybackSpeed(before)
                        fxVisible = false
                    }
                }
            }
            // two fingers: zoom (and move) the picture like a photo; one finger moves it while zoomed in
            .pointerInput(locked) {
                if (locked) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var touched = false
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.size > 1 || zoom > 1f) {
                            touched = true
                            val z = ev.calculateZoom()
                            val d = ev.calculatePan()
                            val ns = (zoom * z).coerceIn(0.8f, 6f)
                            val c = Offset(size.width / 2f, size.height / 2f)
                            var o = pan
                            if (ev.changes.size > 1) {
                                val centroid = ev.calculateCentroid(useCurrent = false)
                                o = ((centroid - c) - ((centroid - c - pan) / zoom) * ns) + d
                            } else o += d
                            zoom = ns
                            pan = if (ns <= 1f) Offset.Zero else {
                                val mx = size.width * (ns - 1f) / 2f
                                val my = size.height * (ns - 1f) / 2f
                                Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
                            }
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                    if (touched && zoom < 1f) {
                        val from = zoom
                        scope.launch { animate(from, 1f, animationSpec = tween(180)) { v, _ -> zoom = v }; zoom = 1f; pan = Offset.Zero }
                    }
                }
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
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom; scaleY = zoom
                translationX = pan.x; translationY = pan.y
            },
        )

        AnimatedVisibility(
            visible = fxVisible,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn(tween(120)), exit = fadeOut(tween(220)),
        ) {
            SpeedEffect(fxRate, fxDir)
        }


        AnimatedVisibility(controls && !locked, enter = fadeIn(tween(140)), exit = fadeOut(tween(90))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f))) {
                // Back button + title come from the viewer's top bar; the video tools sit together in one light pill just below it.
                Surface(
                    Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = if (landscapeScreen) 56.dp else 80.dp),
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
                    FilledIconButton({ if (ended) replay() else if (playing) player.pause() else player.play() }, Modifier.size(72.dp)) {
                        Icon(
                            if (ended) Icons.Filled.Replay else if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            if (ended) stringResource(R.string.replay_video) else null, Modifier.size(40.dp),
                        )
                    }
                    IconButton({ player.seekTo((player.currentPosition + 10_000).coerceAtMost(dur)) }, Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Forward10, null, Modifier.size(36.dp), tint = Color.White)
                    }
                }

                // Sits right ABOVE the viewer's floating button bar.
                Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = if (landscapeScreen) 60.dp else 76.dp)) {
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

        // The video is over and the controls are hidden: the replay button shows on its own.
        if (ended && !controls && !locked) {
            FilledIconButton({ replay() }, Modifier.align(Alignment.Center).size(72.dp)) {
                Icon(Icons.Filled.Replay, stringResource(R.string.replay_video), Modifier.size(40.dp))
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


private val SpeedLadder = listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f)

/**
 * What you see when a press-and-hold changes the speed: a soft glow on the side that is pressed, and a pill at the top with
 * running arrows (the direction of the change) or a slow-motion icon (when the video is now slower than normal), and the
 * speed it is playing at now.
 */
@Composable
private fun SpeedEffect(rate: Float, dir: Int) {
    val up = dir > 0
    val t = rememberInfiniteTransition(label = "speedFx")
    val phase by t.animateFloat(0f, 3f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "phase")
    val pulse by t.animateFloat(0.55f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
    val label = (if (rate == rate.toInt().toFloat()) "${rate.toInt()}" else "$rate") + "x"
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.align(if (up) Alignment.CenterEnd else Alignment.CenterStart).fillMaxHeight().width(150.dp)
                .graphicsLayer { alpha = pulse }
                .background(
                    Brush.horizontalGradient(
                        if (up) listOf(Color.Transparent, Color.White.copy(alpha = 0.20f))
                        else listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f), Color.Transparent),
                    ),
                ),
        )
        Row(
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 24.dp)
                .clip(CircleShape).background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!up && rate < 1f) {
                Icon(Icons.Filled.SlowMotionVideo, null, tint = Color.White.copy(alpha = pulse), modifier = Modifier.size(20.dp))
            } else {
                Row {
                    repeat(3) { i ->
                        // a bright wave runs through the three arrows, in the direction of the change
                        val k = if (up) i else 2 - i
                        val d = ((phase - k) % 3f + 3f) % 3f
                        val a = (1f - d / 3f).coerceIn(0.25f, 1f)
                        Icon(
                            if (up) Icons.Filled.ChevronRight else Icons.Filled.ChevronLeft, null,
                            tint = Color.White.copy(alpha = a), modifier = Modifier.size(20.dp).offset(x = (-8 * i).dp),
                        )
                    }
                }
            }
            Text(label, color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
    }
}
