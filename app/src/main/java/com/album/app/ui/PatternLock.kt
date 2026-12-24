package com.album.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * A 3x3 pattern lock in the style of the new Android lock screen: big soft dots, a thick rounded line that follows the
 * finger, dots that swell when they are picked up, and a small tick of vibration on every dot.
 *
 * Dots are numbered 0..8 (row by row). A dot that lies exactly between two chosen dots (like 1 between 0 and 2) is picked
 * up as well, as on the phone's own lock screen.
 *
 * [error] draws the pattern in the error colour; [resetKey] (change it) clears the drawing; [enabled] = false ignores touches.
 */
@Composable
fun PatternLock(
    modifier: Modifier = Modifier,
    error: Boolean = false,
    enabled: Boolean = true,
    resetKey: Int = 0,
    onStart: () -> Unit = {},
    onComplete: (List<Int>) -> Unit,
) {
    val nodes = remember { mutableStateListOf<Int>() }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val haptic = LocalHapticFeedback.current
    val accent = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    val halo = MaterialTheme.colorScheme.surfaceContainerHighest
    val currentOnComplete by rememberUpdatedState(onComplete)
    val currentOnStart by rememberUpdatedState(onStart)

    LaunchedEffect(resetKey) { nodes.clear(); finger = null }

    Canvas(
        modifier.aspectRatio(1f).pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                nodes.clear()
                currentOnStart()
                val cell = size.width / 3f
                fun center(i: Int) = Offset((i % 3 + 0.5f) * cell, (i / 3 + 0.5f) * cell)
                fun hit(p: Offset): Int {
                    for (i in 0..8) if ((p - center(i)).getDistance() < cell * 0.30f) return i
                    return -1
                }
                fun touch(p: Offset) {
                    val h = hit(p)
                    if (h < 0 || h in nodes) return
                    val last = nodes.lastOrNull()
                    if (last != null) {
                        val r = last / 3 + h / 3
                        val c = last % 3 + h % 3
                        if (r % 2 == 0 && c % 2 == 0) {
                            val mid = (r / 2) * 3 + c / 2
                            if (mid != last && mid != h && mid !in nodes) {
                                nodes.add(mid)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    }
                    nodes.add(h)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                finger = down.position
                touch(down.position)
                do {
                    val ev = awaitPointerEvent(PointerEventPass.Main)
                    val c = ev.changes.firstOrNull() ?: break
                    finger = c.position
                    touch(c.position)
                    c.consume()
                } while (ev.changes.any { it.pressed })
                finger = null
                if (nodes.isNotEmpty()) currentOnComplete(nodes.toList())
            }
        },
    ) {
        val cell = size.width / 3f
        fun center(i: Int) = Offset((i % 3 + 0.5f) * cell, (i / 3 + 0.5f) * cell)

        if (nodes.isNotEmpty()) {
            val path = Path()
            nodes.forEachIndexed { i, n ->
                val c = center(n)
                if (i == 0) path.moveTo(c.x, c.y) else path.lineTo(c.x, c.y)
            }
            finger?.let { path.lineTo(it.x, it.y) }
            drawPath(
                path, accent.copy(alpha = 0.55f),
                style = Stroke(width = cell * 0.17f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        for (i in 0..8) {
            val picked = i in nodes
            val c = center(i)
            if (picked) {
                drawCircle(accent.copy(alpha = 0.18f), radius = cell * 0.30f, center = c)
                drawCircle(accent, radius = cell * 0.13f, center = c)
            } else {
                drawCircle(halo, radius = cell * 0.17f, center = c)
                drawCircle(idle.copy(alpha = 0.75f), radius = cell * 0.055f, center = c)
            }
        }
    }
}
