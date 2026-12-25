package com.album.app.ui

import android.content.Context
import android.os.SystemClock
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
 * "Did you know" cards that appear WHEN the user uses a feature and explain everything that feature can do
 * (for example: the first time a picture is deleted, the card explains tap = Trash, press and hold = delete for good).
 *
 *  - every tip is shown once, ever (remembered), and the whole thing can be switched off in Settings or from the card;
 *  - a tip about something the user is doing right now ("urgent") replaces whatever card is showing;
 *    a general tip (opening a picture, scrolling) waits its turn and never follows another card too closely.
 */
object Tips {
    class Tip(val id: String, val icon: ImageVector, val title: Int, val body: Int)

    private val all = listOf(
        Tip("view_image", Icons.Outlined.Gesture, R.string.tip_view_image_title, R.string.tip_view_image_body),
        Tip("view_video", Icons.Outlined.PlayCircle, R.string.tip_view_video_title, R.string.tip_view_video_body),
        Tip("delete", Icons.Outlined.Delete, R.string.tip_delete_title, R.string.tip_delete_body),
        Tip("hide", Icons.Outlined.VisibilityOff, R.string.tip_hide_title, R.string.tip_hide_body),
        Tip("select_items", Icons.Outlined.TaskAlt, R.string.tip_select_items_title, R.string.tip_select_items_body),
        Tip("select_folders", Icons.Outlined.FolderOpen, R.string.tip_select_folders_title, R.string.tip_select_folders_body),
        Tip("grid_scroll", Icons.Outlined.UnfoldMore, R.string.tip_grid_title, R.string.tip_grid_body),
        Tip("sort", Icons.Outlined.Tune, R.string.tip_sort_title, R.string.tip_sort_body),
        Tip("trash", Icons.Outlined.DeleteSweep, R.string.tip_trash_title, R.string.tip_trash_body),
        Tip("hold_reset", Icons.Outlined.RestartAlt, R.string.tip_hold_reset_title, R.string.tip_hold_reset_body),
        Tip("magic_eraser", Icons.Outlined.AutoFixHigh, R.string.tip_magic_title, R.string.tip_magic_body),
        Tip("grid_edit", Icons.Outlined.GridView, R.string.tip_collage_title, R.string.tip_collage_body),
    ).associateBy { it.id }

    private const val MIN_GAP_MS = 25_000L

    /** The card on screen right now (observed by [TipHost]). */
    var current by mutableStateOf<Tip?>(null)
        private set
    private var lastShownAt = 0L

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("tips", Context.MODE_PRIVATE)

    /** Tips can be stopped for good from the card itself, or switched on / off in Settings. */
    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("enabled", on).apply()
        if (!on) current = null
    }

    /** Shows tip [id] if the user has not seen it yet. Returns whether it was shown. */
    fun request(ctx: Context, id: String, urgent: Boolean = false): Boolean {
        if (!isEnabled(ctx)) return false
        val tip = all[id] ?: return false
        val p = prefs(ctx)
        val seen = p.getStringSet("seen", emptySet()) ?: emptySet()
        if (id in seen) return false
        val now = SystemClock.elapsedRealtime()
        if (!urgent && (current != null || now - lastShownAt < MIN_GAP_MS)) return false
        p.edit().putStringSet("seen", HashSet(seen).apply { add(id) }).apply()
        lastShownAt = now
        current = tip
        return true
    }

    fun dismiss() { current = null }
}

/** Asks for the card [id] shortly after this appears, and takes it away again when this goes. */
@Composable
internal fun RequestTip(id: String) {
    val ctx = LocalContext.current
    LaunchedEffect(id) {
        delay(600)          // after the screen has opened
        Tips.request(ctx, id, urgent = true)
    }
    DisposableEffect(id) { onDispose { if (Tips.current?.id == id) Tips.dismiss() } }
}

/** The single place where tip cards are drawn (above everything, over the bottom bar). */
@Composable
fun TipHost(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val tip = Tips.current
    var last by remember { mutableStateOf<Tips.Tip?>(null) }      // keeps the text while the card fades out
    if (tip != null) last = tip
    LaunchedEffect(tip) {
        if (tip != null) {
            delay(20_000)
            if (Tips.current === tip) Tips.dismiss()
        }
    }
    AnimatedVisibility(
        visible = tip != null, modifier = modifier,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
    ) {
        last?.let { TipCard(it, onStop = { Tips.setEnabled(ctx, false) }) { Tips.dismiss() } }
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
                Spacer(Modifier.height(4.dp))
                Text(stringResource(tip.body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onStop) { Text(stringResource(R.string.tip_stop), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    TextButton(onDismiss) { Text(stringResource(R.string.tip_got_it)) }
                }
            }
        }
    }
}
