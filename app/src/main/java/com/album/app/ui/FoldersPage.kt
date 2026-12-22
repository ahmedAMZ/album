package com.album.app.ui

import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SdCard
import androidx.compose.foundation.shape.CircleShape
import com.album.app.data.FileOps
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.data.Folder
import com.album.app.data.Media

@Composable
fun FolderList(
    folders: List<Folder>, trash: List<Media>, onOpen: (FolderKey) -> Unit, padding: PaddingValues,
    state: LazyGridState, title: String, subtitle: String,
    selectedFolders: Set<Long>, onToggle: (Long) -> Unit,
) {
    val selecting = selectedFolders.isNotEmpty()
    // Camera first, then the rest alphabetically (the list is already sorted by name).
    val sorted = remember(folders) { folders.sortedBy { if (it.name.equals("Camera", ignoreCase = true)) 0 else 1 } }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = state,
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
    ) {
        item(key = "__title", span = { GridItemSpan(maxLineSpan) }, contentType = "title") { LargeTitle(title, subtitle) }
        items(sorted, key = { it.id }) { f ->
            FolderTile(
                f.cover, f.name, f.count, null, FileOps.isRemovablePath(f.cover.path),
                selected = f.id in selectedFolders,
                onLongClick = { onToggle(f.id) },
            ) { if (selecting) onToggle(f.id) else onOpen(FolderKey(f.id, f.name, false)) }
        }
        item(key = "__trash") {
            FolderTile(trash.firstOrNull(), stringResource(R.string.trash), trash.size, Icons.Filled.Delete, null, selected = false, onLongClick = null) {
                if (!selecting) onOpen(FolderKey(-1, "", true))
            }
        }
    }
}

/** Square folder card: cover photo, dark scrim, and the folder name + item count centred on top. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun FolderTile(
    cover: Media?, name: String, count: Int, icon: ImageVector?, removable: Boolean?,
    selected: Boolean, onLongClick: (() -> Unit)?, onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(if (selected) 0.92f else 1f, label = "folderSel")
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick?.let { f -> { haptic.performHapticFeedback(HapticFeedbackType.LongPress); f() } },
            ),
    ) {
        if (cover != null) Thumb(cover, 384, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)))
        if (removable != null) {
            Box(
                Modifier.align(Alignment.TopStart).padding(8.dp).size(24.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (removable) Icons.Outlined.SdCard else Icons.Outlined.PhoneAndroid,
                    stringResource(if (removable) R.string.storage_sd else R.string.storage_phone),
                    Modifier.size(15.dp), tint = Color.White,
                )
            }
        }
        if (selected) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)))
            Icon(
                Icons.Filled.CheckCircle, null,
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp), tint = MaterialTheme.colorScheme.primary,
            )
        }
        Column(
            Modifier.align(Alignment.Center).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(28.dp).padding(bottom = 4.dp), tint = Color.White)
            Text(
                name, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.items_count, count), color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            )
        }
    }
}
