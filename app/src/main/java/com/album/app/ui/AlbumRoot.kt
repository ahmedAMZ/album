package com.album.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import com.album.app.data.StartPage
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.imageLoader
import coil.memory.MemoryCache
import com.album.app.data.Media
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
    val trashGrid: LazyGridState,
) {
    var openFolder by mutableStateOf<FolderKey?>(null)
    var barsVisible by mutableStateOf(true)
    var showDisplay by mutableStateOf(false)
    var showSettings by mutableStateOf(false)
    var showVault by mutableStateOf(false)      // the private vault (above Settings)
    var showTrash by mutableStateOf(false)      // the Trash is its own page, not a folder of the Folders tab
}

/** Opening / closing time of the viewer. */
const val VIEWER_ANIM_MS = 290

/** Material "emphasized decelerate" curve: quick start, very soft landing. */
val EmphasizedEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Open / close of the viewer: eases in a little AND lands softly, so the picture glides instead of snapping. */
val ViewerEasing = CubicBezierEasing(0.33f, 0.0f, 0.12f, 1f)

/**
 * Lets the viewer find the on-screen rectangle of a grid thumbnail (to fly the picture out of / back into its cell),
 * scroll the grid so that cell is visible, and hide the real cell while its picture is "in flight".
 */
@Stable
class CellRegistry {
    var hiddenKey by mutableStateOf<String?>(null)
    val lookups = HashMap<String, (Long) -> Rect?>()
    val scrollers = HashMap<String, suspend (Long) -> Unit>()

    fun rect(origin: String, id: Long): Rect? = lookups[origin]?.invoke(id)

    suspend fun reveal(origin: String, id: Long) {
        if (rect(origin, id) == null) scrollers[origin]?.invoke(id)
    }
}

val LocalCellRegistry = staticCompositionLocalOf<CellRegistry?> { null }

