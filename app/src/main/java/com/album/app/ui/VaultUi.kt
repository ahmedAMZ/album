package com.album.app.ui

import android.app.Activity
import android.os.CancellationSignal
import android.app.KeyguardManager
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.PlayerView
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.SelectAll
import com.album.app.util.formatDuration
import com.album.app.R
import com.album.app.data.Vault
import com.album.app.data.VaultItem
import com.album.app.util.PlayerFactory
import com.album.app.util.VaultBiometric
import com.album.app.util.VaultDataSource
import com.album.app.util.findActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SetupMode { FIRST, CHANGE, RESET }
private enum class Step { INTRO, VERIFY, DRAW, CONFIRM, DONE }

/**
 * Everything of the private vault that opens as a full screen: unlock, the contents, the viewer. The screen can not be
 * captured or shown in the recent-apps list, and the vault locks again as soon as it is closed or the app is left.
 */
@Composable
fun VaultHost(onClose: () -> Unit) {
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        val w = ctx.findActivity()?.window
        w?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            w?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            Vault.lock()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { Vault.lock() }
    var changing by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize()) {
        when {
            !Vault.hasPattern -> PatternSetupFlow(SetupMode.FIRST, onDone = { Vault.enable(true) }, onClose = onClose)
            changing -> PatternSetupFlow(SetupMode.CHANGE, onDone = { changing = false }, onClose = { changing = false })
            !Vault.unlocked -> VaultLockScreen(onClose)
            else -> VaultHome(onClose, onChangePattern = { changing = true })
        }
    }
}

// ============================================================================================ pattern screens

@Composable
private fun PatternScaffold(
    icon: ImageVector, title: String, hint: String, hintIsError: Boolean = false,
    onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp)) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                hint, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                color = if (hintIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.heightIn(min = 52.dp),
            )
            Spacer(Modifier.height(20.dp))
            content()
        }
    }
}

private val PatternSize = Modifier.fillMaxWidth(0.8f).widthIn(max = 320.dp)

/** First setup, changing the pattern, and choosing a new one after "forgot pattern". */
@Composable
fun PatternSetupFlow(mode: SetupMode, onDone: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember {
        mutableStateOf(
            when (mode) { SetupMode.FIRST -> Step.INTRO; SetupMode.CHANGE -> Step.VERIFY; SetupMode.RESET -> Step.DRAW },
        )
    }
    var first by remember { mutableStateOf<List<Int>>(emptyList()) }
    var msg by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf(false) }
    var resetKey by remember { mutableIntStateOf(0) }

    fun flash(text: String) {
        msg = text; err = true
        scope.launch { delay(1000); err = false; msg = null; resetKey++ }
    }
    BackHandler { if (step == Step.CONFIRM) { step = Step.DRAW; resetKey++ } else onClose() }

    Surface(Modifier.fillMaxSize()) {
        when (step) {
            Step.INTRO -> Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp)) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.Shield, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.vault_intro_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(20.dp))
                    IntroCard(stringResource(R.string.vault_intro_how), MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.height(12.dp))
                    IntroCard(stringResource(R.string.vault_intro_use), MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.height(12.dp))
                    IntroCard(stringResource(R.string.vault_intro_warn), MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
                    Spacer(Modifier.height(16.dp))
                }
                Button({ step = Step.DRAW }, Modifier.fillMaxWidth().padding(bottom = 16.dp)) { Text(stringResource(R.string.vault_continue)) }
            }

            Step.VERIFY -> PatternScaffold(
                Icons.Outlined.Lock, stringResource(R.string.vault_change_pattern), msg ?: stringResource(R.string.vault_current_hint), err, onClose,
            ) {
                PatternLock(PatternSize, error = err, enabled = !err, resetKey = resetKey) { p ->
                    scope.launch {
                        when (val r = withContext(Dispatchers.Default) { Vault.check(p) }) {
                            Vault.Check.Ok -> { step = Step.DRAW; resetKey++ }
                            Vault.Check.Wrong -> flash(ctx.getString(R.string.vault_wrong))
                            is Vault.Check.Locked -> flash(ctx.getString(R.string.vault_locked_for, r.seconds))
                        }
                    }
                }
            }

            Step.DRAW -> PatternScaffold(
                Icons.Outlined.Lock,
                stringResource(if (mode == SetupMode.FIRST) R.string.vault_draw_title else R.string.vault_new_title),
                msg ?: stringResource(R.string.vault_draw_hint), err, onClose,
            ) {
                PatternLock(PatternSize, error = err, enabled = !err, resetKey = resetKey) { p ->
                    if (p.size < 4) flash(ctx.getString(R.string.vault_too_short)) else { first = p; step = Step.CONFIRM; resetKey++ }
                }
            }

            Step.CONFIRM -> PatternScaffold(
                Icons.Outlined.Lock, stringResource(R.string.vault_confirm_title),
                msg ?: stringResource(R.string.vault_confirm_hint), err, { step = Step.DRAW; resetKey++ },
            ) {
                PatternLock(PatternSize, error = err, enabled = !err, resetKey = resetKey) { p ->
                    if (p == first) {
                        scope.launch { withContext(Dispatchers.Default) { Vault.setPattern(p) }; step = Step.DONE }
                    } else flash(ctx.getString(R.string.vault_mismatch))
                }
                Spacer(Modifier.height(8.dp))
                TextButton({ step = Step.DRAW; resetKey++ }) { Text(stringResource(R.string.vault_start_over)) }
            }

            Step.DONE -> Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Filled.CheckCircle, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(if (mode == SetupMode.CHANGE) R.string.vault_changed else R.string.vault_ready_title),
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                )
                if (mode != SetupMode.CHANGE) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.vault_ready_body), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(24.dp))
                Button(onDone) { Text(stringResource(R.string.vault_done)) }
            }
        }
    }
}

