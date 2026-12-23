package com.album.app.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.album.app.R
import kotlinx.coroutines.delay

/**
 * Small "did you know" cards that teach one feature at a time.
 *  - every tip is shown ONCE, ever (remembered);
 *  - never during the first launches, at most one per session, and at least [GAP_MS] between two tips,
 *    so they stay occasional and never feel like nagging;
 *  - a tip belongs to the screen where the feature is used, and waits a moment after the screen appears.
 */
object Tips {
    enum class Where { GRID, FOLDERS, IMAGE, VIDEO }

    class Tip(val id: String, val where: Where, val icon: ImageVector, val title: Int, val body: Int)

    val all = listOf(
        Tip("grid_pinch", Where.GRID, Icons.Outlined.ZoomIn, R.string.tip_pinch_title, R.string.tip_pinch_body),
        Tip("grid_select", Where.GRID, Icons.Outlined.TouchApp, R.string.tip_select_title, R.string.tip_select_body),
        Tip("grid_fastscroll", Where.GRID, Icons.Outlined.UnfoldMore, R.string.tip_fastscroll_title, R.string.tip_fastscroll_body),
        Tip("grid_sort", Where.GRID, Icons.Outlined.Tune, R.string.tip_sort_title, R.string.tip_sort_body),
        Tip("folders_long", Where.FOLDERS, Icons.Outlined.FolderOpen, R.string.tip_folder_title, R.string.tip_folder_body),
        Tip("image_zoom", Where.IMAGE, Icons.Outlined.ZoomOutMap, R.string.tip_zoom_title, R.string.tip_zoom_body),
        Tip("image_rotate", Where.IMAGE, Icons.Outlined.RotateRight, R.string.tip_rotate_title, R.string.tip_rotate_body),
        Tip("image_details", Where.IMAGE, Icons.Outlined.Info, R.string.tip_details_title, R.string.tip_details_body),
        Tip("image_more", Where.IMAGE, Icons.Outlined.MoreVert, R.string.tip_more_title, R.string.tip_more_body),
        Tip("video_gestures", Where.VIDEO, Icons.Outlined.Brightness6, R.string.tip_video_title, R.string.tip_video_body),
    )

    private const val GAP_MS = 3L * 60 * 60 * 1000          // at least 3 hours between two tips
    private const val FIRST_TIP_AT_LAUNCH = 2               // the first launches are left alone (welcome page, permissions)
    @Volatile private var shownThisSession = false

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("tips", Context.MODE_PRIVATE)

    fun countLaunch(ctx: Context) {
        val p = prefs(ctx)
        p.edit().putInt("launches", p.getInt("launches", 0) + 1).apply()
    }

    /** Tips can be stopped for good from the card itself, or switched on / off in the display options. */
    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("enabled", on).apply() }

    fun next(ctx: Context, where: Where): Tip? {
        if (!isEnabled(ctx) || shownThisSession) return null
        val p = prefs(ctx)
        if (p.getInt("launches", 0) < FIRST_TIP_AT_LAUNCH) return null
        if (System.currentTimeMillis() - p.getLong("last", 0L) < GAP_MS) return null
        val seen = p.getStringSet("seen", emptySet()) ?: emptySet()
        return all.firstOrNull { it.where == where && it.id !in seen }
    }

    fun markShown(ctx: Context, tip: Tip) {
        shownThisSession = true
        val p = prefs(ctx)
        val seen = HashSet(p.getStringSet("seen", emptySet()) ?: emptySet()).apply { add(tip.id) }
        p.edit().putStringSet("seen", seen).putLong("last", System.currentTimeMillis()).apply()
    }
}

/** Shows the next unseen tip for [where] (if the rules allow one), then fades it away on its own after a while. */
@Composable
fun TipHost(where: Tips.Where, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val ctx = LocalContext.current
    var tip by remember { mutableStateOf<Tips.Tip?>(null) }
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(where, enabled) {
        visible = false
        if (!enabled) return@LaunchedEffect
        delay(2500)                                   // let the screen settle first
        val t = Tips.next(ctx, where) ?: return@LaunchedEffect
        tip = t
        Tips.markShown(ctx, t)
        visible = true
        delay(15_000)
        visible = false
    }

    AnimatedVisibility(
        visible = visible && enabled, modifier = modifier,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
    ) {
        tip?.let { TipCard(it, onStop = { Tips.setEnabled(ctx, false); visible = false }) { visible = false } }
    }
}

@Composable
private fun TipCard(tip: Tips.Tip, onStop: () -> Unit, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        tonalElevation = 6.dp, shadowElevation = 10.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(tip.icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.tip_label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(tip.title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text(stringResource(tip.body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onStop) { Text(stringResource(R.string.tip_stop), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    TextButton(onDismiss) { Text(stringResource(R.string.tip_got_it)) }
                }
            }
        }
    }
}
