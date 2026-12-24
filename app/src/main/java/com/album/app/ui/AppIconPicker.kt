package com.album.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.album.app.R

/** [alias] is the activity-alias of the manifest that carries this icon. */
private class AppIcon(val alias: String, val icon: Int, val label: Int)

private val APP_ICONS = listOf(
    AppIcon("IconClassic", R.mipmap.ic_launcher, R.string.icon_classic),
    AppIcon("IconOcean", R.mipmap.ic_app_ocean, R.string.icon_ocean),
    AppIcon("IconAperture", R.mipmap.ic_app_aperture, R.string.icon_aperture),
    AppIcon("IconStack", R.mipmap.ic_app_stack, R.string.icon_stack),
    AppIcon("IconBloom", R.mipmap.ic_app_bloom, R.string.icon_bloom),
    AppIcon("IconMinimal", R.mipmap.ic_app_minimal, R.string.icon_minimal),
)

private fun component(ctx: Context, icon: AppIcon) = ComponentName(ctx.packageName, "com.album.app.${icon.alias}")

private fun currentIcon(ctx: Context): AppIcon =
    APP_ICONS.firstOrNull { ctx.packageManager.getComponentEnabledSetting(component(ctx, it)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED }
        ?: APP_ICONS.first()

private fun applyIcon(ctx: Context, chosen: AppIcon) {
    fun set(icon: AppIcon, on: Boolean) = ctx.packageManager.setComponentEnabledSetting(
        component(ctx, icon),
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP,
    )
    // the new entry first, so there is never a moment without a launcher icon
    set(chosen, true)
    APP_ICONS.filter { it !== chosen }.forEach { set(it, false) }
}

@Composable
private fun IconImage(icon: AppIcon, size: Int) {
    val ctx = LocalContext.current
    // drawn by the system, so the preview has the same shape as on the home screen
    val bitmap = remember(icon.icon) { ContextCompat.getDrawable(ctx, icon.icon)!!.toBitmap(192, 192).asImageBitmap() }
    Image(bitmap, null, Modifier.size(size.dp))
}

@Composable
fun AppIconItem() {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(currentIcon(ctx)) }
    var show by remember { mutableStateOf(false) }
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = { Icon(Icons.Outlined.Apps, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(stringResource(R.string.icon_title)) },
        supportingContent = { Text(stringResource(current.label)) },
        trailingContent = { IconImage(current, 40) },
        modifier = Modifier.clickable { show = true },
    )
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text(stringResource(R.string.icon_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.icon_note), style = MaterialTheme.typography.bodySmall)
                    APP_ICONS.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { icon ->
                                val selected = icon === current
                                Column(
                                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                        .clickable {
                                            try {
                                                applyIcon(ctx, icon)
                                                current = icon
                                                Toast.makeText(ctx, R.string.icon_changed, Toast.LENGTH_SHORT).show()
                                            } catch (_: Exception) {
                                                Toast.makeText(ctx, R.string.icon_failed, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                        .padding(vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    IconImage(icon, 56)
                                    Text(stringResource(icon.label), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ show = false }) { Text(stringResource(R.string.default_app_close)) } },
        )
    }
}
