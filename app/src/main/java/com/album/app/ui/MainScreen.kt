package com.album.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.album.app.R
import com.album.app.data.*
import com.album.app.util.findActivity
import com.album.app.util.rememberIntentSenderLauncher
import kotlinx.coroutines.launch

private data class NavTab(val label: Int, val on: ImageVector, val off: ImageVector)

private val tabs = listOf(
    NavTab(R.string.tab_all, Icons.Filled.PhotoLibrary, Icons.Outlined.PhotoLibrary),
    NavTab(R.string.tab_videos, Icons.Filled.Videocam, Icons.Outlined.Videocam),
    NavTab(R.string.tab_folders, Icons.Filled.Folder, Icons.Outlined.Folder),
    NavTab(R.string.tab_search, Icons.Filled.Search, Icons.Outlined.Search),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(vm: MainViewModel, st: MainState, onOpen: (ViewerRequest) -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val settings by vm.settings.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val media by vm.media.collectAsStateWithLifecycle()
    val trash by vm.trash.collectAsStateWithLifecycle()
    val byId by vm.byId.collectAsStateWithLifecycle()
    val allEntries by vm.allEntries.collectAsStateWithLifecycle()
    val videoEntries by vm.videoEntries.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()

    val selecting = selected.isNotEmpty()
    val visible = st.barsVisible || selecting
    val folder = st.openFolder
    val page = st.pager.currentPage
    val inTrash = folder?.trash == true

    val topInset = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val launchSender = rememberIntentSenderLauncher { vm.clearSelection(); vm.refresh() }

    // Hide / show the status bar together with the floating bar.
    LaunchedEffect(visible) {
        val w = ctx.findActivity()?.window ?: return@LaunchedEffect
        val c = WindowCompat.getInsetsController(w, view)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) c.show(WindowInsetsCompat.Type.statusBars()) else c.hide(WindowInsetsCompat.Type.statusBars())
    }

    val nested = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -8f) st.barsVisible = false
                else if (available.y > 8f) st.barsVisible = true
                return Offset.Zero
            }
        }
    }

    BackHandler(enabled = selecting || folder != null || page != 0) {
        when {
            selecting -> vm.clearSelection()
            folder != null -> st.openFolder = null
            else -> scope.launch { st.pager.animateScrollToPage(0) }
        }
    }

    val onItemClick: (List<Entry>, Media, String, Boolean) -> Unit = { entries, m, origin, tr ->
        if (selecting) vm.toggle(m.id) else {
            val ids = entries.mapNotNull { (it as? Entry.Item)?.media?.id }
            onOpen(ViewerRequest(ids, ids.indexOf(m.id).coerceAtLeast(0), origin, tr))
        }
    }

    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).nestedScroll(nested),
    ) {
        HorizontalPager(
            state = st.pager,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
            userScrollEnabled = !selecting && folder == null,
        ) { p ->
            when (p) {
                0 -> GridPage(vm, allEntries, loaded, st.allGrid, "all", settings, selected, topInset, bottomInset, false, onItemClick)
                1 -> GridPage(vm, videoEntries, loaded, st.videoGrid, "videos", settings, selected, topInset, bottomInset, false, onItemClick)
                2 -> if (folder == null) {
                    FolderList(
                        folders, trash,
                        onOpen = { k -> scope.launch { st.folderGrid.scrollToItem(0) }; st.openFolder = k },
                        padding = PaddingValues(top = topInset + 72.dp, bottom = bottomInset + 112.dp),
                    )
                } else {
                    val list = remember(media, trash, folder) {
                        if (folder.trash) trash else media.filter { it.bucketId == folder.id }
                    }
                    val entries = remember(list, settings.group, settings.sort) { buildEntries(list, settings.group, settings.sort) }
                    GridPage(vm, entries, loaded, st.folderGrid, "folder", settings, selected, topInset, bottomInset, folder.trash, onItemClick)
                }
                else -> SearchPage(vm, st, media, settings, selected, topInset, bottomInset, onItemClick)
            }
        }

        // ---- Top bar ----
        AnimatedVisibility(
            visible = visible && page != 3,
            modifier = Modifier.align(Alignment.TopStart),
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
        ) {
            val selItems = selected.mapNotNull { byId[it] }
            val noActions: @Composable RowScope.() -> Unit = {}
            val displayButton: @Composable RowScope.() -> Unit = {
                IconButton(onClick = { st.showDisplay = true }) {
                    Icon(Icons.Outlined.Tune, stringResource(R.string.display_options))
                }
            }
            when {
                selecting -> TopBar(stringResource(R.string.selected_count, selected.size), Icons.Filled.Close, { vm.clearSelection() }, topInset) {
                    if (inTrash) {
                        IconButton({ launchSender(MediaActions.trash(ctx, selItems, false)) }) { Icon(Icons.Outlined.Restore, stringResource(R.string.restore)) }
                        IconButton({ launchSender(MediaActions.deleteForever(ctx, selItems)) }) { Icon(Icons.Outlined.DeleteForever, stringResource(R.string.delete_forever)) }
                    } else {
                        IconButton({ MediaActions.share(ctx, selItems) }) { Icon(Icons.Outlined.Share, stringResource(R.string.share)) }
                        IconButton({ launchSender(MediaActions.trash(ctx, selItems, true)) }) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete)) }
                    }
                }
                page == 2 && folder != null -> TopBar(
                    if (folder.trash) stringResource(R.string.trash) else folder.name,
                    Icons.AutoMirrored.Filled.ArrowBack, { st.openFolder = null }, topInset,
                    actions = if (folder.trash) noActions else displayButton,
                )
                else -> TopBar(
                    stringResource(when (page) { 0 -> R.string.app_name; 1 -> R.string.tab_videos; else -> R.string.tab_folders }),
                    null, {}, topInset,
                    actions = if (page < 2) displayButton else noActions,
                )
            }
        }

        // ---- Floating navigation bar ----
        AnimatedVisibility(
            visible = visible && !selecting,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it * 2 } + fadeIn(),
            exit = slideOutVertically { it * 2 } + fadeOut(),
        ) {
            FloatingNavBar(page) { i ->
                if (i == 2 && page == 2) st.openFolder = null
                scope.launch { st.pager.animateScrollToPage(i) }
            }
        }
    }

    if (st.showDisplay) {
        DisplaySheet(settings, vm::setGroup, vm::setSort) { st.showDisplay = false }
    }
}