/**
 * The grid stays composed underneath the whole time. Opening/closing only animates one "hero" picture
 * (cell rectangle <-> fitted full-screen rectangle) plus a black backdrop, using layout/draw-phase reads only,
 * so nothing is recomposed while it runs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumRoot(vm: MainViewModel) {
    val startPage = LocalContext.current.let { c -> remember { StartPage.get(c) } }
    val st = MainState(
        pager = rememberPagerState(initialPage = startPage) { 4 },
        allGrid = rememberLazyGridState(),
        videoGrid = rememberLazyGridState(),
        favGrid = rememberLazyGridState(),
        folderGrid = rememberLazyGridState(),
        folderList = rememberLazyGridState(),
        trashGrid = rememberLazyGridState(),
    ).let { fresh -> remember { fresh } }

    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val registry = remember { CellRegistry() }
    val progress = remember { Animatable(0f) }
    val byId by vm.byId.collectAsStateWithLifecycle()

    var viewer by remember { mutableStateOf<ViewerRequest?>(null) }
    var editing by remember { mutableStateOf<Media?>(null) }
    var heroOn by remember { mutableStateOf(false) }
    var heroMedia by remember { mutableStateOf<Media?>(null) }
    var heroFrom by remember { mutableStateOf<Rect?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var currentId by remember { mutableLongStateOf(-1L) }
    var busy by remember { mutableStateOf(false) }

    fun open(req: ViewerRequest) {
        if (busy) return
        val id = req.ids.getOrNull(req.index) ?: return
        busy = true
        scope.launch {
            currentId = id
            heroFrom = registry.rect(req.origin, id)
            heroMedia = byId[id]
            // Background: start decoding the viewer's first picture right now, the open animation hides the few ms it takes.
            byId[id]?.takeIf { !it.isVideo }?.let { ctx.imageLoader.enqueue(com.album.app.util.previewRequest(ctx, it.uri, com.album.app.util.ImageVersion.of(it.id))) }
            dragOffset = 0f
            registry.hiddenKey = "${req.origin}-$id"
            heroOn = true
            progress.snapTo(0f)
            viewer = req
            withFrameNanos { }          // let the viewer compose in a frame of its own, then start the clock
            progress.animateTo(1f, tween(VIEWER_ANIM_MS, easing = ViewerEasing))
            heroOn = false
            busy = false
        }
    }

    fun close(drag: Float) {
        val req = viewer ?: return
        if (busy) return
        busy = true
        scope.launch {
            val id = currentId
            registry.reveal(req.origin, id)
            heroFrom = registry.rect(req.origin, id)
            heroMedia = byId[id]
            dragOffset = drag
            registry.hiddenKey = "${req.origin}-$id"
            heroOn = true
            progress.animateTo(0f, tween(VIEWER_ANIM_MS * 9 / 10, easing = ViewerEasing))
            viewer = null
            heroOn = false
            registry.hiddenKey = null
            busy = false
        }
    }

    CompositionLocalProvider(LocalCellRegistry provides registry) {
        Box(Modifier.fillMaxSize()) {
            val glass = rememberGlassSource()
            CompositionLocalProvider(LocalGlassSource provides glass) {
                MainScreen(vm, st) { open(it) }
            }

            viewer?.let { req ->
                if (heroOn) {
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = progress.value }.background(Color.Black))
                }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (heroOn) 0f else 1f }) {
                    ViewerScreen(
                        vm, req, ready = !heroOn,
                        onClose = { close(0f) }, onDragClose = { close(it) },
                        onCurrent = { currentId = it }, onEdit = { editing = it }, editorOpen = editing != null,
                    )
                }
                if (heroOn) {
                    heroMedia?.let { m -> Hero(m, heroFrom, { progress.value }, dragOffset) }
                    // swallow touches while the picture is flying
                    Box(
                        Modifier.fillMaxSize().pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        },
                    )
                }
            }

            AnimatedVisibility(
                visible = editing != null,
                enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.96f, animationSpec = tween(160)),
                exit = fadeOut(tween(120)),
            ) {
                editing?.let { m ->
                    if (m.isVideo) VideoEditorScreen(m, onClose = { editing = null }, onSaved = { editing = null; vm.refresh() })
                    else EditorScreen(m, onClose = { editing = null }, onSaved = { editing = null; vm.refresh() })
                }
            }

            // "did you know" cards: drawn once, above the gallery and the viewer
            TipHost(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 104.dp))
        }
    }
}

/** The flying picture: grows from the grid cell (cropped square) into the picture's fitted full-screen rectangle. */
@Composable
private fun Hero(m: Media, from: Rect?, progress: () -> Float, dragOffset: Float) {
    val ctx = LocalContext.current
    val bmp = remember(m.uri) { ctx.imageLoader.memoryCache?.get(MemoryCache.Key(com.album.app.util.bestThumbKey(ctx, m.uri, com.album.app.util.ImageVersion.of(m.id))))?.bitmap }
    val aspect = remember(m.uri, bmp) {
        val t = if (bmp != null && bmp.height > 0) bmp.width.toFloat() / bmp.height else 0f
        val d = if (m.width > 0 && m.height > 0) m.width.toFloat() / m.height else 0f
        fun near(a: Float, b: Float) = a > 0f && b > 0f && kotlin.math.abs(a - b) / b < 0.06f
        when {
            t == 0f && d == 0f -> 1f
            t == 0f -> d
            d == 0f -> t
            near(t, d) -> t                 // thumbnail and file agree
            near(t, 1f / d) -> t            // file stored turned by 90 degrees: the thumbnail is the upright one
            else -> d                       // thumbnail is framed differently (mirrored photos): trust the real size
        }
    }
    Box(
        Modifier.fillMaxSize()
            .layout { measurable, constraints ->
                val w = constraints.maxWidth.toFloat()
                val h = constraints.maxHeight.toFloat()
                val fw = if (aspect > w / h) w else h * aspect
                val fh = if (aspect > w / h) w / aspect else h
                val p = progress()
                val endL = (w - fw) / 2f
                val endT = (h - fh) / 2f + dragOffset * p
                val l: Float
                val t: Float
                val rw: Float
                val rh: Float
                if (from != null) {
                    l = lerp(from.left, endL, p); t = lerp(from.top, endT, p)
                    rw = lerp(from.width, fw, p); rh = lerp(from.height, fh, p)
                } else {
                    val s = 0.88f + 0.12f * p
                    rw = fw * s; rh = fh * s
                    l = (w - rw) / 2f; t = (h - rh) / 2f + dragOffset * p
                }
                val placeable = measurable.measure(Constraints.fixed(rw.roundToInt().coerceAtLeast(1), rh.roundToInt().coerceAtLeast(1)))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(l.roundToInt(), t.roundToInt()) }
            }
            .clipToBounds()
            .graphicsLayer { alpha = if (from == null) progress() else 1f },
    ) {
        if (bmp != null) {
            Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Thumb(m, 256, Modifier.fillMaxSize(), ContentScale.Crop)
        }
    }
}
