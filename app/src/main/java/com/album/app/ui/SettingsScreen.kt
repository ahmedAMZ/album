package com.album.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.foundation.lazy.grid.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.util.UpdateChecker
import com.album.app.util.UpdateInfo
import com.album.app.data.PrivateVaultStore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Image
import kotlinx.coroutines.launch

/** One entry of the "what's new" list. The texts live in strings.xml (first item of the array = title, the rest = changes). */
private class ChangelogEntry(val version: String, val array: Int)

// Newest first. To add a release: add an array in strings.xml (both languages), one line here, raise `base` in
// version.properties to the same number and update release-notes/en.txt + ar.txt (shown in the update window).
// The newest entry shows the exact installed build number (e.g. 1.7.123).
private val changelog = listOf(
    ChangelogEntry("1.7", R.array.changes_1_7),
    ChangelogEntry("1.6", R.array.changes_1_6),
    ChangelogEntry("1.5", R.array.changes_1_5),
    ChangelogEntry("1.4", R.array.changes_1_4),
    ChangelogEntry("1.3", R.array.changes_1_3),
    ChangelogEntry("1.2", R.array.changes_1_2),
    ChangelogEntry("1.1", R.array.changes_1_1),
    ChangelogEntry("1.0", R.array.changes_1_0),
)

private enum class UpdateStatus { IDLE, CHECKING, UP_TO_DATE, FAILED, NOT_CONFIGURED, FOUND }

