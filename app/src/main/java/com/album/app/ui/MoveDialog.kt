package com.album.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.data.Folder
import com.album.app.data.Media
import com.album.app.data.MediaActions

/** Pick (or create) the destination folder for "Move to". [onPick] receives a MediaStore relative path like "Pictures/Trips/". */
@Composable
fun MoveDialog(folders: List<Folder>, items: List<Media>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val targets = remember(folders) { folders.mapNotNull { f -> MediaActions.relativeDir(f.cover.path)?.let { f to it } } }
    val root = when {
        items.all { !it.isVideo } -> "Pictures/"
        items.all { it.isVideo } -> "Movies/"
        else -> "DCIM/"
    }

    if (creating) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.new_folder)) },
            text = {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.folder_name)) },
                )
            },
            confirmButton = {
                TextButton({
                    val clean = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    if (clean.isNotEmpty()) onPick("$root$clean/")
                }) { Text(stringResource(R.string.create)) }
            },
            dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.move_to)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.move_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp),
                    )
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        item(key = "__new") {
                            FolderRow(stringResource(R.string.new_folder), null, true) { creating = true }
                        }
                        items(targets, key = { it.first.id }) { (f, rel) ->
                            FolderRow(f.name, f.count, false) { onPick(rel) }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun FolderRow(title: String, count: Int?, isNew: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(if (isNew) Icons.Outlined.CreateNewFolder else Icons.Outlined.Folder, null, tint = MaterialTheme.colorScheme.primary)
        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (count != null) Text(count.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}
