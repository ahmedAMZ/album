package com.album.app.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.album.app.R
import com.album.app.data.Media
import com.album.app.util.formatDuration

private enum class HiddenFilter(val label: Int) {
    ALL(R.string.hid_all), PHOTOS(R.string.hid_photos), VIDEOS(R.string.hid_videos), FOLDERS(R.string.hid_folders)
}

/** Hidden folders and files: filter, preview, select and show them again from the bar at the bottom. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HiddenPage(vm: MainViewModel, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val allFiles by vm.hiddenFiles.collectAsStateWithLifecycle()
    val allFolders by vm.hiddenFolders.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf(HiddenFilter.ALL) }
    var pickedFiles by remember { mutableStateOf(emptySet<Long>()) }
    var pickedFolders by remember { mutableStateOf(emptySet<Long>()) }
    var preview by remember { mutableStateOf<Media?>(null) }
    var confirmAll by remember { mutableStateOf(false) }

    val files = remember(allFiles, filter) {
        allFiles.filter {
            when (filter) {
                HiddenFilter.ALL -> true
                HiddenFilter.PHOTOS -> !it.isVideo
                HiddenFilter.VIDEOS -> it.isVideo
                HiddenFilter.FOLDERS -> false
            }
        }.sortedByDescending { it.dateTaken }
    }
    val folders = if (filter == HiddenFilter.ALL || filter == HiddenFilter.FOLDERS) allFolders else emptyList()

    val picked = pickedFiles.size + pickedFolders.size
    val shown = files.size + folders.size
    val allPicked = shown > 0 && files.all { it.id in pickedFiles } && folders.all { it.id in pickedFolders }

    fun clear() { pickedFiles = emptySet(); pickedFolders = emptySet() }
    fun done(count: Int) = Toast.makeText(ctx, ctx.getString(R.string.hid_done, count), Toast.LENGTH_SHORT).show()
    fun toggleFile(id: Long) { pickedFiles = if (id in pickedFiles) pickedFiles - id else pickedFiles + id }
    fun toggleFolder(id: Long) { pickedFolders = if (id in pickedFolders) pickedFolders - id else pickedFolders + id }

    BackHandler(enabled = picked > 0) { clear() }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            Spacer(Modifier.width(4.dp))
            Column {
                Text(stringResource(R.string.hidden_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    if (picked > 0) stringResource(R.string.selected_count, picked)
                    else stringResource(R.string.hidden_body, allFolders.size, allFiles.size),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (allFiles.isEmpty() && allFolders.isEmpty()) {
            EmptyState(stringResource(R.string.hidden_empty), Modifier.weight(1f))
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HiddenFilter.entries.forEach { f ->
                    FilterChip(filter == f, { filter = f; clear() }, label = { Text(stringResource(f.label), maxLines = 1) })
                }
            }
            if (shown == 0) {
                EmptyState(stringResource(R.string.hid_nothing_here), Modifier.weight(1f))
            } else {
                Text(
                    stringResource(R.string.hid_hint), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(96.dp), modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (folders.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Section(stringResource(R.string.hidden_folders, folders.size)) }
                        items(folders, key = { "f${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { f ->
                            val on = f.id in pickedFolders
                            ListItem(
                                leadingContent = {
                                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))) { Thumb(f.cover, 256, Modifier.fillMaxSize()) }
                                },
                                headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text(stringResource(R.string.items_count, f.count)) },
                                trailingContent = { Checkbox(on, { toggleFolder(f.id) }) },
                                colors = ListItemDefaults.colors(
                                    containerColor = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                                ),
                                modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable { toggleFolder(f.id) },
                            )
                        }
                    }
                    if (files.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Section(stringResource(R.string.hidden_files, files.size)) }
                        items(files, key = { "m${it.id}" }) { m ->
                            val on = m.id in pickedFiles
                            Box(
                                Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .combinedClickable(onClick = { toggleFile(m.id) }, onLongClick = { preview = m }),
                            ) {
                                Thumb(m, 256, Modifier.fillMaxSize())
                                if (on) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)))
                                Icon(
                                    if (on) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null,
                                    Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp),
                                    tint = if (on) MaterialTheme.colorScheme.primary else Color.White,
                                )
                                if (m.isVideo) VideoBadge(m, Modifier.align(Alignment.BottomStart))
                            }
                        }
                    }
                }
            }

            // always at the bottom: the buttons that bring things back
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp, horizontal = 8.dp)) {
                    BarAction(
                        if (allPicked) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                        stringResource(if (allPicked) R.string.hid_select_none else R.string.hid_select_all), shown > 0, Modifier.weight(1f),
                    ) {
                        if (allPicked) clear()
                        else { pickedFiles = files.mapTo(HashSet()) { it.id }; pickedFolders = folders.mapTo(HashSet()) { it.id } }
                    }
                    BarAction(
                        Icons.Outlined.Visibility,
                        if (picked > 0) stringResource(R.string.hidden_show_selected, picked) else stringResource(R.string.hid_show),
                        picked > 0, Modifier.weight(1f),
                    ) {
                        val n = picked
                        vm.showHidden(pickedFiles, pickedFolders); clear(); done(n)
                    }
                    BarAction(Icons.Outlined.VisibilityOff, stringResource(R.string.hidden_show_all), true, Modifier.weight(1f)) { confirmAll = true }
                }
            }
        }
    }

    preview?.let { m ->
        Dialog(onDismissRequest = { preview = null }) {
            Surface(shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(Color.Black)) {
                        Thumb(m, 512, Modifier.fillMaxSize(), ContentScale.Fit)
                        if (m.isVideo) VideoBadge(m, Modifier.align(Alignment.BottomStart))
                    }
                    Text(m.name, Modifier.padding(vertical = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton({ preview = null }) { Text(stringResource(R.string.cancel)) }
                        Button({
                            vm.showHidden(listOf(m.id), emptyList()); pickedFiles = pickedFiles - m.id; preview = null; done(1)
                        }) { Text(stringResource(R.string.hid_show)) }
                    }
                }
            }
        }
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text(stringResource(R.string.hidden_show_all)) },
            text = { Text(stringResource(R.string.hid_confirm_all, allFolders.size, allFiles.size)) },
            confirmButton = {
                TextButton({
                    val n = allFiles.size + allFolders.size
                    confirmAll = false; vm.showAllHidden(); clear(); done(n)
                }) { Text(stringResource(R.string.hid_show)) }
            },
            dismissButton = { TextButton({ confirmAll = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Section(title: String) {
    Text(title, Modifier.padding(8.dp, 8.dp, 8.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun EmptyState(text: String, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.VisibilityOff, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(16.dp))
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun VideoBadge(m: Media, modifier: Modifier) {
    Row(
        modifier.padding(5.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.PlayArrow, null, Modifier.size(14.dp), tint = Color.White)
        Text(formatDuration(m.durationMs), style = MaterialTheme.typography.labelSmall, color = Color.White)
    }
}

@Composable
internal fun BarAction(icon: ImageVector, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = color)
        Text(label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