@Composable
fun SettingsScreen(vm: MainViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showLog by remember { mutableStateOf(false) }
    var showHidden by remember { mutableStateOf(false) }
    var showVault by remember { mutableStateOf(false) }
    var vaultEnabled by remember { mutableStateOf(PrivateVaultStore(ctx).isEnabled()) }
    var patternMode by remember { mutableStateOf<String?>(null) } // setup, confirm, unlock, reset_verify, reset_setup, reset_confirm
    var firstPattern by remember { mutableStateOf<List<Int>>(emptyList()) }
    val hiddenFiles by vm.hiddenFiles.collectAsStateWithLifecycle()
    val hiddenFolders by vm.hiddenFolders.collectAsStateWithLifecycle()
    var tipsOn by remember { mutableStateOf(Tips.isEnabled(ctx)) }
    var status by remember { mutableStateOf(UpdateStatus.IDLE) }
    var found by remember { mutableStateOf<UpdateInfo?>(null) }
    val versionName = remember {
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
    }

    BackHandler { if (patternMode != null) patternMode = null else if (showLog) showLog = false else if (showHidden) showHidden = false else if (showVault) showVault = false else onClose() }

    Surface(Modifier.fillMaxSize()) {
        if (showLog) {
            ChangelogPage(versionName) { showLog = false }
        } else if (showVault) {
            PrivateVaultPage(onBack = { showVault = false })
        } else if (showHidden) {
            HiddenPage(vm) { showHidden = false }
        } else {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                PageHeader(stringResource(R.string.settings), onClose)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    // Tips: continue or stop for good
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Lightbulb, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.tips_setting_title)) },
                        supportingContent = { Text(stringResource(R.string.tips_setting_body)) },
                        trailingContent = { Switch(tipsOn, { tipsOn = it; Tips.setEnabled(ctx, it) }) },
                        modifier = Modifier.clickable { tipsOn = !tipsOn; Tips.setEnabled(ctx, tipsOn) },
                    )
                    // Make Album the default viewer
                    DefaultAppItem(vm)
                    // Independent Private Vault feature. Existing Hide behavior is intentionally untouched.
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Shield, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.private_vault)) },
                        supportingContent = { Text(stringResource(R.string.vault_setting_body)) },
                        trailingContent = { Switch(vaultEnabled, { enabled ->
                            vaultEnabled = enabled; PrivateVaultStore(ctx).setEnabled(enabled)
                            if (enabled && !PrivateVaultStore(ctx).hasPattern()) patternMode = "setup"
                        }) },
                        modifier = Modifier.clickable {
                            if (vaultEnabled) patternMode = if (PrivateVaultStore(ctx).hasPattern()) "unlock" else "setup"
                        },
                    )
                    if (vaultEnabled) {
                        ListItem(
                            leadingContent = { Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.primary) },
                            headlineContent = { Text(stringResource(R.string.vault_reset_pattern)) },
                            supportingContent = { Text(stringResource(R.string.vault_reset_pattern_body)) },
                            modifier = Modifier.clickable { patternMode = "reset_verify" },
                        )
                        ListItem(
                            leadingContent = { Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.primary) },
                            headlineContent = { Text(stringResource(R.string.vault_open)) },
                            supportingContent = { Text(stringResource(R.string.vault_pattern_required)) },
                            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                            modifier = Modifier.clickable { patternMode = if (PrivateVaultStore(ctx).hasPattern()) "unlock" else "setup" },
                        )
                    }
                    // Hidden pictures, videos and folders
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.VisibilityOff, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.hidden_title)) },
                        supportingContent = { Text(stringResource(R.string.hidden_body, hiddenFolders.size, hiddenFiles.size)) },
                        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        modifier = Modifier.clickable { showHidden = true },
                    )
                    // Check for updates now
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.SystemUpdate, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.settings_update_title)) },
                        supportingContent = {
                            Text(
                                stringResource(
                                    when (status) {
                                        UpdateStatus.IDLE -> R.string.settings_update_idle
                                        UpdateStatus.CHECKING -> R.string.update_checking
                                        UpdateStatus.UP_TO_DATE -> R.string.update_uptodate
                                        UpdateStatus.FAILED -> R.string.update_check_failed
                                        UpdateStatus.NOT_CONFIGURED -> R.string.update_not_configured
                                        UpdateStatus.FOUND -> R.string.update_found
                                    },
                                ),
                            )
                        },
                        trailingContent = {
                            if (status == UpdateStatus.CHECKING) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                        },
                        modifier = Modifier.clickable(enabled = status != UpdateStatus.CHECKING) {
                            status = UpdateStatus.CHECKING
                            scope.launch {
                                when (val r = UpdateChecker.checkNow(ctx)) {
                                    is UpdateChecker.CheckResult.Newer -> { found = r.info; status = UpdateStatus.FOUND }
                                    UpdateChecker.CheckResult.UpToDate -> status = UpdateStatus.UP_TO_DATE
                                    UpdateChecker.CheckResult.Failed -> status = UpdateStatus.FAILED
                                    UpdateChecker.CheckResult.NotConfigured -> status = UpdateStatus.NOT_CONFIGURED
                                }
                            }
                        },
                    )
                    // What changed in every version
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.NewReleases, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.changelog_title)) },
                        supportingContent = { Text(stringResource(R.string.changelog_body)) },
                        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        modifier = Modifier.clickable { showLog = true },
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.app_name)) },
                        supportingContent = { Text(stringResource(R.string.welcome_version, versionName)) },
                    )
                }
            }
        }
    }

    patternMode?.let { mode ->
        PatternDialog(mode = mode, onCancel = { patternMode = null }, onPattern = { nodes ->
            val store = PrivateVaultStore(ctx)
            when (mode) {
                "setup", "reset_setup" -> { firstPattern = nodes; patternMode = if (mode == "setup") "confirm" else "reset_confirm" }
                "confirm", "reset_confirm" -> {
                    if (nodes == firstPattern) {
                        store.setPattern(nodes)
                        Toast.makeText(ctx, ctx.getString(R.string.vault_pattern_saved), Toast.LENGTH_LONG).show()
                        patternMode = null
                        if (mode == "confirm") showVault = true
                    } else {
                        Toast.makeText(ctx, ctx.getString(R.string.vault_pattern_mismatch), Toast.LENGTH_LONG).show()
                        firstPattern = emptyList()
                        patternMode = if (mode == "confirm") "setup" else "reset_setup"
                    }
                }
                "unlock", "reset_verify" -> {
                    if (store.checkPattern(nodes)) {
                        if (mode == "unlock") { patternMode = null; showVault = true }
                        else {
                            Toast.makeText(ctx, ctx.getString(R.string.vault_reset_verified), Toast.LENGTH_SHORT).show()
                            patternMode = "reset_setup"
                        }
                    } else Toast.makeText(ctx, ctx.getString(R.string.vault_wrong_pattern), Toast.LENGTH_LONG).show()
                }
            }
        }) }
    found?.let { info -> UpdateDialog(info) { found = null; status = UpdateStatus.IDLE } }
}

