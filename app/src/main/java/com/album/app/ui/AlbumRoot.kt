package com.album.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.album.app.data.Media
import com.album.app.ui.theme.AlbumTheme

data class FolderKey(val id: Long, val name: String, val trash: Boolean)

data class ViewerRequest(val ids: List<Long>, val index: Int, val origin: String, val trash: Boolean)

/** UI state that must survive opening/closing the viewer (scroll positions, open folder, ...). */
@Stable
class MainState(
    val pager: PagerState,
    val allGrid: LazyGridState,
    val videoGrid: LazyGridState,
    val searchGrid: LazyGridState,
    val folderGrid: LazyGridState,
) {
    var openFolder by mutableStateOf<FolderKey?>(null)
    var query by mutableStateOf("")
    var barsVisible by mutableStateOf(true)
    var showDisplay by mutableStateOf(false)
}

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalAnimScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Marks a view as a shared element between the grid thumbnail and the viewer image. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedMedia(key: String): Modifier {
    val s = LocalSharedScope.current ?: return this
    val a = LocalAnimScope.current ?: return this
    return with(s) { this@sharedMedia.sharedElement(rememberSharedContentState(key), a) }
}

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalFoundationApi::class)
@Composable
fun AlbumRoot(vm: MainViewModel) {
    val st = MainState(
        pager = rememberPagerState { 4 },
        allGrid = rememberLazyGridState(),
        videoGrid = rememberLazyGridState(),
        searchGrid = rememberLazyGridState(),
        folderGrid = rememberLazyGridState(),
    ).let { fresh -> remember { fresh } }

    var viewer by remember { mutableStateOf<ViewerRequest?>(null) }
    var player by remember { mutableStateOf<Media?>(null) }

    Box(Modifier.fillMaxSize()) {
        SharedTransitionLayout {
            AnimatedContent(
                targetState = viewer,
                transitionSpec = { fadeIn(tween(280)) togetherWith fadeOut(tween(280)) },
                label = "viewer",
            ) { req ->
                CompositionLocalProvider(
                    LocalSharedScope provides this@SharedTransitionLayout,
                    LocalAnimScope provides this,
                ) {
                    if (req == null) {
                        MainScreen(vm, st) { viewer = it }
                    } else {
                        ViewerScreen(vm, req, onClose = { viewer = null }, onPlay = { player = it })
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = player != null,
            enter = fadeIn() + scaleIn(initialScale = 0.92f),
            exit = fadeOut(),
        ) {
            player?.let { VideoPlayerScreen(it) { player = null } }
        }
    }
}
