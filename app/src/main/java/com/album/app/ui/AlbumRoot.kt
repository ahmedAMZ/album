package com.album.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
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
    val favGrid: LazyGridState,
    val folderGrid: LazyGridState,
    val folderList: LazyGridState,
) {
    var openFolder by mutableStateOf<FolderKey?>(null)
    var barsVisible by mutableStateOf(true)
    var showDisplay by mutableStateOf(false)
}

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalAnimScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

const val VIEWER_ANIM_MS = 200

/**
 * Marks a view as shared between the grid thumbnail and the viewer image.
 * sharedBounds cross-fades the two images while the bounds move, so closing shrinks the picture
 * back to its cell smoothly instead of swapping to a differently-cropped copy.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedMedia(key: String): Modifier {
    val s = LocalSharedScope.current ?: return this
    val a = LocalAnimScope.current ?: return this
    return with(s) {
        this@sharedMedia.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = a,
            enter = fadeIn(tween(VIEWER_ANIM_MS)),
            exit = fadeOut(tween(VIEWER_ANIM_MS)),
            boundsTransform = { _, _ -> tween(durationMillis = VIEWER_ANIM_MS, easing = FastOutSlowInEasing) },
            zIndexInOverlay = 1f,
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalFoundationApi::class)
@Composable
fun AlbumRoot(vm: MainViewModel) {
    val st = MainState(
        pager = rememberPagerState { 4 },
        allGrid = rememberLazyGridState(),
        videoGrid = rememberLazyGridState(),
        favGrid = rememberLazyGridState(),
        folderGrid = rememberLazyGridState(),
        folderList = rememberLazyGridState(),
    ).let { fresh -> remember { fresh } }

    var viewer by remember { mutableStateOf<ViewerRequest?>(null) }
    var player by remember { mutableStateOf<Media?>(null) }
    var editing by remember { mutableStateOf<Media?>(null) }

    Box(Modifier.fillMaxSize()) {
        SharedTransitionLayout {
            AnimatedContent(
                targetState = viewer,
                transitionSpec = { fadeIn(tween(VIEWER_ANIM_MS)) togetherWith fadeOut(tween(VIEWER_ANIM_MS)) },
                label = "viewer",
            ) { req ->
                CompositionLocalProvider(
                    LocalSharedScope provides this@SharedTransitionLayout,
                    LocalAnimScope provides this,
                ) {
                    if (req == null) {
                        MainScreen(vm, st) { viewer = it }
                    } else {
                        ViewerScreen(vm, req, onClose = { viewer = null }, onPlay = { player = it }, onEdit = { editing = it })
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
        AnimatedVisibility(
            visible = editing != null,
            enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.96f, animationSpec = tween(160)),
            exit = fadeOut(tween(120)),
        ) {
            editing?.let { m ->
                EditorScreen(m, onClose = { editing = null }, onSaved = { editing = null; vm.refresh() })
            }
        }
    }
}
