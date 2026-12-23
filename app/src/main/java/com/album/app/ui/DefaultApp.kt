package com.album.app.ui

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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

/** Settings row + dialog: make Album the default app for photos and for videos. */
@Composable
fun DefaultAppItem(vm: MainViewModel) {
    var show by remember { mutableStateOf(false) }
    ListItem(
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
                Column {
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
    val current = remember(sample, resumes) { defaultViewer(ctx, sampleIntent(sample, video)) }
    val mine = current == ctx.packageName
    ListItem(
        headlineContent = { Text(stringResource(if (video) R.string.default_app_videos else R.string.default_app_images)) },
        supportingContent = {
            Text(
                stringResource(
                    when {
                        mine -> R.string.default_app_is_album
                        current != null -> R.string.default_app_other
                        else -> R.string.default_app_choose
                    },
                ),
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(enabled = !mine) {
            try {
                if (current != null) {
                    // another app holds the default: only the user can clear it, on that app's info page
                    Toast.makeText(ctx, R.string.default_app_clear, Toast.LENGTH_LONG).show()
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$current")))
                } else if (sample != null) {
                    // a plain VIEW (no createChooser) is what offers "Just once / Always"
                    ctx.startActivity(sampleIntent(sample, video))
                } else {
                    Toast.makeText(ctx, R.string.default_app_empty, Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                Toast.makeText(ctx, R.string.default_app_failed, Toast.LENGTH_LONG).show()
            }
        },
    )
}