@Composable
private fun GridPage(
    vm: MainViewModel, entries: List<Entry>, loaded: Boolean, state: androidx.compose.foundation.lazy.grid.LazyGridState,
    origin: String, settings: ViewSettings, selected: Set<Long>, topInset: Dp, bottomInset: Dp, trash: Boolean,
    onItemClick: (List<Entry>, Media, String, Boolean) -> Unit,
) {
    if (entries.isEmpty()) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            if (loaded) Text(stringResource(R.string.empty_library), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else CircularProgressIndicator()
        }
    } else {
        GalleryGrid(
            entries = entries,
            columns = settings.columns,
            onColumnsChange = vm::setColumns,
            selected = selected,
            origin = origin,
            onClick = { m -> onItemClick(entries, m, origin, trash) },
            onLongClick = { m -> vm.toggle(m.id) },
            padding = PaddingValues(top = topInset + 64.dp, bottom = bottomInset + 112.dp),
            state = state,
        )
    }
}

@Composable
private fun TopBar(
    title: String, navIcon: ImageVector?, onNav: () -> Unit, topInset: Dp,
    actions: @Composable RowScope.() -> Unit,
) {
    val bg = MaterialTheme.colorScheme.background
    Row(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.96f), bg.copy(alpha = 0.85f), Color.Transparent)))
            .padding(top = topInset, start = 8.dp, end = 8.dp, bottom = 12.dp)
            .height(56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (navIcon != null) IconButton(onNav) { Icon(navIcon, stringResource(R.string.back)) } else Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

@Composable
private fun FloatingNavBar(current: Int, onSelect: (Int) -> Unit) {
    Surface(
        modifier = Modifier.navigationBarsPadding().padding(bottom = 16.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
    ) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            tabs.forEachIndexed { i, t ->
                val sel = i == current
                val bg by animateColorAsState(if (sel) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, label = "navBg")
                Row(
                    Modifier.clip(CircleShape).background(bg).clickable { onSelect(i) }
                        .padding(horizontal = 16.dp, vertical = 12.dp).animateContentSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (sel) t.on else t.off, stringResource(t.label))
                    AnimatedVisibility(sel) {
                        Text(stringResource(t.label), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DisplaySheet(settings: ViewSettings, onGroup: (GroupBy) -> Unit, onSort: (SortBy) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.display_options), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.group_by), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GroupBy.entries.forEach {
                    FilterChip(settings.group == it, { onGroup(it) }, { Text(stringResource(it.label())) })
                }
            }
            Text(stringResource(R.string.sort_by), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortBy.entries.forEach {
                    FilterChip(settings.sort == it, { onSort(it) }, { Text(stringResource(it.label())) })
                }
            }
        }
    }
}

private fun GroupBy.label() = when (this) {
    GroupBy.NONE -> R.string.group_none
    GroupBy.DAY -> R.string.group_day
    GroupBy.MONTH -> R.string.group_month
    GroupBy.YEAR -> R.string.group_year
}

private fun SortBy.label() = when (this) {
    SortBy.DATE_DESC -> R.string.sort_newest
    SortBy.DATE_ASC -> R.string.sort_oldest
    SortBy.PLACE -> R.string.sort_place
}