@Composable
private fun PageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        Spacer(Modifier.width(4.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    }
}

/** Hidden folders and files: tick what should be shown again, or show everything at once. */
@Composable
private fun HiddenPage(vm: MainViewModel, onBack: () -> Unit) {
    val files by vm.hiddenFiles.collectAsStateWithLifecycle()
    val folders by vm.hiddenFolders.collectAsStateWithLifecycle()
    var pickedFiles by remember { mutableStateOf(emptySet<Long>()) }
    var pickedFolders by remember { mutableStateOf(emptySet<Long>()) }
    val picked = pickedFiles.size + pickedFolders.size
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        PageHeader(stringResource(R.string.hidden_title), onBack)
        if (files.isEmpty() && folders.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(32.dp), Alignment.Center) {
                Text(stringResource(R.string.hidden_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4), modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (folders.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.hidden_folders, folders.size), Modifier.padding(8.dp, 8.dp, 8.dp, 4.dp),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    items(folders, key = { "f${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { f ->
                        val on = f.id in pickedFolders
                        ListItem(
                            leadingContent = {
                                Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))) { Thumb(f.cover, 256, Modifier.fillMaxSize()) }
                            },
                            headlineContent = { Text(f.name, maxLines = 1) },
                            supportingContent = { Text(stringResource(R.string.items_count, f.count)) },
                            trailingContent = { Checkbox(on, null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { pickedFolders = if (on) pickedFolders - f.id else pickedFolders + f.id },
                        )
                    }
                }
                if (files.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.hidden_files, files.size), Modifier.padding(8.dp, 12.dp, 8.dp, 4.dp),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    items(files, key = { "m${it.id}" }) { m ->
                        val on = m.id in pickedFiles
                        Box(
                            Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable { pickedFiles = if (on) pickedFiles - m.id else pickedFiles + m.id },
                        ) {
                            Thumb(m, 256, Modifier.fillMaxSize())
                            if (on) {
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)))
                                Icon(Icons.Filled.CheckCircle, null, Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ vm.showAllHidden(); pickedFiles = emptySet(); pickedFolders = emptySet() }, Modifier.weight(1f)) {
                    Text(stringResource(R.string.hidden_show_all))
                }
                Button(
                    { vm.showHidden(pickedFiles, pickedFolders); pickedFiles = emptySet(); pickedFolders = emptySet() },
                    Modifier.weight(1f), enabled = picked > 0,
                ) { Text(stringResource(R.string.hidden_show_selected, picked)) }
            }
        }
    }
}

