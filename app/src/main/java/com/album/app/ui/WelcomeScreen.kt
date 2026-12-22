package com.album.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.album.app.R
import com.album.app.data.FileOps
import com.album.app.util.hasMediaPermission
import com.album.app.util.mediaPermissions

/** First-launch page: app version, the permissions Album uses (each can be allowed right here) and the credits. */
@Composable
fun WelcomeScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var media by remember { mutableStateOf(ctx.hasMediaPermission()) }
    var location by remember { mutableStateOf(hasLocation(ctx)) }
    var allFiles by remember { mutableStateOf(FileOps.hasAccess()) }
    fun refresh() { media = ctx.hasMediaPermission(); location = hasLocation(ctx); allFiles = FileOps.hasAccess() }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    val version = remember {
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(96.dp).clip(RoundedCornerShape(30.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.PhotoLibrary, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Spacer(Modifier.height(20.dp))
                Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                    Text(
                        stringResource(R.string.welcome_version, version),
                        Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge,
                    )
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    stringResource(R.string.welcome_intro), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(Modifier.height(20.dp))

                PermissionRow(Icons.Filled.PhotoLibrary, R.string.perm_media_title, R.string.perm_media_body, media) {
                    launcher.launch(mediaPermissions)
                }
                Spacer(Modifier.height(10.dp))
                PermissionRow(Icons.Filled.LocationOn, R.string.perm_location_title, R.string.perm_location_body, location) {
                    launcher.launch(arrayOf(Manifest.permission.ACCESS_MEDIA_LOCATION))
                }
                Spacer(Modifier.height(10.dp))
                PermissionRow(Icons.Filled.Folder, R.string.perm_files_title, R.string.perm_files_body, allFiles) {
                    FileOps.openAccessSettings(ctx)
                }
            }

            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Button(
                    onClick = { if (media) onDone() else launcher.launch(mediaPermissions) },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text(stringResource(if (media) R.string.btn_continue else R.string.grant_access)) }
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.credit_by), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Ahmed Abd El-Aziz", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Made in Egypt 🇪🇬❤️", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PermissionRow(icon: ImageVector, title: Int, body: Int, granted: Boolean, onAllow: () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(10.dp))
            if (granted) {
                Icon(Icons.Filled.CheckCircle, stringResource(R.string.perm_allowed), tint = MaterialTheme.colorScheme.primary)
            } else {
                FilledTonalButton(onAllow, contentPadding = PaddingValues(horizontal = 14.dp)) { Text(stringResource(R.string.allow)) }
            }
        }
    }
}

private fun hasLocation(ctx: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
