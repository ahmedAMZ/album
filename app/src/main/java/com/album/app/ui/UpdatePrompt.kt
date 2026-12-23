package com.album.app.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.album.app.R
import com.album.app.util.UpdateChecker
import com.album.app.util.UpdateInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Checks for a newer version shortly after the app opens (every time it opens, and again when you come back to it
 * after 10 minutes; never in the way of loading the gallery) and, when there is one, offers it in a dialog: download inside the app, then install.
 */
@Composable
fun UpdatePrompt() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var downloadingNow by remember { mutableStateOf(false) }

    // Every time the app is opened it looks for a new version right away (after a moment, so the gallery shows first).
    var firstCheckDone by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(1500)
        UpdateChecker.check(ctx)?.let { if (!UpdateChecker.snoozed(ctx, it.versionCode)) info = it }
        firstCheckDone = true
    }
    // Coming back to the app after a while (not opened from scratch): checks again, at most every 10 minutes.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (firstCheckDone && info == null && UpdateChecker.due(ctx)) {
            scope.launch {
                UpdateChecker.check(ctx)?.let { if (!UpdateChecker.snoozed(ctx, it.versionCode)) info = it }
            }
        }
    }

    info?.let { UpdateDialog(it) { info = null } }
}

/** The "update available" dialog: download inside the app, then hand the APK to Android's installer. */
@Composable
fun UpdateDialog(i: UpdateInfo, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }       // null = not downloading, < 0 = size unknown
    var apk by remember { mutableStateOf<File?>(null) }
    var failed by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var canInstall by remember { mutableStateOf(UpdateChecker.canInstall(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = UpdateChecker.canInstall(ctx) }

    fun download() {
        failed = false
        progress = -1f
        job = scope.launch {
            try {
                apk = UpdateChecker.download(ctx, i) { done, total -> progress = if (total > 0) done.toFloat() / total else -1f }
                progress = null
            } catch (e: CancellationException) {
                progress = null
                throw e
            } catch (_: Throwable) {
                progress = null
                failed = true
            }
        }
    }

    val downloading = progress != null
    AlertDialog(
        onDismissRequest = { if (!downloading) { UpdateChecker.snooze(ctx, i.versionCode); onClose() } },
        title = { Text(stringResource(R.string.update_title)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val size = if (i.size > 0) Formatter.formatShortFileSize(ctx, i.size) else ""
                Text(stringResource(R.string.update_body, i.versionName, size))
                if (i.notes.isNotBlank() && !downloading) {
                    // first line = title of the release, the others = changes
                    val lines = i.notes.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    Column(
                        Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(stringResource(R.string.update_whats_new), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        lines.forEachIndexed { n, line ->
                            if (n == 0 && lines.size > 1) Text(line, style = MaterialTheme.typography.titleSmall)
                            else Text("• $line", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                progress?.let { p ->
                    if (p >= 0f) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.update_downloading), style = MaterialTheme.typography.bodySmall)
                }
                if (failed) Text(stringResource(R.string.update_failed), color = MaterialTheme.colorScheme.error)
                if (apk != null && !canInstall) Text(stringResource(R.string.update_allow), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            when {
                downloading -> {}
                apk != null -> TextButton({
                    val f = apk
                    if (f != null) {
                        if (!canInstall) UpdateChecker.openInstallSettings(ctx)
                        else if (!UpdateChecker.install(ctx, f)) failed = true
                    }
                }) { Text(stringResource(if (canInstall) R.string.update_install else R.string.update_allow_button)) }
                else -> TextButton({ download() }) { Text(stringResource(if (failed) R.string.update_retry else R.string.update_now)) }
            }
        },
        dismissButton = {
            if (downloading) {
                TextButton({ job?.cancel() }) { Text(stringResource(R.string.cancel)) }
            } else {
                TextButton({ UpdateChecker.snooze(ctx, i.versionCode); onClose() }) { Text(stringResource(R.string.update_later)) }
            }
        },
    )
}
