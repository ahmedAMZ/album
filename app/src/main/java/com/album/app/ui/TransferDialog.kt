package com.album.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SdCard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.album.app.R
import com.album.app.data.FileOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Full-screen folder browser: pick a storage or album, drill into sub-folders, create folders, then move/copy here. */
@Composable
fun TransferDialog(
    move: Boolean, count: Int, albumDirs: List<File>, topInset: Dp, bottomInset: Dp,
    onConfirm: (File) -> Unit, onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val volumes = remember { FileOps.volumes(ctx) }
    var dir by remember { mutableStateOf<File?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var folderName by remember { mutableStateOf("") }

    val children by produceState(emptyList<File>(), dir, refresh) {
        val d = dir
        value = if (d == null) emptyList() else withContext(Dispatchers.IO) {
            d.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: emptyList()
        }
    }

    fun goUp() {
        val d = dir ?: return
        dir = if (volumes.any { it.dir.path == d.path }) null else d.parentFile
    }

    Dialog(
        onDismissRequest = { if (dir != null) goUp() else onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(top = topInset, bottom = bottomInset)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ if (dir != null) goUp() else onDismiss() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(if (move) R.string.transfer_move_title else R.string.transfer_copy_title, count),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            dir?.path ?: stringResource(R.string.choose_location),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                HorizontalDivider()

                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    if (dir == null) {
                        item(key = "h-storage") { SectionLabel(stringResource(R.string.storage)) }
                        items(volumes, key = { "v-" + it.dir.path }) { v ->
                            DirRow(
                                title = if (v.primary) stringResource(R.string.storage_phone) else stringResource(R.string.storage_sd) + " · " + v.label,
                                subtitle = v.dir.path, sd = !v.primary, phone = v.primary,
                            ) { dir = v.dir }
                        }
                        if (albumDirs.isNotEmpty()) {
                            item(key = "h-albums") { SectionLabel(stringResource(R.string.albums)) }
                            items(albumDirs, key = { "a-" + it.path }) { d ->
                                DirRow(d.name, d.path, sd = FileOps.isRemovablePath(d.path), phone = false) { dir = d }
                            }
                        }
                    } else {
                        if (children.isEmpty()) {
                            item(key = "empty") {
                                Text(
                                    stringResource(R.string.no_subfolders), Modifier.padding(24.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        items(children, key = { it.path }) { d -> DirRow(d.name, null, sd = false, phone = false) { dir = d } }
                    }
                }

                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton({ folderName = ""; creating = true }, enabled = dir != null) {
                        Icon(Icons.Outlined.CreateNewFolder, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.new_folder))
                    }
                    Spacer(Modifier.weight(1f))
                    Button({ dir?.let(onConfirm) }, enabled = dir != null) {
                        Text(stringResource(if (move) R.string.move_here else R.string.copy_here))
                    }
                }
            }
        }
    }

    if (creating) {
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(stringResource(R.string.new_folder)) },
            text = {
                OutlinedTextField(
                    value = folderName, onValueChange = { folderName = it }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.folder_name)) },
                )
            },
            confirmButton = {
                TextButton({
                    val clean = folderName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    val parent = dir
                    if (clean.isNotEmpty() && parent != null) {
                        val f = File(parent, clean)
                        if (f.isDirectory || f.mkdirs()) { dir = f; refresh++ }
                    }
                    creating = false
                }) { Text(stringResource(R.string.create)) }
            },
            dismissButton = { TextButton({ creating = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text, Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun DirRow(title: String, subtitle: String?, sd: Boolean, phone: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            when { phone -> Icons.Outlined.PhoneAndroid; sd -> Icons.Outlined.SdCard; else -> Icons.Outlined.Folder },
            null, tint = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