@Composable
private fun IntroCard(text: String, container: Color, content: Color) {
    Surface(shape = RoundedCornerShape(20.dp), color = container, contentColor = content, modifier = Modifier.fillMaxWidth()) {
        Text(text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun VaultLockScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf(false) }
    var resetKey by remember { mutableIntStateOf(0) }
    var resetting by remember { mutableStateOf(false) }

    if (resetting) {
        ForgotFlow(onFinished = { resetting = false }, onClose = { resetting = false })
        return
    }
    BackHandler(onBack = onClose)

    // Fingerprint: asked as soon as the lock screen opens (if it is turned on in Settings); the pattern always works too.
    val bioAvailable = remember { VaultBiometric.available(ctx) }
    val bioOn = Vault.biometric && bioAvailable
    val bioTitle = stringResource(R.string.vault_bio_prompt_title)
    val bioSub = stringResource(R.string.vault_bio_prompt_sub)
    val bioCancel = stringResource(R.string.vault_bio_cancel)
    var signal by remember { mutableStateOf<CancellationSignal?>(null) }
    fun askFinger() {
        signal?.cancel()
        signal = VaultBiometric.prompt(ctx, bioTitle, bioSub, bioCancel, onSuccess = { scope.launch { Vault.unlock() } })
    }
    LaunchedEffect(bioOn) { if (bioOn) askFinger() }
    DisposableEffect(Unit) { onDispose { signal?.cancel() } }

    PatternScaffold(
        Icons.Filled.Lock, stringResource(R.string.vault_title), msg ?: stringResource(R.string.vault_unlock_hint), err, onClose,
    ) {
        PatternLock(PatternSize, error = err, enabled = !err, resetKey = resetKey) { p ->
            scope.launch {
                val r = withContext(Dispatchers.Default) { Vault.check(p) }
                when (r) {
                    Vault.Check.Ok -> Vault.unlock()
                    else -> {
                        msg = if (r is Vault.Check.Locked) ctx.getString(R.string.vault_locked_for, r.seconds) else ctx.getString(R.string.vault_wrong)
                        err = true
                        delay(1000)
                        err = false
                        resetKey++
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (bioOn) {
            TextButton({ askFinger() }) {
                Icon(Icons.Filled.Fingerprint, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vault_bio_use))
            }
        }
        TextButton({ signal?.cancel(); resetting = true }) { Text(stringResource(R.string.vault_forgot)) }
    }
}

/** Forgot the pattern: prove it is you with the phone's own screen lock, then choose a new pattern. Nothing in the vault is touched. */
@Composable
private fun ForgotFlow(onFinished: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var verified by remember { mutableStateOf(false) }
    var noLock by remember { mutableStateOf(false) }
    val title = stringResource(R.string.vault_reset_unlock_title)
    val desc = stringResource(R.string.vault_reset_unlock_desc)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) verified = true
    }
    if (verified) {
        PatternSetupFlow(SetupMode.RESET, onDone = { scope.launch { Vault.unlock() }; onFinished() }, onClose = onClose)
        return
    }
    BackHandler(onBack = onClose)
    PatternScaffold(Icons.Outlined.Refresh, stringResource(R.string.vault_reset_title), stringResource(R.string.vault_reset_body), false, onClose) {
        if (noLock) {
            Text(stringResource(R.string.vault_no_lock), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
        }
        Button({
            val km = ctx.getSystemService(KeyguardManager::class.java)
            @Suppress("DEPRECATION")
            val i = if (km != null && km.isDeviceSecure) km.createConfirmDeviceCredentialIntent(title, desc) else null
            if (i == null) noLock = true else launcher.launch(i)
        }) { Text(stringResource(R.string.vault_reset_confirm)) }
    }
}

// ============================================================================================ contents

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun VaultHome(onClose: () -> Unit, onChangePattern: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val everything = Vault.items.sortedByDescending { it.taken }
    var filter by remember { mutableIntStateOf(0) }          // 0 all, 1 photos, 2 videos
    val list = when (filter) {
        1 -> everything.filter { !it.isVideo }
        2 -> everything.filter { it.isVideo }
        else -> everything
    }
    var askRestoreAll by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var viewing by remember { mutableIntStateOf(-1) }
    var askDelete by remember { mutableStateOf<List<VaultItem>?>(null) }
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { Vault.ensureLoaded() }
    BackHandler {
        when {
            viewing >= 0 -> viewing = -1
            selected.isNotEmpty() -> selected = emptySet()
            else -> onClose()
        }
    }

    fun restore(targets: List<VaultItem>) {
        busy = true
        scope.launch {
            var ok = 0
            targets.forEach { if (Vault.restore(ctx, it)) ok++ }
            busy = false
            selected = emptySet()
            Toast.makeText(ctx, ctx.getString(R.string.vault_restored, ok), Toast.LENGTH_SHORT).show()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ if (selected.isNotEmpty()) selected = emptySet() else onClose() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.vault_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (selected.isNotEmpty()) stringResource(R.string.vault_selected, selected.size)
                        else stringResource(R.string.items_count, everything.size),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, null) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_change_pattern)) },
                            leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                            onClick = { menu = false; onChangePattern() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_lock_now)) },
                            leadingIcon = { Icon(Icons.Outlined.LockOpen, null) },
                            onClick = { menu = false; onClose() },
                        )
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (everything.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(R.string.hid_all, R.string.hid_photos, R.string.hid_videos).forEachIndexed { i, label ->
                        FilterChip(filter == i, { filter = i; selected = emptySet() }, label = { Text(stringResource(label)) })
                    }
                }
            }
            if (everything.isNotEmpty() && list.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.hid_nothing_here), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (list.isEmpty()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Outlined.Shield, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.vault_empty_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.vault_empty_body), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyVerticalGrid(
                    GridCells.Adaptive(104.dp), Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(list, key = { it.id }) { item ->
                        VaultCell(
                            item, item.id in selected, selected.isNotEmpty(),
                            onClick = {
                                if (selected.isNotEmpty()) selected = if (item.id in selected) selected - item.id else selected + item.id
                                else viewing = list.indexOf(item)
                            },
                            onLong = { selected = selected + item.id },
                        )
                    }
                }
            }
            if (everything.isNotEmpty()) {
                val targets = list.filter { it.id in selected }
                val allPicked = list.isNotEmpty() && targets.size == list.size
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp)) {
                        BarAction(
                            if (allPicked) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                            stringResource(if (allPicked) R.string.hid_select_none else R.string.hid_select_all),
                            list.isNotEmpty() && !busy, Modifier.weight(1f),
                        ) { selected = if (allPicked) emptySet() else list.mapTo(HashSet()) { it.id } }
                        BarAction(Icons.Outlined.Restore, stringResource(R.string.vault_restore_short), targets.isNotEmpty() && !busy, Modifier.weight(1f)) {
                            restore(targets)
                        }
                        BarAction(Icons.Outlined.LockOpen, stringResource(R.string.vault_restore_all), !busy, Modifier.weight(1f)) {
                            askRestoreAll = true
                        }
                        BarAction(Icons.Outlined.Delete, stringResource(R.string.delete), targets.isNotEmpty() && !busy, Modifier.weight(1f)) {
                            askDelete = targets
                        }
                    }
                }
            }
        }

        if (viewing >= 0 && list.isNotEmpty()) {
            VaultViewer(
                list, viewing, onClose = { viewing = -1 },
                onRestore = { restore(listOf(it)) },
                onDelete = { askDelete = listOf(it) },
            )
        }
    }

    if (askRestoreAll) {
        AlertDialog(
            onDismissRequest = { askRestoreAll = false },
            title = { Text(stringResource(R.string.vault_restore_all)) },
            text = { Text(stringResource(R.string.vault_restore_all_body, everything.size)) },
            confirmButton = {
                TextButton({ askRestoreAll = false; restore(everything.toList()) }) { Text(stringResource(R.string.vault_restore)) }
            },
            dismissButton = { TextButton({ askRestoreAll = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    askDelete?.let { targets ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text(stringResource(R.string.vault_delete_title)) },
            text = { Text(stringResource(R.string.vault_delete_body, targets.size)) },
            confirmButton = {
                TextButton({
                    askDelete = null
                    scope.launch { targets.forEach { Vault.delete(it) }; selected = emptySet() }
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ askDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultCell(item: VaultItem, selected: Boolean, selecting: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val bmp by produceState<ImageBitmap?>(null, item.id) {
        value = withContext(Dispatchers.IO) { Vault.thumb(item)?.asImageBitmap() }
    }
    Box(
        Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(onClick = onClick, onLongClick = onLong),
    ) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (item.isVideo) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(5.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.PlayCircle, null, Modifier.size(14.dp), tint = Color.White)
                Text(formatDuration(item.durationMs), style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
        if (selected) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
        if (selecting) {
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null,
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
            )
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VaultViewer(
    list: List<VaultItem>, start: Int, onClose: () -> Unit,
    onRestore: (VaultItem) -> Unit, onDelete: (VaultItem) -> Unit,
) {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, list.lastIndex)) { list.size }
    val current = list[pager.currentPage.coerceIn(0, list.lastIndex)]
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { list.getOrNull(it)?.id ?: it }) { i ->
            val item = list[i]
            if (item.isVideo) VaultVideo(item, active = pager.settledPage == i) else VaultImage(item)
        }
        Row(
            Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
            Text(current.name, Modifier.weight(1f), color = Color.White, maxLines = 1, style = MaterialTheme.typography.titleMedium)
            IconButton({ onRestore(current) }) { Icon(Icons.Outlined.Restore, stringResource(R.string.vault_restore), tint = Color.White) }
            IconButton({ onDelete(current) }) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete), tint = Color.White) }
        }
    }
}

@Composable
private fun VaultImage(item: VaultItem) {
    val bmp by produceState<ImageBitmap?>(null, item.id) {
        value = withContext(Dispatchers.IO) { Vault.fullImage(item)?.asImageBitmap() }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var off by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) {
            CircularProgressIndicator(color = Color.White)
        } else {
            Image(
                b, item.name, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        // two fingers (or one finger on a zoomed picture) zoom and move; otherwise the pager swipes
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val ev = awaitPointerEvent()
                                if (ev.changes.count { it.pressed } >= 2 || scale > 1f) {
                                    scale = (scale * ev.calculateZoom()).coerceIn(1f, 5f)
                                    off = if (scale > 1f) off + ev.calculatePan() else Offset.Zero
                                    ev.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } while (ev.changes.any { it.pressed })
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; off = Offset.Zero } else scale = 2.5f })
                    }
                    .graphicsLayer { scaleX = scale; scaleY = scale; translationX = off.x; translationY = off.y },
            )
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VaultVideo(item: VaultItem, active: Boolean) {
    val ctx = LocalContext.current
    if (!active) {
        val bmp by produceState<ImageBitmap?>(null, item.id) { value = withContext(Dispatchers.IO) { Vault.thumb(item)?.asImageBitmap() } }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
        return
    }
    val player = remember(item.id) {
        PlayerFactory.create(ctx, 0).apply {
            val src = ProgressiveMediaSource.Factory(DataSource.Factory { VaultDataSource() }, DefaultExtractorsFactory())
                .createMediaSource(MediaItem.Builder().setUri("vault://${item.id}").setMimeType(item.mime).build())
            setMediaSource(src)
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    AndroidView(
        factory = { c -> PlayerView(c).apply { this.player = player; useController = true } },
        update = { it.player = player },
        modifier = Modifier.fillMaxSize(),
    )
}
