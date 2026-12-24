package com.album.app.ui

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.album.app.R
import com.album.app.data.Media

private fun viewIntent(uri: Uri, mime: String) =
    Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

/** Package of the app chosen with "Always" for this kind of file, or null when Android would still ask. */
private fun defaultViewer(ctx: Context, intent: Intent): String? {
    val pm = ctx.packageManager
    val best = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo ?: return null
    val handlers = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
    // the system's "Open with" chooser is not one of the handlers
    return best.packageName.takeIf { handlers.any { it.activityInfo.packageName == best.packageName && it.activityInfo.name == best.name } }
}

private fun sampleIntent(sample: Media?, video: Boolean): Intent {
    val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val uri = sample?.let { ContentUris.withAppendedId(collection, it.id) } ?: ContentUris.withAppendedId(collection, 1L)
    // A real media URI is needed by Android's "Open with / Always" resolver. The
    // marker lets ViewActivity immediately finish if Android launches Album after
    // the user chooses it, instead of showing this sample image/video.
    return viewIntent(uri, sample?.mime?.ifEmpty { null } ?: if (video) "video/mp4" else "image/jpeg")
        .putExtra(com.album.app.EXTRA_DEFAULT_VIEWER_SETUP, true)
}

/** Who opens one kind of file now, and whether Album is offered for it at all. */
private data class ViewerState(val current: String?, val currentName: String, val offered: Boolean)

private fun viewerState(ctx: Context, intent: Intent): ViewerState {
    val pm = ctx.packageManager
    val current = defaultViewer(ctx, intent)
    val name = current?.let { pkg ->
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    }.orEmpty()
    val offered = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        .any { it.activityInfo.packageName == ctx.packageName }
    return ViewerState(current, name, offered)
}

private fun openAppInfo(ctx: Context, pkg: String) =
    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))

/** Settings row + dialog: make Album the default app for photos and for videos. */
@Composable
fun DefaultAppItem(vm: MainViewModel) {
    var show by remember { mutableStateOf(false) }
    ListItem(
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        leadingContent = { Icon(Icons.Outlined.PhotoLibrary, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(stringResource(R.string.default_app_title)) },
        supportingContent = { Text(stringResource(R.string.default_app_body)) },
        modifier = Modifier.clickable { show = true },
    )
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text(stringResource(R.string.default_app_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.default_app_how))
                    DefaultRow(vm, video = false)
                    DefaultRow(vm, video = true)
                }
            },
            confirmButton = { TextButton({ show = false }) { Text(stringResource(R.string.default_app_close)) } },
        )
    }
}

@Composable
private fun DefaultRow(vm: MainViewModel, video: Boolean) {
    val ctx = LocalContext.current
    val media by vm.media.collectAsStateWithLifecycle()
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumes++ }       // re-check after coming back from the system
    val sample = remember(media, video) { media.firstOrNull { it.isVideo == video } }
    val state = remember(sample, resumes) { viewerState(ctx, sampleIntent(sample, video)) }
    val mine = state.current == ctx.packageName
    val other = state.current?.takeIf { !mine }

    fun launch(block: () -> Unit) {
        try { block() } catch (_: Exception) { Toast.makeText(ctx, R.string.default_app_failed, Toast.LENGTH_LONG).show() }
    }
    fun openSample(list: Boolean) {
        if (sample == null) {
            Toast.makeText(ctx, R.string.default_app_empty, Toast.LENGTH_LONG).show()
            return
        }
        val i = sampleIntent(sample, video)
        // the chooser always lists every app that can open the file; only a plain VIEW offers "Always"
        launch { ctx.startActivity(if (list) Intent.createChooser(i, null) else i) }
    }

    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Text(
            stringResource(if (video) R.string.default_app_videos else R.string.default_app_images),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            when {
                mine -> stringResource(R.string.default_app_is_album)
                other != null -> stringResource(R.string.default_app_other, state.currentName)
                else -> stringResource(R.string.default_app_none)
            },
            color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(if (state.offered) R.string.default_app_offered else R.string.default_app_not_offered),
            style = MaterialTheme.typography.bodySmall,
            color = if (state.offered) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
        if (!mine) {
            Button(
                {
                    if (other != null) {
                        // only the user can clear another app's default, on that app's info page
                        Toast.makeText(ctx, R.string.default_app_clear, Toast.LENGTH_LONG).show()
                        launch { openAppInfo(ctx, other) }
                    } else openSample(list = false)
                },
                Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Text(
                    if (other != null) stringResource(R.string.default_app_clear_button, state.currentName)
                    else stringResource(R.string.default_app_set),
                )
            }
        }
        TextButton({ openSample(list = true) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.default_app_list)) }
    }
}
