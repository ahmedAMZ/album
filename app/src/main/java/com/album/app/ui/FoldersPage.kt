package com.album.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.data.Folder
import com.album.app.data.Media

@Composable
fun FolderList(folders: List<Folder>, trash: List<Media>, onOpen: (FolderKey) -> Unit, padding: PaddingValues) {
    val camera = folders.firstOrNull { it.name.equals("Camera", ignoreCase = true) }
    val others = folders.filter { it !== camera }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FeaturedCard(
                    Icons.Filled.CameraAlt, stringResource(R.string.camera), camera?.count ?: 0,
                    MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer,
                    Modifier.weight(1f),
                ) { camera?.let { onOpen(FolderKey(it.id, it.name, false)) } }
                FeaturedCard(
                    Icons.Filled.Delete, stringResource(R.string.trash), trash.size,
                    MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer,
                    Modifier.weight(1f),
                ) { onOpen(FolderKey(-1, "", true)) }
            }
        }
        items(others, key = { it.id }) { f ->
            Column(Modifier.clip(RoundedCornerShape(20.dp)).clickable { onOpen(FolderKey(f.id, f.name, false)) }) {
                Thumb(f.cover, 384, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)))
                Text(f.name, Modifier.padding(top = 6.dp, start = 4.dp), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(R.string.items_count, f.count), Modifier.padding(start = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FeaturedCard(
    icon: ImageVector, title: String, count: Int, container: Color, content: Color,
    modifier: Modifier, onClick: () -> Unit,
) {
    Surface(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(24.dp), color = container, contentColor = content) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = CircleShape, color = content.copy(alpha = 0.12f)) {
                Icon(icon, null, Modifier.padding(10.dp).size(24.dp))
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(stringResource(R.string.items_count, count), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
