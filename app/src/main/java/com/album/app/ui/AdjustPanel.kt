package com.album.app.ui

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import android.graphics.Bitmap
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.album.app.R
import kotlin.math.roundToInt

private class Tool(
    val label: Int, val icon: ImageVector, val range: ClosedFloatingPointRange<Float>,
    val get: (Adjustments) -> Float, val set: (Adjustments, Float) -> Adjustments,
)

private val Tools = listOf(
    Tool(R.string.brightness, Icons.Outlined.LightMode, -0.5f..0.5f, { it.brightness }, { a, v -> a.copy(brightness = v) }),
    Tool(R.string.adj_exposure, Icons.Outlined.Exposure, -1f..1f, { it.exposure }, { a, v -> a.copy(exposure = v) }),
    Tool(R.string.contrast, Icons.Outlined.Tonality, 0.5f..1.6f, { it.contrast }, { a, v -> a.copy(contrast = v) }),
    Tool(R.string.saturation, Icons.Outlined.Palette, 0f..2f, { it.saturation }, { a, v -> a.copy(saturation = v) }),
    Tool(R.string.adj_warm, Icons.Outlined.Thermostat, -1f..1f, { it.warmth }, { a, v -> a.copy(warmth = v) }),
    Tool(R.string.adj_tint, Icons.Outlined.Colorize, -1f..1f, { it.tint }, { a, v -> a.copy(tint = v) }),
    Tool(R.string.adj_skin, Icons.Outlined.Face, -1f..1f, { it.skin }, { a, v -> a.copy(skin = v) }),
    Tool(R.string.adj_hdr, Icons.Outlined.HdrOn, 0f..1f, { it.hdr }, { a, v -> a.copy(hdr = v) }),
    Tool(R.string.adj_shadows, Icons.Outlined.Brightness4, -1f..1f, { it.shadows }, { a, v -> a.copy(shadows = v) }),
    Tool(R.string.adj_highlights, Icons.Outlined.WbSunny, -1f..1f, { it.highlights }, { a, v -> a.copy(highlights = v) }),
    Tool(R.string.adj_sharpness, Icons.Outlined.Details, 0f..1f, { it.sharpness }, { a, v -> a.copy(sharpness = v) }),
    Tool(R.string.adj_vignette, Icons.Outlined.Vignette, 0f..1f, { it.vignette }, { a, v -> a.copy(vignette = v) }),
    Tool(R.string.adj_fade, Icons.Outlined.BlurOn, 0f..1f, { it.fade }, { a, v -> a.copy(fade = v) }),
)

private val Auto = Adjustments(contrast = 1.08f, saturation = 1.12f, shadows = 0.25f, highlights = -0.2f, sharpness = 0.25f)

/** A button for every adjustment; the chosen one gets its slider. A badge marks the ones that were changed. */
@Composable
fun AdjustPanel(value: Adjustments, onChange: (Adjustments) -> Unit) {
    var chosen by remember { mutableIntStateOf(0) }
    val tool = Tools[chosen]
    val current = tool.get(value)
    val neutral = tool.get(Adjustments())
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // shown as -100..100 around the untouched value
            val span = maxOf(tool.range.endInclusive - neutral, neutral - tool.range.start)
            Text("${stringResource(tool.label)} ${((current - neutral) / span * 100).roundToInt()}", Modifier.width(120.dp), style = MaterialTheme.typography.labelLarge)
            Slider(current, { onChange(tool.set(value, it)) }, Modifier.weight(1f), valueRange = tool.range)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Item(R.string.adj_auto, Icons.Outlined.AutoFixHigh, false, false) { onChange(Auto) }
            Tools.forEachIndexed { i, t ->
                Item(
                    t.label, t.icon, i == chosen, t.get(value) != t.get(Adjustments()),
                    // hold: this adjustment goes back to its original value
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        chosen = i
                        if (t.get(value) != t.get(Adjustments())) {
                            onChange(t.set(value, t.get(Adjustments())))
                            Toast.makeText(ctx, R.string.hold_reset_done, Toast.LENGTH_SHORT).show()
                        }
                    },
                ) { chosen = i }
            }
            Item(R.string.reset, Icons.Outlined.RestartAlt, false, false) { onChange(Adjustments()) }
        }
        Text(
            stringResource(R.string.hold_reset_hint), Modifier.fillMaxWidth().padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Item(
    label: Int, icon: ImageVector, selected: Boolean, changed: Boolean,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    Column(Modifier.width(72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BadgedBox(badge = { if (changed) Badge() }) {
            // a plain box instead of an icon button, which has no long press
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer)
                    .combinedClickable(onClick = onClick, onLongClick = onLongClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon, stringResource(label),
                    tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        Text(stringResource(label), maxLines = 1, style = MaterialTheme.typography.labelSmall)
    }
}
