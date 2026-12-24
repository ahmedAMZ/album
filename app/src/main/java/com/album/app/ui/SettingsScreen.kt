package com.album.app.ui

import androidx.compose.material.icons.outlined.Home
import com.album.app.data.StartPage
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
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.foundation.lazy.grid.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.outlined.BlurOn
import com.album.app.R
import com.album.app.data.Vault
import com.album.app.util.VaultBiometric
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Shield
import com.album.app.util.UpdateChecker
import com.album.app.util.UpdateInfo
import kotlinx.coroutines.launch

/** One entry of the "what's new" list. The texts live in strings.xml (first item of the array = title, the rest = changes). */
private class ChangelogEntry(val version: String, val array: Int)

// Newest first. To add a release: add an array in strings.xml (both languages), one line here, raise `base` in
// version.properties to the same number and update release-notes/en.txt + ar.txt (shown in the update window).
// The newest entry shows the exact installed build number (e.g. 1.7.123).
private val changelog = listOf(
    ChangelogEntry("1.9", R.array.changes_1_9),
    ChangelogEntry("1.8", R.array.changes_1_8),
    ChangelogEntry("1.7", R.array.changes_1_7),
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
fun SettingsScreen(vm: MainViewModel, onOpenVault: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showLog by remember { mutableStateOf(false) }
    var showHidden by remember { mutableStateOf(false) }
    var vaultSetup by remember { mutableStateOf<SetupMode?>(null) }     // pattern screens shown above the settings
    var vaultOff by remember { mutableStateOf(false) }
    val hiddenFiles by vm.hiddenFiles.collectAsStateWithLifecycle()
    val hiddenFolders by vm.hiddenFolders.collectAsStateWithLifecycle()
    var tipsOn by remember { mutableStateOf(Tips.isEnabled(ctx)) }
    var status by remember { mutableStateOf(UpdateStatus.IDLE) }
    var found by remember { mutableStateOf<UpdateInfo?>(null) }
    val versionName = remember {
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
    }

    BackHandler { if (showLog) showLog = false else if (showHidden) showHidden = false else onClose() }

    Surface(Modifier.fillMaxSize()) {
      Box(Modifier.fillMaxSize()) {
        if (showLog) {
            ChangelogPage(versionName) { showLog = false }
        } else if (showHidden) {
            HiddenPage(vm) { showHidden = false }
        } else {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                PageHeader(stringResource(R.string.settings), onClose)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    SettingsSection(R.string.section_appearance) {
                        // Launcher icon
                        AppIconItem()
                        // Liquid glass look of the floating bars
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = { Icon(Icons.Outlined.BlurOn, null, tint = MaterialTheme.colorScheme.primary) },
                            headlineContent = { Text(stringResource(R.string.glass_title)) },
                            supportingContent = {
                                Text(stringResource(if (android.os.Build.VERSION.SDK_INT >= 31) R.string.glass_body else R.string.glass_body_old))
                            },
                            trailingContent = { Switch(Glass.enabled, { Glass.set(ctx, it) }) },
                            modifier = Modifier.clickable { Glass.set(ctx, !Glass.enabled) },
                        )
                        // Tips: continue or stop for good
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = { Icon(Icons.Outlined.Lightbulb, null, tint = MaterialTheme.colorScheme.primary) },
                            headlineContent = { Text(stringResource(R.string.tips_setting_title)) },
                            supportingContent = { Text(stringResource(R.string.tips_setting_body)) },
                            trailingContent = { Switch(tipsOn, { tipsOn = it; Tips.setEnabled(ctx, it) }) },
                            modifier = Modifier.clickable { tipsOn = !tipsOn; Tips.setEnabled(ctx, tipsOn) },
                        )
                    }
                    SettingsSection(R.string.section_general) {
                        StartPageItem()
                        // Make Album the default viewer
                        DefaultAppItem(vm)
                    }
                    SettingsSection(R.string.section_protection) {
                        AppLockSettings()
                        // Hidden pictures, videos and folders
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = { Icon(Icons.Outlined.VisibilityOff, null, tint = MaterialTheme.colorScheme.primary) },
                            headlineContent = { Text(stringResource(R.string.hidden_title)) },
                            supportingContent = { Text(stringResource(R.string.hidden_body, hiddenFolders.size, hiddenFiles.size)) },
                            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                            modifier = Modifier.clickable { showHidden = true },
                        )
                        // Private vault: switch, open, change the pattern
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = { Icon(Icons.Outlined.Shield, null, tint = MaterialTheme.colorScheme.primary) },
                            headlineContent = { Text(stringResource(R.string.vault_title)) },
                            supportingContent = { Text(stringResource(R.string.vault_setting_body)) },
                            trailingContent = {
                                Switch(Vault.enabled, { on ->
                                    if (!on) vaultOff = true
                                    else if (Vault.hasPattern) Vault.enable(true)
                                    else vaultSetup = SetupMode.FIRST      // first time: explain, then draw the pattern
                                })
                            },
                            modifier = Modifier.clickable {
                                if (Vault.enabled) vaultOff = true else if (Vault.hasPattern) Vault.enable(true) else vaultSetup = SetupMode.FIRST
                            },
                        )
                        if (Vault.enabled) {
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = { Icon(Icons.Outlined.LockOpen, null, tint = MaterialTheme.colorScheme.primary) },
                                headlineContent = { Text(stringResource(R.string.vault_open)) },
                                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                                modifier = Modifier.clickable { onOpenVault() },
                            )
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = { Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.primary) },
                                headlineContent = { Text(stringResource(R.string.vault_change_pattern)) },
                                supportingContent = { Text(stringResource(R.string.vault_change_pattern_body)) },
                                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                                modifier = Modifier.clickable { vaultSetup = SetupMode.CHANGE },
                            )
                            // Fingerprint as a shortcut for the pattern
                            val bioAvailable = remember { VaultBiometric.available(ctx) }
                            val bioTitle = stringResource(R.string.vault_bio_prompt_title)
                            val bioEnable = stringResource(R.string.vault_bio_enable_sub)
                            val bioCancel = stringResource(R.string.cancel)
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = { Icon(Icons.Filled.Fingerprint, null, tint = MaterialTheme.colorScheme.primary) },
                                headlineContent = { Text(stringResource(R.string.vault_bio_title)) },
                                supportingContent = { Text(stringResource(if (bioAvailable) R.string.vault_bio_body else R.string.vault_bio_none)) },
                                trailingContent = {
                                    Switch(
                                        Vault.biometric && bioAvailable,
                                        { on ->
                                            if (!on) Vault.useBiometric(false)
                                            else VaultBiometric.prompt(ctx, bioTitle, bioEnable, bioCancel, onSuccess = { Vault.useBiometric(true) })   // confirm once before turning on
                                        },
                                        enabled = bioAvailable,
                                    )
                                },
                            )
                        }
                    }
                    SettingsSection(R.string.section_updates) {
                        // Check for updates now
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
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
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = { Icon(Icons.Outlined.NewReleases, null, tint = MaterialTheme.colorScheme.primary) },
                            headlineContent = { Text(stringResource(R.string.changelog_title)) },
                            supportingContent = { Text(stringResource(R.string.changelog_body)) },
                            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                            modifier = Modifier.clickable { showLog = true },
                        )
                    }
                    SettingsSection(R.string.section_about) {
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = { Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.primary) },
                            headlineContent = { Text(stringResource(R.string.app_name)) },
                            supportingContent = { Text(stringResource(R.string.welcome_version, versionName)) },
                        )
                    }
                }
            }
        }
        vaultSetup?.let { mode ->
            PatternSetupFlow(
                mode,
                onDone = { if (mode == SetupMode.FIRST) Vault.enable(true); vaultSetup = null },
                onClose = { vaultSetup = null },
            )
        }
      }
    }

    if (vaultOff) {
        AlertDialog(
            onDismissRequest = { vaultOff = false },
            title = { Text(stringResource(R.string.vault_off_title)) },
            text = { Text(stringResource(R.string.vault_off_body)) },
            confirmButton = { TextButton({ vaultOff = false; Vault.enable(false) }) { Text(stringResource(R.string.vault_turn_off)) } },
            dismissButton = { TextButton({ vaultOff = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    found?.let { info -> UpdateDialog(info) { found = null; status = UpdateStatus.IDLE } }
}

/** Chooses the tab that opens with the app. */
@Composable
private fun StartPageItem() {
    val ctx = LocalContext.current
    var page by remember { mutableIntStateOf(StartPage.get(ctx)) }
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = { Icon(Icons.Outlined.Home, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(stringResource(R.string.start_page)) },
        supportingContent = {
            Column {
                listOf(StartPage.MEDIA to R.string.start_media, StartPage.FOLDERS to R.string.start_folders).forEach { (value, label) ->
                    FilterChip(page == value, { page = value; StartPage.set(ctx, value) }, { Text(stringResource(label)) })
                }
            }
        },
    )
}

/** A titled card that groups related settings. The rows are see-through so the card colour shows. */
@Composable
private fun SettingsSection(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Text(
        stringResource(title), Modifier.padding(start = 28.dp, end = 28.dp, top = 16.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
    )
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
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
                                Text(if (index == 0 && installed.startsWith(entry.version)) installed else entry.version, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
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
