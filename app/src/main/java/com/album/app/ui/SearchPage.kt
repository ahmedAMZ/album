package com.album.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.data.GroupBy
import com.album.app.data.Media
import com.album.app.data.SortBy
import com.album.app.data.ViewSettings

@Composable
fun SearchPage(
    vm: MainViewModel, st: MainState, media: List<Media>, settings: ViewSettings, selected: Set<Long>,
    topInset: Dp, bottomInset: Dp, onItemClick: (List<Entry>, Media, String, Boolean) -> Unit,
) {
    val q = st.query.trim()
    val entries = remember(media, q) {
        if (q.isEmpty()) emptyList()
        else buildEntries(
            media.filter { it.name.contains(q, true) || it.bucketName.contains(q, true) },
            GroupBy.NONE, SortBy.DATE_DESC,
        )
    }
    Column(Modifier.fillMaxSize()) {
        SearchField(
            st.query, { st.query = it },
            Modifier.padding(start = 16.dp, end = 16.dp, top = topInset + 8.dp, bottom = 8.dp),
        )
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    stringResource(if (q.isEmpty()) R.string.search_prompt else R.string.no_results),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            GalleryGrid(
                entries = entries, columns = settings.columns, onColumnsChange = vm::setColumns,
                selected = selected, origin = "search",
                onClick = { m -> onItemClick(entries, m, "search", false) },
                onLongClick = { m -> vm.toggle(m.id) },
                padding = PaddingValues(bottom = bottomInset + 112.dp),
                state = st.searchGrid,
            )
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, modifier: Modifier) {
    TextField(
        value = query, onValueChange = onChange, singleLine = true, shape = CircleShape,
        placeholder = { Text(stringResource(R.string.search_hint)) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
        },
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = modifier.fillMaxWidth(),
    )
}
