package com.album.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.util.UpdateChecker
import com.album.app.util.UpdateInfo
import kotlinx.coroutines.launch

/** One entry of the "what's new" list. The texts live in strings.xml (first item of the array = title, the rest = changes). */
private class ChangelogEntry(val version: String, val array: Int)

// Newest first. To add a release: add an array in strings.xml (both languages) and one line here.
private val changelog = listOf(
    ChangelogEntry("1.6", R.array.changes_1_6),
    ChangelogEntry("1.5", R.array.changes_1_5),
    ChangelogEntry("1.4", R.array.changes_1_4),
    ChangelogEntry("1.3", R.array.changes_1_3),
    ChangelogEntry("1.2", R.array.changes_1_2),
    ChangelogEntry("1.1", R.array.changes_1_1),
    ChangelogEntry("1.0", R.array.changes_1_0),
)

private enum class UpdateStatus { IDLE, CHECKING, UP_TO_DATE, FAILED, NOT_CONFIGURED, FOUND }

@Composable
fun SettingsScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showLog by remember { mutableStateOf(false) }
    var tipsOn by remember { mutableStateOf(Tips.isEnabled(ctx)) }
    var status by remember { mutableStateOf(UpdateStatus.IDLE) }
    var found by remember { mutableStateOf<UpdateInfo?>(null) }
    val versionName = remember {
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
    }

    BackHandler { if (showLog) showLog = false else onClose() }

    Surface(Modifier.fillMaxSize()) {
        if (showLog) {
            ChangelogPage(versionName) { showLog = false }
        } else {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                PageHeader(stringResource(R.string.settings), onClose)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    // Tips: continue or stop for good
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Lightbulb, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.tips_setting_title)) },
                        supportingContent = { Text(stringResource(R.string.tips_setting_body)) },
                        trailingContent = { Switch(tipsOn, { tipsOn = it; Tips.setEnabled(ctx, it) }) },
                        modifier = Modifier.clickable { tipsOn = !tipsOn; Tips.setEnabled(ctx, tipsOn) },
                    )
                    // Check for updates now
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.SystemUpdate, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.settings_update_title)) },
                        supportingContent = {
                            Text(
                                stringResource(
                                    when (status) {
                                        UpdateStatus.IDLE -> R.string.settings_update_idle
                                        UpdateStatus.CHECKING -> R.string.update_checking
                                        UpdateStatus.UP_TO_DATE -> R.string.update_uptodate
                                        UpdateStatus.FAILED -> R.string.update_check_failed
                                        UpdateStatus.NOT_CONFIGURED -> R.string.update_not_configured
                                        UpdateStatus.FOUND -> R.string.update_found
                                    },
                                ),
                            )
                        },
                        trailingContent = {
                            if (status == UpdateStatus.CHECKING) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                        },
                        modifier = Modifier.clickable(enabled = status != UpdateStatus.CHECKING) {
                            status = UpdateStatus.CHECKING
                            scope.launch {
                                when (val r = UpdateChecker.checkNow(ctx)) {
                                    is UpdateChecker.CheckResult.Newer -> { found = r.info; status = UpdateStatus.FOUND }
                                    UpdateChecker.CheckResult.UpToDate -> status = UpdateStatus.UP_TO_DATE
                                    UpdateChecker.CheckResult.Failed -> status = UpdateStatus.FAILED
                                    UpdateChecker.CheckResult.NotConfigured -> status = UpdateStatus.NOT_CONFIGURED
                                }
                            }
                        },
                    )
                    // What changed in every version
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.NewReleases, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.changelog_title)) },
                        supportingContent = { Text(stringResource(R.string.changelog_body)) },
                        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        modifier = Modifier.clickable { showLog = true },
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(stringResource(R.string.app_name)) },
                        supportingContent = { Text(stringResource(R.string.welcome_version, versionName)) },
                    )
                }
            }
        }
    }

    found?.let { info -> UpdateDialog(info) { found = null; status = UpdateStatus.IDLE } }
}

@Composable
private fun PageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        Spacer(Modifier.width(4.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ChangelogPage(installed: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        PageHeader(stringResource(R.string.changelog_title), onBack)
        LazyColumn(
            Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.changelog_installed, installed),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            itemsIndexed(changelog) { index, entry ->
                val lines = remember(entry.array) { ctx.resources.getStringArray(entry.array).toList() }
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                                Text(entry.version, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            }
                            if (index == 0) {
                                Text(stringResource(R.string.changelog_latest), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text(lines.firstOrNull().orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        lines.drop(1).forEach { line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("•", color = MaterialTheme.colorScheme.primary)
                                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
