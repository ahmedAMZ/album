package com.album.app.util

import android.graphics.Color
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.SingleColorLut
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The "Adjust" sliders (brightness, contrast, ...) turned into ONE colour look-up table (a 33x33x33 cube that says
 * "this input colour becomes that output colour"). The same table drives the live preview and the exported video, so what
 * you see is what you get, and every slider - even the selective ones like highlights, shadows and skin tone - is a
 * single cheap GPU step per frame.
 *
 * All values are in -1..1, 0 = untouched, in the order of the constants below.
 */
@UnstableApi
object AdjustLut {
    const val BRIGHTNESS = 0
    const val CONTRAST = 1
    const val BRILLIANCE = 2
    const val WHITE_POINT = 3
    const val BLACK_POINT = 4
    const val HIGHLIGHTS = 5
    const val SHADOWS = 6
    const val SATURATION = 7
    const val WARMTH = 8
    const val TINT = 9
    const val SKIN_TONE = 10
    const val COUNT = 11

    fun isNeutral(v: List<Float>): Boolean = v.size < COUNT || v.all { abs(it) < 0.005f }

    fun effect(v: List<Float>, size: Int = 33): Effect {
        val cube = Array(size) { Array(size) { IntArray(size) } }
        val out = FloatArray(3)
        val last = (size - 1).toFloat()
        for (ri in 0 until size) for (gi in 0 until size) for (bi in 0 until size) {
            transform(v, ri / last, gi / last, bi / last, out)
            cube[ri][gi][bi] = Color.argb(
                255,
                (out[0] * 255f + 0.5f).toInt().coerceIn(0, 255),
                (out[1] * 255f + 0.5f).toInt().coerceIn(0, 255),
                (out[2] * 255f + 0.5f).toInt().coerceIn(0, 255),
            )
        }
        return SingleColorLut.createFromCube(cube)
    }

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun luma(r: Float, g: Float, b: Float) = 0.299f * r + 0.587f * g + 0.114f * b

    private fun transform(v: List<Float>, r0: Float, g0: Float, b0: Float, o: FloatArray) {
        var r = r0
        var g = g0
        var b = b0

        // black point / white point: where black and white sit
        val lo = v[BLACK_POINT] * 0.12f
        val hi = 1f - v[WHITE_POINT] * 0.12f
        val span = max(hi - lo, 0.2f)
        r = ((r - lo) / span).coerceIn(0f, 1f)
        g = ((g - lo) / span).coerceIn(0f, 1f)
        b = ((b - lo) / span).coerceIn(0f, 1f)

        // brightness: a gamma curve, so blacks and whites stay put while the middle moves
        val gamma = 1f - 0.6f * v[BRIGHTNESS]
        if (gamma != 1f) {
            r = r.pow(gamma); g = g.pow(gamma); b = b.pow(gamma)
        }

        // contrast around the middle grey
        val c = v[CONTRAST]
        val k = if (c >= 0f) 1f + c else 1f + c * 0.8f
        r = ((r - 0.5f) * k + 0.5f).coerceIn(0f, 1f)
        g = ((g - 0.5f) * k + 0.5f).coerceIn(0f, 1f)
        b = ((b - 0.5f) * k + 0.5f).coerceIn(0f, 1f)

        // brilliance (opens up the shadows and tames the brightest parts), highlights, shadows
        val y = luma(r, g, b)
        val add = v[BRILLIANCE] * (0.30f * (1f - y) * (1f - y) - 0.20f * y * y) +
            v[HIGHLIGHTS] * 0.25f * smooth(0.45f, 1f, y) +
            v[SHADOWS] * 0.25f * (1f - smooth(0f, 0.55f, y))
        r = (r + add).coerceIn(0f, 1f)
        g = (g + add).coerceIn(0f, 1f)
        b = (b + add).coerceIn(0f, 1f)

        // saturation
        val y2 = luma(r, g, b)
        val sf = 1f + v[SATURATION]
        r = (y2 + (r - y2) * sf).coerceIn(0f, 1f)
        g = (y2 + (g - y2) * sf).coerceIn(0f, 1f)
        b = (y2 + (b - y2) * sf).coerceIn(0f, 1f)

        // warmth (orange <-> blue) and tint (green <-> magenta)
        val w = v[WARMTH]
        val t = v[TINT]
        r += w * 0.10f + t * 0.03f
        g += w * 0.02f - t * 0.08f
        b += -w * 0.10f + t * 0.03f

        // skin tone: only colours that look like skin get warmer / cooler
        val s = v[SKIN_TONE]
        if (s != 0f) {
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val d = mx - mn
            if (d > 1e-4f && mx > 1e-4f) {
                var hue = when (mx) {
                    r -> 60f * (((g - b) / d) % 6f)
                    g -> 60f * ((b - r) / d + 2f)
                    else -> 60f * ((r - g) / d + 4f)
                }
                if (hue < 0f) hue += 360f
                val dist = min(abs(hue - 25f), min(abs(hue - 25f + 360f), abs(hue - 25f - 360f)))
                val sat = d / mx
                val wgt = max(0f, 1f - dist / 32f) * smooth(0.12f, 0.30f, sat) * (1f - smooth(0.70f, 0.95f, sat))
                r += s * 0.05f * wgt
                g += s * 0.015f * wgt
                b -= s * 0.05f * wgt
            }
        }

        o[0] = r.coerceIn(0f, 1f)
        o[1] = g.coerceIn(0f, 1f)
        o[2] = b.coerceIn(0f, 1f)
    }
}
