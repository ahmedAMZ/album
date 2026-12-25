package com.album.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp

/**
 * A slider for the size of a tool: the track is a wedge that goes from thin (small) to thick (large), and the thumb is a
 * dot that grows with the value, so the size can be seen while choosing it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SizeSlider(
    value: Float,
    onChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
) {
    val part = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    val active = MaterialTheme.colorScheme.primary
    val rest = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    val ring = MaterialTheme.colorScheme.surface
    Slider(
        value = value,
        onValueChange = onChange,
        valueRange = range,
        modifier = modifier,
        thumb = {
            // the slot keeps one width so the track does not move while the dot grows
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(lerp(10.dp, 30.dp, part)).background(active, CircleShape).border(2.dp, ring, CircleShape))
            }
        },
        track = {
            Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                // mirrored in right-to-left layouts, where the small end is on the right
                scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
                    wedge(rest)
                    clipRect(left = -size.height, right = size.width * part) { wedge(active) }
                }
            }
        },
    )
}

private fun DrawScope.wedge(color: Color) {
    val thin = 1.5.dp.toPx()
    val thick = 10.dp.toPx()
    val mid = size.height / 2f
    drawPath(
        Path().apply {
            moveTo(0f, mid - thin)
            lineTo(size.width, mid - thick)
            lineTo(size.width, mid + thick)
            lineTo(0f, mid + thin)
            close()
        },
        color,
    )
}
