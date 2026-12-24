package com.album.app.ui

import android.graphics.Bitmap

/** True when an adjustment needs the pixels themselves; the others are a colour matrix. */
val Adjustments.needsPixels get() =
    skin != 0f || hdr != 0f || shadows != 0f || highlights != 0f || sharpness != 0f || vignette != 0f

/**
 * Skin tone, HDR, shadows, highlights, sharpness and vignette. Returns [src] itself when none is used.
 * Works row by row to keep memory low; [check] is called now and then so that a preview can be cancelled.
 */
fun enhance(src: Bitmap, a: Adjustments, check: () -> Unit = {}): Bitmap {
    if (!a.needsPixels) return src
    val w = src.width
    val h = src.height
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    // the light around each pixel, for HDR: a small copy of the photo
    val small = pixelate(src, 64)
    val sw = small.width
    val sh = small.height
    val around = IntArray(sw * sh).also { small.getPixels(it, 0, sw, 0, 0, sw, sh) }
    val light = FloatArray(around.size) { luma(around[it]) }
    fun row(y: Int, into: IntArray) = src.getPixels(into, 0, w, 0, y, w, 1)
    var up = IntArray(w)
    var mid = IntArray(w)
    var down = IntArray(w)
    val res = IntArray(w)
    row(0, up); row(0, mid)
    for (y in 0 until h) {
        if (y % 64 == 0) check()
        row(minOf(y + 1, h - 1), down)
        val fy = (y * (sh - 1f) / maxOf(1, h - 1))
        val y0 = fy.toInt()
        val y1 = minOf(y0 + 1, sh - 1)
        val dy = (y + 0.5f) / h * 2 - 1
        for (x in 0 until w) {
            val p = mid[x]
            var r = (p shr 16 and 255).toFloat()
            var g = (p shr 8 and 255).toFloat()
            var b = (p and 255).toFloat()
            val l = luma(p)
            if (a.sharpness != 0f) {
                val n = (luma(up[x]) + luma(down[x]) + luma(mid[maxOf(x - 1, 0)]) + luma(mid[minOf(x + 1, w - 1)])) / 4f
                val d = (l - n) * a.sharpness * 1.5f
                r += d; g += d; b += d
            }
            val t = l / 255f
            var lift = (a.shadows + a.hdr * 0.6f) * 70f * (1 - t) * (1 - t) * minOf(1f, t * 4)
            lift += (a.highlights - a.hdr * 0.5f) * 70f * t * t
            if (a.hdr != 0f) {
                val fx = x * (sw - 1f) / maxOf(1, w - 1)
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, sw - 1)
                val top = light[y0 * sw + x0] + (light[y0 * sw + x1] - light[y0 * sw + x0]) * (fx - x0)
                val bottom = light[y1 * sw + x0] + (light[y1 * sw + x1] - light[y1 * sw + x0]) * (fx - x0)
                lift += (l - (top + (bottom - top) * (fy - y0))) * a.hdr * 0.6f
                // a little more colour, as HDR pictures have
                val c = a.hdr * 0.2f
                r += (r - l) * c; g += (g - l) * c; b += (b - l) * c
            }
            r += lift; g += lift; b += lift
            if (a.skin != 0f) {
                // how close the colour is to skin (chroma distance), so the rest of the photo stays
                val cb = 128 - 0.169f * r - 0.331f * g + 0.5f * b
                val cr = 128 + 0.5f * r - 0.419f * g - 0.081f * b
                val dist = ((cb - 102) / 25f) * ((cb - 102) / 25f) + ((cr - 153) / 20f) * ((cr - 153) / 20f)
                val k = a.skin * (1.5f - dist).coerceIn(0f, 1f)
                r += 18 * k; g += 4 * k; b -= 12 * k
            }
            if (a.vignette != 0f) {
                val dx = (x + 0.5f) / w * 2 - 1
                val v = 1 - a.vignette * 0.4f * (dx * dx + dy * dy)
                r *= v; g *= v; b *= v
            }
            res[x] = (p and 0xFF000000.toInt()) or (r.toInt().coerceIn(0, 255) shl 16) or
                (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
        }
        out.setPixels(res, 0, w, 0, y, w, 1)
        val free = up; up = mid; mid = down; down = free
    }
    if (small !== src) small.recycle()
    return out
}

private fun luma(p: Int) = 0.299f * (p shr 16 and 255) + 0.587f * (p shr 8 and 255) + 0.114f * (p and 255)
