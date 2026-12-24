package com.album.app.ui

import android.content.Context
import android.widget.Toast
import com.album.app.util.ImageVersion
import coil.imageLoader
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.album.app.R
import com.album.app.data.*
import com.album.app.util.rememberIntentSenderLauncher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

private data class NavTab(val label: Int, val on: ImageVector, val off: ImageVector)

private val tabs = listOf(
    NavTab(R.string.tab_all, Icons.Filled.PhotoLibrary, Icons.Outlined.PhotoLibrary),
    NavTab(R.string.tab_videos, Icons.Filled.Videocam, Icons.Outlined.Videocam),
    NavTab(R.string.tab_folders, Icons.Filled.Folder, Icons.Outlined.Folder),
    NavTab(R.string.tab_favorites, Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder),
)

private val TOP_BAR_HEIGHT = 56.dp

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MainScreen(vm: MainViewModel, st: MainState, onOpen: (ViewerRequest) -> Unit) {
    val ctx = LocalContext.current
    remember { FolderPrefs.load(ctx) }
    val scope = rememberCoroutineScope()

    val settings by vm.settings.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val selFolders by vm.selectedFolders.collectAsStateWithLifecycle()
    val media by vm.media.collectAsStateWithLifecycle()
    val trash by vm.trash.collectAsStateWithLifecycle()
    val byId by vm.byId.collectAsStateWithLifecycle()
    val allEntries by vm.allEntries.collectAsStateWithLifecycle()
    val videoEntries by vm.videoEntries.collectAsStateWithLifecycle()
    val favoriteEntries by vm.favoriteEntries.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val placeMode by vm.placeMode.collectAsStateWithLifecycle()
    val places by vm.places.collectAsStateWithLifecycle()
    val placeScan by vm.placeScan.collectAsStateWithLifecycle()
    var emptyDialog by remember { mutableStateOf(false) }

    val selectingFolders = selFolders.isNotEmpty()
    val selecting = selected.isNotEmpty() || selectingFolders
    val navVisible = st.barsVisible || selecting
    val folder = st.openFolder
    val page = st.pager.currentPage
    val inTrash = st.showTrash

    // The trash is loaded the first time its page is opened.
    LaunchedEffect(st.showTrash) { if (st.showTrash) vm.ensureTrash() }

    val topInset = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()

    val launchSender = rememberIntentSenderLauncher { vm.clearSelection(); vm.clearFolders(); vm.refresh() }

    // ---- Private vault: encrypt the chosen files, then take the originals out of the gallery ----
    var vaultProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    fun addToVault(list: List<Media>) {
        if (list.isEmpty()) return
        scope.launch {
            vaultProgress = 0 to list.size
            val done = Vault.addAll(ctx, list) { n -> vaultProgress = n to list.size }
            vaultProgress = null
            val failed = list.size - done.size
            var msg = ctx.getString(R.string.vault_added, done.size)
            if (failed > 0) msg += " · " + ctx.getString(R.string.vault_add_failed, failed)
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            // The originals go only after they are safely encrypted (the encrypted size is checked against the original).
            val stuck = ArrayList<Media>()
            if (done.isNotEmpty()) {
                if (FileOps.hasAccess()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        done.forEach { m ->
                            try { if (ctx.contentResolver.delete(m.uri, null, null) < 1) stuck.add(m) } catch (_: Exception) { stuck.add(m) }
                        }
                    }
                } else stuck.addAll(done)
            }
            if (stuck.isNotEmpty()) launchSender(MediaActions.deleteForever(ctx, stuck))     // asks once, then refreshes
            else { vm.clearSelection(); vm.clearFolders(); vm.refresh() }
        }
    }

    val selItems = remember(selected, byId) { selected.mapNotNull { byId[it] } }
    var scanItems by remember { mutableStateOf<List<Media>?>(null) }       // pictures being turned into one PDF

    // ---- Move / copy to any folder (needs "All files access") ----
    var transferMove by remember { mutableStateOf<Boolean?>(null) }        // true = move, false = copy
    var accessDialog by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Triple<Boolean, Int, Int>?>(null) }   // (move, done, total)
    val albumDirs = remember(folders) { folders.mapNotNull { File(it.cover.path).parentFile }.distinctBy { it.path } }
    var folderMode by remember { mutableStateOf(false) }      // the transfer is for whole selected folders
    var renamingFolder by remember { mutableStateOf(false) }
    var deleteFolders by remember { mutableStateOf(false) }
    val folderItems = remember(selFolders, media) { media.filter { it.bucketId in selFolders } }
    fun startTransfer(move: Boolean, folders: Boolean = false) {
        if (FileOps.hasAccess()) { folderMode = folders; transferMove = move } else accessDialog = true
    }
    fun runFolderTransfer(mv: Boolean, dest: File) {
        val groups = selFolders.map { id -> media.filter { it.bucketId == id } }.filter { it.isNotEmpty() }
        val total = groups.sumOf { it.size }
        progress = Triple(mv, 0, total)
        scope.launch {
            var done = 0; var ok = 0; var failed = 0
            groups.forEach { items ->
                val srcDir = File(items.first().path).parentFile
                val base = done
                val r = FileOps.transfer(ctx, items, File(dest, srcDir?.name ?: items.first().bucketName), mv) { d -> progress = Triple(mv, base + d, total) }
                ok += r.ok; failed += r.failed; done += items.size
                if (mv) try { srcDir?.delete() } catch (_: Exception) {}      // File.delete() only removes an EMPTY folder
            }
            progress = null
            val msg = ctx.getString(if (mv) R.string.moved_done else R.string.copied_done, ok) +
                if (failed > 0) " · " + ctx.getString(R.string.transfer_failed_some, failed) else ""
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            vm.clearSelection(); vm.clearFolders(); vm.refresh()
        }
    }
    LaunchedEffect(Unit) {
        val prefs = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (!FileOps.hasAccess() && !prefs.getBoolean("asked_all_files", false)) {
            prefs.edit().putBoolean("asked_all_files", true).apply()
            accessDialog = true
        }
    }

    // ---- Rotate every selected picture by 90 degrees (pixels are rewritten, like the viewer's gesture rotation) ----
    var rotating by remember { mutableStateOf(false) }
    fun rotateSelected(deg: Int) {
        if (!FileOps.hasAccess()) { accessDialog = true; return }
        val imgs = selItems.filter { !it.isVideo }
        if (imgs.isEmpty() || rotating) return
        scope.launch {
            rotating = true
            var ok = 0
            imgs.forEach { if (FileOps.rotateImage(ctx, it, deg)) { ok++; ImageVersion.bump(it.id) } }
            ctx.imageLoader.memoryCache?.clear()
            ctx.imageLoader.diskCache?.clear()
            rotating = false
            if (ok < imgs.size) Toast.makeText(ctx, ctx.getString(R.string.transfer_failed_some, imgs.size - ok), Toast.LENGTH_LONG).show()
            vm.refresh()
        }
    }

    val photoCount = remember(media) { media.count { !it.isVideo } }
    val videoCount = remember(media) { media.count { it.isVideo } }

    // True once the big page title has scrolled out of view -> show a compact title in the top bar.
    val scrolled by remember(page, folder, st.showTrash) {
        derivedStateOf {
            val s: LazyGridState = if (st.showTrash) st.trashGrid else when (page) {
                0 -> st.allGrid
                1 -> st.videoGrid
                2 -> if (folder == null) st.folderList else st.folderGrid
                else -> st.favGrid
            }
            s.firstVisibleItemIndex > 0
        }
    }

    // ---- pull to refresh ---------------------------------------------------------------------------------------
    // The indicator follows the finger with rubber-band resistance, slides out from under the top bar, grows and turns as
    // it is pulled, ticks (haptic) and changes colour once releasing would refresh, and the grid moves down a little
    // with it. On release it springs to its resting place and spins while loading; it never just flashes (it stays at
    // least a moment) and it glides back up when done. Pushing it back up with the finger works too.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val thresholdPx = with(density) { 96.dp.toPx() }
    val maxPullPx = thresholdPx * 1.5f
    val holdPx = thresholdPx * 0.8f
    var pullDistance by remember { mutableFloatStateOf(0f) }      // what is drawn (px), already damped
    var rawPull by remember { mutableFloatStateOf(0f) }           // how far the finger really travelled
    var armed by remember { mutableStateOf(false) }               // past the point where letting go refreshes
    var dragging by remember { mutableStateOf(false) }
    var spinning by remember { mutableStateOf(false) }            // loading spinner instead of the progress arc
    var gestureRefresh by remember { mutableStateOf(false) }
    val settleJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }

    fun animatePull(to: Float, spec: androidx.compose.animation.core.AnimationSpec<Float>) {
        settleJob[0]?.cancel()
        settleJob[0] = scope.launch {
            androidx.compose.animation.core.animate(pullDistance, to, animationSpec = spec) { v, _ -> pullDistance = v }
        }
    }
    fun rubber(raw: Float) = maxPullPx * (1f - kotlin.math.exp(-raw / maxPullPx))
    fun updateArmed() {
        val a = pullDistance >= thresholdPx
        if (a && !armed) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        armed = a
    }
    val settleSpring = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.75f, stiffness = 380f)
    val retract = androidx.compose.animation.core.tween<Float>(320, easing = androidx.compose.animation.core.FastOutSlowInEasing)

    // refreshes that were not started by pulling (after editing, moving files...) show the same indicator
    LaunchedEffect(refreshing) {
        if (gestureRefresh) return@LaunchedEffect
        if (refreshing) {
            if (!dragging) { spinning = true; animatePull(holdPx, settleSpring) }
        } else if (pullDistance > 0f && !dragging) {
            kotlinx.coroutines.delay(600)
            spinning = false
            animatePull(0f, retract)
        }
    }

    val activeGridAtTop = {
        !st.showTrash && when (st.pager.currentPage) {
            0 -> st.allGrid.firstVisibleItemIndex == 0 && st.allGrid.firstVisibleItemScrollOffset == 0
            1 -> st.videoGrid.firstVisibleItemIndex == 0 && st.videoGrid.firstVisibleItemScrollOffset == 0
            2 -> if (st.openFolder == null) false else st.folderGrid.firstVisibleItemIndex == 0 && st.folderGrid.firstVisibleItemScrollOffset == 0
            else -> st.favGrid.firstVisibleItemIndex == 0 && st.favGrid.firstVisibleItemScrollOffset == 0
        }
    }
    val nested = remember(thresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -8f) st.barsVisible = false else if (available.y > 8f) st.barsVisible = true
                // pushing back up while the indicator is pulled out: it shrinks first, the list stays where it is
                if (source == NestedScrollSource.UserInput && rawPull > 0f && available.y < 0f && !spinning) {
                    val take = maxOf(available.y, -rawPull)
                    rawPull += take
                    pullDistance = rubber(rawPull)
                    updateArmed()
                    return Offset(0f, take)
                }
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && activeGridAtTop() && !spinning && !vm.refreshing.value) {
                    settleJob[0]?.cancel()
                    dragging = true
                    rawPull += available.y
                    pullDistance = rubber(rawPull)
                    updateArmed()
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (rawPull <= 0f) return Velocity.Zero
                dragging = false
                rawPull = 0f
                if (armed && !vm.refreshing.value) {
                    armed = false
                    gestureRefresh = true
                    spinning = true
                    animatePull(holdPx, settleSpring)
                    scope.launch {
                        val t0 = android.os.SystemClock.uptimeMillis()
                        vm.refresh()
                        vm.refreshing.first { !it }
                        val shown = android.os.SystemClock.uptimeMillis() - t0
                        if (shown < 700L) kotlinx.coroutines.delay(700L - shown)     // never just flash
                        spinning = false
                        gestureRefresh = false
                        if (!dragging) animatePull(0f, retract)
                    }
                } else {
                    armed = false
                    animatePull(0f, settleSpring)
                }
                return available                    // the list does not fling while the indicator is out
            }
        }
    }

    BackHandler(enabled = selecting || st.showTrash || folder != null || page != 0) {
        when {
            selecting -> { vm.clearSelection(); vm.clearFolders() }
            st.showTrash -> st.showTrash = false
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

    val gridPadding = PaddingValues(top = topInset + TOP_BAR_HEIGHT, bottom = bottomInset + 112.dp)
    val glass = LocalGlassSource.current

    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).nestedScroll(nested),
    ) {
        HorizontalPager(
            state = st.pager,
            modifier = Modifier.fillMaxSize().graphicsLayer { translationY = pullDistance * 0.35f }
                .glassSource(if (st.showTrash) null else glass),
            beyondViewportPageCount = 1,
            userScrollEnabled = !selecting && folder == null && !st.showTrash,
        ) { p ->
            when (p) {
                0 -> GridPage(
                    vm, allEntries, loaded, st.allGrid, "all", settings, selected, gridPadding, false,
                    stringResource(R.string.title_all), stringResource(R.string.subtitle_all, photoCount, videoCount),
                    stringResource(R.string.empty_library), onItemClick,
                )
                1 -> GridPage(
                    vm, videoEntries, loaded, st.videoGrid, "videos", settings, selected, gridPadding, false,
                    stringResource(R.string.tab_videos), stringResource(R.string.subtitle_videos, videoCount),
                    stringResource(R.string.empty_library), onItemClick,
                )
                2 -> if (folder == null) {
                    FolderList(
                        folders,
                        onOpen = { k -> scope.launch { st.folderGrid.scrollToItem(0) }; st.openFolder = k },
                        padding = gridPadding,
                        state = st.folderList,
                        title = stringResource(R.string.tab_folders),
                        subtitle = stringResource(R.string.subtitle_folders, folders.size),
                        selectedFolders = selFolders, onToggle = vm::toggleFolder,
                        listMode = FolderPrefs.list, columns = FolderPrefs.cols,
                        onColumnsChange = { FolderPrefs.setCols(ctx, it) },
                    )
                } else {
                    val list = remember(media, folder) { media.filter { it.bucketId == folder.id } }
                    val entries = remember(list, settings.group, settings.sort) { buildEntries(list, settings.group, settings.sort) }
                    GridPage(
                        vm, entries, loaded, st.folderGrid, "folder", settings, selected, gridPadding, false,
                        folder.name, stringResource(R.string.items_count, list.size),
                        stringResource(R.string.empty_library), onItemClick,
                    )
                }
                else -> GridPage(
                    vm, favoriteEntries, loaded, st.favGrid, "favorites", settings, selected, gridPadding, false,
                    stringResource(R.string.tab_favorites),
                    stringResource(R.string.items_count, favoriteEntries.count { it is Entry.Item }),
                    stringResource(R.string.no_favorites), onItemClick,
                )
            }
        }

        val pullProgress = (pullDistance / thresholdPx).coerceIn(0f, 1f)
        if (pullDistance > 1f) {
            Surface(
                modifier = Modifier.align(Alignment.TopCenter)
                    .padding(top = topInset + TOP_BAR_HEIGHT)
                    .graphicsLayer {
                        translationY = pullDistance * 0.7f - 44.dp.toPx()          // slides out from under the top bar
                        val sc = 0.5f + 0.5f * pullProgress + (if (armed) 0.08f else 0f)
                        scaleX = sc
                        scaleY = sc
                        alpha = pullProgress
                        // fade each drawing on its own instead of through an off-screen box (that box was what showed up
                        // as a square behind the round indicator)
                        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                    },
                shape = CircleShape,
                color = if (armed || spinning) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                // no drop shadow: a clean round chip with a thin outline separates it from the photos
                shadowElevation = 0.dp,
                tonalElevation = 3.dp,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    if (spinning) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        CircularProgressIndicator(
                            progress = { pullProgress },
                            modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = pullProgress * 270f },
                            strokeWidth = 2.5.dp,
                        )
                    }
                }
            }
        }

        // ---- The Trash: a page of its own, completely separate from the Folders tab ----
        AnimatedVisibility(visible = st.showTrash, enter = fadeIn(tween(180)), exit = fadeOut(tween(140))) {
            val trashEntries = remember(trash, settings.group, settings.sort) { buildEntries(trash, settings.group, settings.sort) }
            Box(Modifier.fillMaxSize().glassSource(glass).background(MaterialTheme.colorScheme.background)) {
                GridPage(
                    vm, trashEntries, loaded, st.trashGrid, "trash", settings, selected, gridPadding, true,
                    stringResource(R.string.trash), stringResource(R.string.trash_subtitle, trash.size),
                    stringResource(R.string.empty_library), onItemClick,
                )
            }
        }

        // ---- Normal top bar: back button, compact title once scrolled, and a clearly visible Sort button ----
        // Hides while scrolling down, comes back when scrolling up.
        AnimatedVisibility(
            visible = !selecting && st.barsVisible,
            modifier = Modifier.align(Alignment.TopStart),
            enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut(),
        ) {
            val showSort = !st.showTrash && (page != 2 || folder != null)
            TopBar(
                scrolled = scrolled, topInset = topInset,
                onBack = if (st.showTrash) ({ st.showTrash = false }) else if (page == 2 && folder != null) ({ st.openFolder = null }) else null,
                onSort = if (showSort) ({ st.showDisplay = true }) else null,
                onSettings = { st.showSettings = true },
                onViewMode = if (!st.showTrash && page == 2 && folder == null) ({ FolderPrefs.setList(ctx, !FolderPrefs.list) }) else null,
                onTrash = if (st.showTrash) null else ({
                    vm.ensureTrash()
                    st.showTrash = true
                }),
            )
        }

        // ---- Empty bin: stays on screen the whole time the trash is open (it does not hide with the top bar) ----
        val pillEnd by animateDpAsState(if (st.barsVisible) 64.dp else 12.dp, label = "pillEnd")
        AnimatedVisibility(
            visible = inTrash && trash.isNotEmpty() && !selecting,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = topInset + 6.dp, end = pillEnd),
            enter = fadeIn() + scaleIn(initialScale = 0.85f), exit = fadeOut() + scaleOut(targetScale = 0.85f),
        ) {
            Surface(
                onClick = { emptyDialog = true }, shape = CircleShape,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shadowElevation = 4.dp,
                modifier = Modifier.height(44.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Outlined.DeleteForever, null, Modifier.size(20.dp))
                    Text(stringResource(R.string.empty_trash), style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // ---- Selection bar ----
        AnimatedVisibility(
            visible = selecting,
            modifier = Modifier.align(Alignment.TopStart),
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
        ) {
            SelectionBar(
                stringResource(R.string.selected_count, if (selectingFolders) selFolders.size else selected.size), topInset,
                { vm.clearSelection(); vm.clearFolders() },
            ) {}
        }

        // ---- Selection actions: floating bar at the bottom ----
        AnimatedVisibility(
            visible = selecting,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it * 2 } + fadeIn(),
            exit = slideOutVertically { it * 2 } + fadeOut(),
        ) {
            if (inTrash && !selectingFolders) {
                // Each trash action has its own independent button surface, retaining the original icons.
                Row(
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                        .padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        shadowElevation = 8.dp,
                    ) {
                        IconButton({ launchSender(MediaActions.trash(ctx, selItems, false)) }) {
                            Icon(
                                Icons.Outlined.Restore,
                                contentDescription = stringResource(R.string.restore),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shadowElevation = 8.dp,
                    ) {
                        IconButton({ launchSender(MediaActions.deleteForever(ctx, selItems)) }) {
                            Icon(
                                Icons.Outlined.DeleteForever,
                                contentDescription = stringResource(R.string.delete_forever),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            } else {
                Surface(
                    modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility).padding(bottom = 16.dp)
                        .liquidGlass(CircleShape, glass),
                    shape = CircleShape,
                    color = glassColor(MaterialTheme.colorScheme.surfaceContainerHigh, glass),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = if (Glass.enabled) 0.dp else 6.dp,
                    shadowElevation = if (Glass.enabled) 0.dp else 10.dp,
                ) {
                    // slightly tighter buttons, so that all of them fit on a narrow phone
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 42.dp) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (selectingFolders) {
                            val allPinned = PinnedFolders.ids.containsAll(selFolders)
                            IconButton({
                                PinnedFolders.toggle(ctx, selFolders)
                                vm.clearFolders()
                                scope.launch { st.folderList.scrollToItem(0) }
                            }) {
                                Icon(
                                    if (allPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                                    stringResource(if (allPinned) R.string.folder_unpin else R.string.folder_pin),
                                )
                            }
                            IconButton({ startTransfer(false, folders = true) }) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.copy_to)) }
                            IconButton({ startTransfer(true, folders = true) }) { Icon(Icons.Outlined.FolderOpen, stringResource(R.string.move_to)) }
                            IconButton({ renamingFolder = true }, enabled = selFolders.size == 1) { Icon(Icons.Outlined.DriveFileRenameOutline, stringResource(R.string.rename)) }
                            IconButton({ vm.hideSelectedFolders() }) { Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.hide)) }
                            if (Vault.enabled) IconButton({ addToVault(folderItems) }) { Icon(Icons.Outlined.Shield, stringResource(R.string.vault_add_button)) }
                            IconButton({ deleteFolders = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete)) }
                        } else {
                            val hasImages = selItems.any { !it.isVideo }
                            IconButton({ MediaActions.share(ctx, selItems) }) { Icon(Icons.Outlined.Share, stringResource(R.string.share)) }
                            IconButton({ startTransfer(false) }) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.copy_to)) }
                            IconButton({ startTransfer(true) }) { Icon(Icons.Outlined.FolderOpen, stringResource(R.string.move_to)) }
                            IconButton({ scanItems = selItems.filter { !it.isVideo } }, enabled = hasImages) {
                                Icon(Icons.Outlined.DocumentScanner, stringResource(R.string.scan_button))
                            }
                            // One rotate button: a tap turns clockwise, a long press turns counter-clockwise.
                            val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
                            Box(
                                Modifier.size(42.dp).clip(CircleShape).combinedClickable(
                                    enabled = hasImages,
                                    onClick = { rotateSelected(90) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                        rotateSelected(-90)
                                    },
                                ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Outlined.RotateRight, stringResource(R.string.rotate_selected),
                                    tint = LocalContentColor.current.copy(alpha = if (hasImages) 1f else 0.38f),
                                )
                            }
                            IconButton({ vm.hideSelected() }) { Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.hide)) }
                            if (Vault.enabled) IconButton({ addToVault(selItems) }) { Icon(Icons.Outlined.Shield, stringResource(R.string.vault_add_button)) }
                            IconButton({ launchSender(MediaActions.trash(ctx, selItems, true)) }) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete)) }
                        }
                    }
                    }
                }
            }
        }

        // ---- Floating navigation bar ----
        AnimatedVisibility(
            visible = navVisible && !selecting,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it * 2 } + fadeIn(),
            exit = slideOutVertically { it * 2 } + fadeOut(),
        ) {
            FloatingNavBar(page) { i ->
                if (i == 2 && page == 2) st.openFolder = null
                scope.launch { st.pager.animateScrollToPage(i) }
            }
        }

        // ---- tips that explain a feature at the moment it is used ----
        val anyItems = selected.isNotEmpty()
        LaunchedEffect(anyItems, selectingFolders) {
            if (selectingFolders) { kotlinx.coroutines.delay(500); Tips.request(ctx, "select_folders", urgent = true) }
            else if (anyItems && folder?.trash != true) { kotlinx.coroutines.delay(500); Tips.request(ctx, "select_items", urgent = true) }
        }
        LaunchedEffect(folder?.trash) {
            if (folder?.trash == true) { kotlinx.coroutines.delay(700); Tips.request(ctx, "trash", urgent = true) }
        }
        var sortUsed by remember { mutableStateOf(false) }
        LaunchedEffect(st.showDisplay) {
            if (st.showDisplay) sortUsed = true
            else if (sortUsed) { kotlinx.coroutines.delay(400); Tips.request(ctx, "sort", urgent = true) }   // after the sheet closes
        }
        LaunchedEffect(page) {
            val g = when (page) { 0 -> st.allGrid; 1 -> st.videoGrid; 3 -> st.favGrid; else -> null } ?: return@LaunchedEffect
            snapshotFlow { g.isScrollInProgress }.first { it }          // the first time the user scrolls this page
            kotlinx.coroutines.delay(2000)
            Tips.request(ctx, "grid_scroll")
        }

        // ---- Settings: its own full screen, above everything ----
        AnimatedVisibility(
            visible = st.showSettings,
            enter = fadeIn() + slideInVertically { it / 14 }, exit = fadeOut() + slideOutVertically { it / 14 },
        ) { SettingsScreen(vm, onOpenVault = { st.showVault = true }) { st.showSettings = false } }

        // ---- Private vault: above Settings; it locks again when it is closed ----
        AnimatedVisibility(
            visible = st.showVault,
            enter = fadeIn() + slideInVertically { it / 14 }, exit = fadeOut() + slideOutVertically { it / 14 },
        ) { VaultHost { st.showVault = false } }

        // ---- scanner: the selected pictures become one PDF ----
        scanItems?.let { list ->
            BatchScanScreen(list, onClose = { scanItems = null }, onExported = { scanItems = null; vm.clearSelection() })
        }
    }

    vaultProgress?.let { (n, total) ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.vault_adding)) },
            text = {
                Column {
                    LinearProgressIndicator(progress = { n / total.coerceAtLeast(1).toFloat() }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.vault_progress, n, total))
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.vault_add_delete_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {},
        )
    }

    transferMove?.let { mv ->
        TransferDialog(
            move = mv, count = if (folderMode) folderItems.size else selItems.size, albumDirs = albumDirs, topInset = topInset, bottomInset = bottomInset,
            onConfirm = confirm@{ dest ->
                transferMove = null
                if (folderMode) { folderMode = false; runFolderTransfer(mv, dest); return@confirm }
                val items = selItems
                progress = Triple(mv, 0, items.size)
                scope.launch {
                    val r = FileOps.transfer(ctx, items, dest, mv) { d -> progress = Triple(mv, d, items.size) }
                    progress = null
                    val msg = ctx.getString(if (mv) R.string.moved_done else R.string.copied_done, r.ok) +
                        if (r.failed > 0) " · " + ctx.getString(R.string.transfer_failed_some, r.failed) else ""
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                    vm.clearSelection(); vm.refresh()
                }
            },
            onDismiss = { transferMove = null },
        )
    }

    progress?.let { (mv, done, total) ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(if (mv) R.string.transfer_progress_move else R.string.transfer_progress_copy, done, total)) },
            text = { LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }

    if (renamingFolder) {
        val f = folders.firstOrNull { it.id in selFolders }
        var text by remember(f?.id) { mutableStateOf(f?.name ?: "") }
        AlertDialog(
            onDismissRequest = { renamingFolder = false },
            title = { Text(stringResource(R.string.rename)) },
            text = { OutlinedTextField(text, { text = it }, singleLine = true) },
            confirmButton = {
                TextButton({
                    renamingFolder = false
                    if (f != null && text.isNotBlank() && text != f.name) {
                        if (!FileOps.hasAccess()) { accessDialog = true; return@TextButton }
                        val items = media.filter { it.bucketId == f.id }
                        scope.launch {
                            if (FileOps.renameFolder(ctx, items, text)) { vm.clearFolders(); vm.refresh() }
                            else Toast.makeText(ctx, R.string.rename_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton({ renamingFolder = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (deleteFolders) {
        AlertDialog(
            onDismissRequest = { deleteFolders = false },
            title = { Text(stringResource(R.string.folder_delete_title)) },
            text = { Text(stringResource(R.string.folder_delete_body, folderItems.size)) },
            confirmButton = {
                TextButton({ deleteFolders = false; launchSender(MediaActions.trash(ctx, folderItems, true)) }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = { TextButton({ deleteFolders = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (emptyDialog) {
        AlertDialog(
            onDismissRequest = { emptyDialog = false },
            title = { Text(stringResource(R.string.empty_trash)) },
            text = { Text(stringResource(R.string.empty_trash_body, trash.size)) },
            confirmButton = {
                TextButton({ emptyDialog = false; launchSender(MediaActions.deleteForever(ctx, trash)) }) {
                    Text(stringResource(R.string.delete_forever))
                }
            },
            dismissButton = { TextButton({ emptyDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (accessDialog) {
        AlertDialog(
            onDismissRequest = { accessDialog = false },
            title = { Text(stringResource(R.string.access_title)) },
            text = { Text(stringResource(R.string.access_body)) },
            confirmButton = { TextButton({ accessDialog = false; FileOps.openAccessSettings(ctx) }) { Text(stringResource(R.string.allow)) } },
            dismissButton = { TextButton({ accessDialog = false }) { Text(stringResource(R.string.later)) } },
        )
    }

    if (st.showDisplay) {
        LaunchedEffect(Unit) { vm.scanPlaces() }
        DisplaySheet(settings, vm::setGroup, vm::setSort, placeMode, places, placeScan, vm::setPlaceMode) { st.showDisplay = false }
    }
}

@Composable
private fun GridPage(
    vm: MainViewModel, entries: List<Entry>, loaded: Boolean, state: LazyGridState,
    origin: String, settings: ViewSettings, selected: Set<Long>, padding: PaddingValues, trash: Boolean,
    title: String, subtitle: String?, emptyText: String,
    onItemClick: (List<Entry>, Media, String, Boolean) -> Unit,
) {
    if (entries.isEmpty() && !loaded) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
    } else {
        GalleryGrid(
            entries = entries,
            columns = settings.columns,
            onColumnsChange = vm::setColumns,
            selected = selected,
            origin = origin,
            onClick = { m -> onItemClick(entries, m, origin, trash) },
            onSetSelection = vm::setSelection,
            padding = padding,
            state = state,
            title = title,
            subtitle = subtitle,
            emptyText = emptyText,
        )
    }
}

@Composable
private fun CircleBarButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    val glass = LocalGlassSource.current
    Surface(
        onClick = onClick, shape = CircleShape,
        color = glassColor(MaterialTheme.colorScheme.surfaceContainerHighest, glass),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (Glass.enabled) 0.dp else 2.dp,
        modifier = Modifier.size(44.dp).liquidGlass(CircleShape, glass),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, description) }
    }
}

@Composable
private fun TopBar(scrolled: Boolean, topInset: Dp, onBack: (() -> Unit)?, onSort: (() -> Unit)?, onSettings: () -> Unit, onViewMode: (() -> Unit)?, onTrash: (() -> Unit)?) {
    val bg = MaterialTheme.colorScheme.background
    val bgAlpha by animateFloatAsState(if (scrolled) 1f else 0f, label = "barBg")
    Box(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.97f * bgAlpha), bg.copy(alpha = 0.88f * bgAlpha), Color.Transparent)))
            .padding(top = topInset, start = 12.dp, end = 12.dp, bottom = 10.dp)
            .height(TOP_BAR_HEIGHT),
    ) {
        if (onBack != null) {
            Box(Modifier.align(Alignment.CenterStart)) {
                CircleBarButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), onBack)
            }
        }
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onSort != null) {
            Surface(
                onClick = onSort, shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shadowElevation = 2.dp,
                modifier = Modifier.height(44.dp),
            ) {
                Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Tune, stringResource(R.string.sort_button), Modifier.size(22.dp))
                }
            }
        }
        if (onViewMode != null) {
            CircleBarButton(
                if (FolderPrefs.list) Icons.Filled.GridView else Icons.AutoMirrored.Filled.ViewList,
                stringResource(if (FolderPrefs.list) R.string.view_grid else R.string.view_list), onViewMode,
            )
        }
        // recycle bin: soft red, with the same "delete forever" icon as the Empty bin button inside the trash
        if (onTrash != null) {
            Surface(
                onClick = onTrash, shape = CircleShape,
                color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shadowElevation = 2.dp, modifier = Modifier.size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.DeleteForever, stringResource(R.string.trash), Modifier.size(22.dp)) }
            }
        }
        // settings: its own button, separate from the sort / display options
        CircleBarButton(Icons.Outlined.Settings, stringResource(R.string.settings), onSettings)
        }
    }
}

@Composable
private fun SelectionBar(title: String, topInset: Dp, onClose: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    Row(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.97f), bg.copy(alpha = 0.88f), Color.Transparent)))
            .padding(top = topInset, start = 8.dp, end = 8.dp, bottom = 10.dp)
            .height(TOP_BAR_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClose) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FloatingNavBar(current: Int, onSelect: (Int) -> Unit) {
    val glass = LocalGlassSource.current
    Surface(
        modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility).padding(bottom = 16.dp)
            .liquidGlass(CircleShape, glass),
        shape = CircleShape,
        color = glassColor(MaterialTheme.colorScheme.surfaceContainerHigh, glass),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = if (Glass.enabled) 0.dp else 6.dp,
        shadowElevation = if (Glass.enabled) 0.dp else 10.dp,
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
private fun DisplaySheet(
    settings: ViewSettings, onGroup: (GroupBy) -> Unit, onSort: (SortBy) -> Unit,
    placeMode: PlaceMode, places: List<Pair<String, Int>>, scan: Pair<Int, Int>?, onPlace: (PlaceMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    var locGranted by remember {
        mutableStateOf(ctx.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    val locLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { locGranted = it }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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

            Text(stringResource(R.string.location), style = MaterialTheme.typography.titleSmall)
            if (!locGranted) {
                OutlinedButton({ locLauncher.launch(android.Manifest.permission.ACCESS_MEDIA_LOCATION) }) {
                    Text(stringResource(R.string.allow_location))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(placeMode is PlaceMode.Off, { onPlace(PlaceMode.Off) }, { Text(stringResource(R.string.place_none)) })
                FilterChip(placeMode is PlaceMode.All, { onPlace(PlaceMode.All) }, { Text(stringResource(R.string.place_all)) })
                places.forEach { (name, count) ->
                    FilterChip(
                        (placeMode as? PlaceMode.Only)?.name == name, { onPlace(PlaceMode.Only(name)) },
                        { Text("$name · $count") },
                    )
                }
            }
            if (scan != null) {
                if (scan.second == 0) {
                    Text(stringResource(R.string.naming_places), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    Text(stringResource(R.string.scanning_places, scan.first, scan.second), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { scan.first.toFloat() / scan.second }, modifier = Modifier.fillMaxWidth())
                }
            } else if (places.isEmpty()) {
                Text(stringResource(R.string.no_places), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                stringResource(R.string.places_need_internet), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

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