@Composable
private fun ChangelogPage(installed: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        PageHeader(stringResource(R.string.changelog_title), onBack)
        LazyColumn(
            Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.changelog_installed, installed),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            itemsIndexed(changelog) { index, entry ->
                val lines = remember(entry.array) { ctx.resources.getStringArray(entry.array).toList() }
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                                Text(if (index == 0 && installed.startsWith(entry.version)) installed else entry.version, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            }
                            if (index == 0) {
                                Text(stringResource(R.string.changelog_latest), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text(lines.firstOrNull().orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        lines.drop(1).forEach { line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("•", color = MaterialTheme.colorScheme.primary)
                                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun PatternDialog(mode: String, onCancel: () -> Unit, onPattern: (List<Int>) -> Unit) {
    val ctx = LocalContext.current
    var nodes by remember(mode) { mutableStateOf(emptyList<Int>()) }
    var drawing by remember(mode) { mutableStateOf(false) }
    val title = when (mode) {
        "setup", "reset_setup" -> stringResource(R.string.vault_create_pattern)
        "confirm", "reset_confirm" -> stringResource(R.string.vault_confirm_pattern)
        else -> stringResource(R.string.vault_enter_pattern)
    }
    AlertDialog(onDismissRequest = onCancel, title = { Text(title) }, text = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.vault_pattern_hint), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f).padding(8.dp)) {
                val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
                fun point(i: Int) = Offset(w * ((i % 3) + 0.5f) / 3f, h * ((i / 3) + 0.5f) / 3f)
                fun hit(pos: Offset): Int? {
                    val radius = minOf(w, h) / 7f
                    return (0..8).minByOrNull { (point(it) - pos).getDistance() }?.takeIf { (point(it) - pos).getDistance() <= radius }
                }
                val inactiveDot = MaterialTheme.colorScheme.onSurfaceVariant
                Canvas(Modifier.fillMaxSize().pointerInput(mode) {
                    detectDragGestures(onDragStart = { drawing = true; nodes = hit(it)?.let { n -> listOf(n) } ?: emptyList() },
                        onDragEnd = {
                            drawing = false
                            if (nodes.size >= 4) onPattern(nodes)
                            else Toast.makeText(ctx, ctx.getString(R.string.vault_pattern_too_short), Toast.LENGTH_SHORT).show()
                        },
                        onDragCancel = { drawing = false }) { change, _ ->
                        hit(change.position)?.let { n -> if (n !in nodes) nodes = nodes + n }
                        change.consume()
                    }
                }) {
                    val color = androidx.compose.ui.graphics.Color(0xFF4CAF50)
                    for (i in 0..8) {
                        val p = point(i)
                        if (i in nodes) drawCircle(color, radius = size.minDimension / 19f, center = p)
                        else drawCircle(inactiveDot, radius = size.minDimension / 24f, center = p, style = Stroke(width = 3.dp.toPx()))
                    }
                    if (nodes.size > 1) for (i in 0 until nodes.lastIndex) drawLine(color, point(nodes[i]), point(nodes[i + 1]), strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
                }
            }
            Text(stringResource(R.string.vault_pattern_count, nodes.size), Modifier.padding(top = 4.dp))
            TextButton(onClick = { nodes = emptyList() }) { Text(stringResource(R.string.clear)) }
        }
    }, confirmButton = { TextButton(onClick = { if (!drawing && nodes.size >= 4) onPattern(nodes) }, enabled = nodes.size >= 4 && !drawing) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun PrivateVaultPage(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { PrivateVaultStore(ctx) }
    var entries by remember { mutableStateOf(store.entries()) }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        PageHeader(stringResource(R.string.private_vault), onBack)
        Surface(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), color = Color(0xFFFFEBEE), shape = RoundedCornerShape(12.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.vault_security_warning), color = Color(0xFFB71C1C), fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.vault_restore_warning), color = Color(0xFFB71C1C), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (entries.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.vault_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyColumn(Modifier.weight(1f)) {
            items(entries, key = { it.id }) { entry ->
                ListItem(
                    leadingContent = { Icon(if (entry.isVideo) Icons.Outlined.Videocam else Icons.Outlined.Image, null) },
                    headlineContent = { Text(entry.name, maxLines = 1) },
                    supportingContent = { Text(stringResource(R.string.vault_private_storage)) },
                    trailingContent = { TextButton(onClick = {
                        if (store.restore(entry)) {
                            entries = store.entries()
                            Toast.makeText(ctx, ctx.getString(R.string.vault_restore_success), Toast.LENGTH_SHORT).show()
                        } else Toast.makeText(ctx, ctx.getString(R.string.vault_restore_failed), Toast.LENGTH_LONG).show()
                    }) { Text(stringResource(R.string.restore)) } },
                )
            }
        }
    }
}
