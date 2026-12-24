package com.album.app.util

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Document scanning on plain ARGB pixel arrays: finding the sheet of paper, straightening it and cleaning it for printing.
 * A quad is 8 floats (x, y) x 4 in the order top-left, top-right, bottom-right, bottom-left, in pixels.
 * No Android classes here, so it can run and be tested anywhere.
 */
object DocumentScan {

    enum class Look { ORIGINAL, COLOR, GRAY, BLACK_WHITE }

    private fun lum(c: Int) = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8

    // ------------------------------------------------------------ edge detection

    /**
     * Looks for the sheet in a small picture (about 500px on the long side is plenty).
     * Returns null when nothing convincing is found; the user then places the corners by hand.
     */
    fun detect(px: IntArray, w: Int, h: Int): FloatArray? {
        if (w < 32 || h < 32) return null
        val gray = IntArray(w * h) { lum(px[it]) }
        val white = IntArray(w * h) { val c = px[it]; minOf((c shr 16) and 255, (c shr 8) and 255, c and 255) }
        val g = blur(gray, w, h, 1)
        val grad = gradient(g, w, h)
        val edgeLevel = maxOf(24, percentile(grad, 0.88f))

        val masks = ArrayList<BooleanArray>()
        for (src in listOf(g, blur(white, w, h, 1))) {
            val t = otsu(src)
            masks.add(BooleanArray(w * h) { src[it] > t })
        }
        // areas enclosed by edges: finds paper on a background that is almost as bright
        for (level in intArrayOf(edgeLevel, maxOf(16, edgeLevel / 2))) masks.add(BooleanArray(w * h) { grad[it] < level })

        var best: FloatArray? = null
        var bestScore = 0f
        for (mask in masks) {
            val opened = dilate(erode(mask, w, h, 2), w, h, 2)
            for (part in largestParts(opened, w, h, 2)) {
                val hull = simplify(convexHull(part.outline), 36)
                val quad = biggestQuad(hull) ?: continue
                val quadArea = area(quad)
                val share = quadArea / (w * h)
                if (share < 0.12f || share > 0.97f) continue
                val ratio = part.size / quadArea
                val fill = if (ratio > 1f) 1f / ratio else ratio          // 1 = the area is exactly a quad
                if (fill < 0.7f) continue
                val support = edgeSupport(grad, w, h, quad, edgeLevel / 2)
                val score = fill * fill * sqrt(share) * (0.15f + support)
                if (score > bestScore) { bestScore = score; best = quad }
            }
        }
        return best?.let { order(it) }
    }

    private fun blur(src: IntArray, w: Int, h: Int, r: Int): IntArray {
        val tmp = IntArray(w * h)
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (k in -r..r) s += src[y * w + (x + k).coerceIn(0, w - 1)]
            tmp[y * w + x] = s / (2 * r + 1)
        }
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (k in -r..r) s += tmp[(y + k).coerceIn(0, h - 1) * w + x]
            out[y * w + x] = s / (2 * r + 1)
        }
        return out
    }

    private fun gradient(g: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = g[i - w + 1] + 2 * g[i + 1] + g[i + w + 1] - g[i - w - 1] - 2 * g[i - 1] - g[i + w - 1]
            val gy = g[i + w - 1] + 2 * g[i + w] + g[i + w + 1] - g[i - w - 1] - 2 * g[i - w] - g[i - w + 1]
            out[i] = (abs(gx) + abs(gy)) / 4
        }
        return out
    }

    private fun histogram(v: IntArray): IntArray {
        val hist = IntArray(512)
        for (x in v) hist[x.coerceIn(0, 511)]++
        return hist
    }

    private fun percentile(v: IntArray, p: Float): Int {
        val hist = histogram(v)
        var left = (v.size * p).toInt()
        for (i in hist.indices) { left -= hist[i]; if (left <= 0) return i }
        return 511
    }

    private fun otsu(v: IntArray): Int {
        val hist = histogram(v)
        var total = 0.0
        for (i in hist.indices) total += i.toDouble() * hist[i]
        var n = 0
        var sum = 0.0
        var best = 127
        var bestVar = 0.0
        for (i in hist.indices) {
            n += hist[i]
            sum += i.toDouble() * hist[i]
            if (n == 0 || n == v.size) continue
            val d = sum / n - (total - sum) / (v.size - n)
            val between = d * d * n * (v.size - n)
            if (between > bestVar) { bestVar = between; best = i }
        }
        return best
    }

    private fun erode(m: BooleanArray, w: Int, h: Int, r: Int) = morph(m, w, h, r, false)
    private fun dilate(m: BooleanArray, w: Int, h: Int, r: Int) = morph(m, w, h, r, true)

    private fun morph(m: BooleanArray, w: Int, h: Int, r: Int, grow: Boolean): BooleanArray {
        val tmp = BooleanArray(w * h)
        val out = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = !grow
            for (k in -r..r) if (m[y * w + (x + k).coerceIn(0, w - 1)] == grow) { v = grow; break }
            tmp[y * w + x] = v
        }
        for (y in 0 until h) for (x in 0 until w) {
            var v = !grow
            for (k in -r..r) if (tmp[(y + k).coerceIn(0, h - 1) * w + x] == grow) { v = grow; break }
            out[y * w + x] = v
        }
        return out
    }

    /** [size] counts the holes too (text on the page), measured row by row between the outline points. */
    private class Part(val size: Float, val outline: List<Pair<Int, Int>>)

    private fun largestParts(m: BooleanArray, w: Int, h: Int, count: Int): List<Part> {
        val label = IntArray(w * h)
        val queue = IntArray(w * h)
        val found = ArrayList<Pair<Int, Int>>()          // label to pixel count
        var next = 0
        for (start in m.indices) {
            if (!m[start] || label[start] != 0) continue
            next++
            var head = 0
            var tail = 0
            queue[tail++] = start
            label[start] = next
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                fun visit(j: Int) { if (m[j] && label[j] == 0) { label[j] = next; queue[tail++] = j } }
                if (x > 0) visit(i - 1)
                if (x < w - 1) visit(i + 1)
                if (i >= w) visit(i - w)
                if (i < w * (h - 1)) visit(i + w)
            }
            if (tail > w * h / 10) found.add(next to tail)
        }
        return found.sortedByDescending { it.second }.take(count).map { (id, _) ->
            val outline = ArrayList<Pair<Int, Int>>()
            var covered = 0f
            for (y in 0 until h) {
                var first = -1
                var last = -1
                for (x in 0 until w) if (label[y * w + x] == id) { if (first < 0) first = x; last = x }
                if (first >= 0) {
                    outline.add(first to y)
                    outline.add(last to y)
                    covered += (last - first + 1).toFloat()
                }
            }
            Part(covered, outline)
        }
    }

    private fun convexHull(points: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val p = points.distinct().sortedWith(compareBy({ it.first }, { it.second }))
        if (p.size < 3) return p
        fun cross(o: Pair<Int, Int>, a: Pair<Int, Int>, b: Pair<Int, Int>) =
            (a.first - o.first).toLong() * (b.second - o.second) - (a.second - o.second).toLong() * (b.first - o.first)
        fun half(list: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>()
            for (q in list) {
                while (out.size >= 2 && cross(out[out.size - 2], out[out.size - 1], q) <= 0) out.removeAt(out.size - 1)
                out.add(q)
            }
            out.removeAt(out.size - 1)
            return out
        }
        return half(p) + half(p.asReversed())
    }

    private fun triangle(a: Pair<Int, Int>, b: Pair<Int, Int>, c: Pair<Int, Int>) =
        abs((b.first - a.first).toFloat() * (c.second - a.second) - (b.second - a.second).toFloat() * (c.first - a.first)) / 2f

    /** Drops the least important corners until [max] are left. */
    private fun simplify(hull: List<Pair<Int, Int>>, max: Int): List<Pair<Int, Int>> {
        val out = ArrayList(hull)
        while (out.size > max) {
            var drop = 0
            var small = Float.MAX_VALUE
            for (i in out.indices) {
                val a = triangle(out[(i + out.size - 1) % out.size], out[i], out[(i + 1) % out.size])
                if (a < small) { small = a; drop = i }
            }
            out.removeAt(drop)
        }
        return out
    }

    private fun biggestQuad(p: List<Pair<Int, Int>>): FloatArray? {
        val n = p.size
        if (n < 4) return null
        var best = 0f
        var pick = intArrayOf(0, 1, 2, 3)
        for (a in 0 until n) for (c in a + 2 until n) {
            var b = -1
            var bv = 0f
            for (i in a + 1 until c) { val v = triangle(p[a], p[i], p[c]); if (v > bv) { bv = v; b = i } }
            var d = -1
            var dv = 0f
            for (i in c + 1 until n + a) { val v = triangle(p[a], p[c], p[i % n]); if (v > dv) { dv = v; d = i % n } }
            if (b >= 0 && d >= 0 && bv + dv > best) { best = bv + dv; pick = intArrayOf(a, b, c, d) }
        }
        if (best <= 0f) return null
        return FloatArray(8) { val q = p[pick[it / 2]]; (if (it % 2 == 0) q.first else q.second).toFloat() }
    }

    fun area(q: FloatArray): Float {
        var s = 0f
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            s += q[2 * i] * q[2 * j + 1] - q[2 * j] * q[2 * i + 1]
        }
        return abs(s) / 2f
    }

    /** How much of the four sides lies on a real edge of the picture (0..1). The picture's own border does not count. */
    private fun edgeSupport(grad: IntArray, w: Int, h: Int, q: FloatArray, level: Int): Float {
        var hit = 0
        val samples = 60
        for (side in 0 until 4) {
            val x0 = q[2 * side]
            val y0 = q[2 * side + 1]
            val x1 = q[2 * ((side + 1) % 4)]
            val y1 = q[2 * ((side + 1) % 4) + 1]
            val len = hypot(x1 - x0, y1 - y0).coerceAtLeast(1f)
            val nx = -(y1 - y0) / len
            val ny = (x1 - x0) / len
            for (s in 0 until samples) {
                val t = (s + 0.5f) / samples
                for (k in -4..4) {
                    val x = (x0 + (x1 - x0) * t + nx * k).roundToInt()
                    val y = (y0 + (y1 - y0) * t + ny * k).roundToInt()
                    if (x in 1 until w - 1 && y in 1 until h - 1 && grad[y * w + x] >= level) { hit++; break }
                }
            }
        }
        return hit / (4f * samples)
    }

    /** Puts four corners in the order top-left, top-right, bottom-right, bottom-left (screen coordinates). */
    fun order(q: FloatArray): FloatArray {
        val cx = (q[0] + q[2] + q[4] + q[6]) / 4
        val cy = (q[1] + q[3] + q[5] + q[7]) / 4
        val pts = (0 until 4).map { q[2 * it] to q[2 * it + 1] }
            .sortedBy { kotlin.math.atan2(it.second - cy, it.first - cx) }      // clockwise on screen
        val start = pts.indices.minByOrNull { pts[it].first + pts[it].second }!!
        return FloatArray(8) { val p = pts[(start + it / 2) % 4]; if (it % 2 == 0) p.first else p.second }
    }

    // ------------------------------------------------------------ straightening

    /** Size of the straightened page for an ordered quad, never larger than [maxSide]. */
    fun pageSize(q: FloatArray, maxSide: Int): Pair<Int, Int> {
        fun side(a: Int, b: Int) = hypot(q[2 * a] - q[2 * b], q[2 * a + 1] - q[2 * b + 1])
        var w = maxOf(side(0, 1), side(3, 2))
        var h = maxOf(side(0, 3), side(1, 2))
        val k = minOf(1f, maxSide / maxOf(w, h, 1f))
        w *= k
        h *= k
        return w.roundToInt().coerceAtLeast(16) to h.roundToInt().coerceAtLeast(16)
    }

    /** Perspective correction: the ordered quad [q] of the source becomes a [dw] x [dh] rectangle. */
    fun warp(src: IntArray, sw: Int, sh: Int, q: FloatArray, dw: Int, dh: Int): IntArray {
        // homography from the unit square to the quad
        val x0 = q[0].toDouble(); val y0 = q[1].toDouble()
        val x1 = q[2].toDouble(); val y1 = q[3].toDouble()
        val x2 = q[4].toDouble(); val y2 = q[5].toDouble()
        val x3 = q[6].toDouble(); val y3 = q[7].toDouble()
        val dx1 = x1 - x2; val dx2 = x3 - x2; val dx3 = x0 - x1 + x2 - x3
        val dy1 = y1 - y2; val dy2 = y3 - y2; val dy3 = y0 - y1 + y2 - y3
        val den = dx1 * dy2 - dx2 * dy1
        val g = if (abs(den) < 1e-9) 0.0 else (dx3 * dy2 - dx2 * dy3) / den
        val k = if (abs(den) < 1e-9) 0.0 else (dx1 * dy3 - dx3 * dy1) / den
        val a = x1 - x0 + g * x1; val b = x3 - x0 + k * x3
        val d = y1 - y0 + g * y1; val e = y3 - y0 + k * y3
        val out = IntArray(dw * dh)
        for (j in 0 until dh) {
            val v = (j + 0.5) / dh
            for (i in 0 until dw) {
                val u = (i + 0.5) / dw
                val z = g * u + k * v + 1.0
                val x = ((a * u + b * v + x0) / z - 0.5).toFloat().coerceIn(0f, sw - 1f)
                val y = ((d * u + e * v + y0) / z - 0.5).toFloat().coerceIn(0f, sh - 1f)
                val ix = x.toInt().coerceAtMost(sw - 2).coerceAtLeast(0)
                val iy = y.toInt().coerceAtMost(sh - 2).coerceAtLeast(0)
                val fx = x - ix
                val fy = y - iy
                val p = iy * sw + ix
                val c00 = src[p]; val c10 = src[p + 1]; val c01 = src[p + sw]; val c11 = src[p + sw + 1]
                fun mix(shift: Int): Int {
                    val top = ((c00 shr shift) and 255) * (1 - fx) + ((c10 shr shift) and 255) * fx
                    val bottom = ((c01 shr shift) and 255) * (1 - fx) + ((c11 shr shift) and 255) * fx
                    return (top * (1 - fy) + bottom * fy + 0.5f).toInt()
                }
                out[j * dw + i] = (255 shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
        }
        return out
    }

    // ------------------------------------------------------------ cleaning up

    /** Removes shadows and yellow light and makes the paper white. Changes [px] in place. */
    fun enhance(px: IntArray, w: Int, h: Int, look: Look) {
        if (look == Look.ORIGINAL) return
        val cell = maxOf(8, maxOf(w, h) / 32)
        val gw = (w + cell - 1) / cell
        val gh = (h + cell - 1) / cell
        // the paper colour around each cell: a bright value of each channel, ignoring the ink
        val paper = Array(3) { FloatArray(gw * gh) }
        val hist = Array(3) { IntArray(256) }
        for (cy in 0 until gh) for (cx in 0 until gw) {
            hist.forEach { it.fill(0) }
            var n = 0
            for (y in cy * cell until minOf(h, (cy + 1) * cell)) for (x in cx * cell until minOf(w, (cx + 1) * cell)) {
                val c = px[y * w + x]
                hist[0][(c shr 16) and 255]++
                hist[1][(c shr 8) and 255]++
                hist[2][c and 255]++
                n++
            }
            for (ch in 0 until 3) {
                var left = n / 8
                var v = 255
                while (v > 0 && left >= hist[ch][v]) { left -= hist[ch][v]; v-- }
                paper[ch][cy * gw + cx] = v.toFloat()
            }
        }
        // spread over big letters and pictures (brightest neighbour), then soften
        val light = paper.map { smooth(smooth(spread(it, gw, gh), gw, gh), gw, gh) }

        for (y in 0 until h) {
            val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, gh - 1f)
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, gh - 1)
            val ty = fy - y0
            for (x in 0 until w) {
                val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, gw - 1f)
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, gw - 1)
                val tx = fx - x0
                val c = px[y * w + x]
                fun level(ch: Int, shift: Int): Int {
                    val g = light[ch]
                    val bg = (g[y0 * gw + x0] * (1 - tx) + g[y0 * gw + x1] * tx) * (1 - ty) +
                        (g[y1 * gw + x0] * (1 - tx) + g[y1 * gw + x1] * tx) * ty
                    val flat = ((c shr shift) and 255) / maxOf(bg, 40f)
                    // 0.30 and below is solid ink, 0.90 and above is clean paper
                    return (((flat - 0.30f) / 0.60f).coerceIn(0f, 1f) * 255f).toInt()
                }
                val r = level(0, 16)
                val g = level(1, 8)
                val b = level(2, 0)
                px[y * w + x] = if (look == Look.COLOR) {
                    (255 shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    val l = (r * 77 + g * 150 + b * 29) shr 8
                    (255 shl 24) or (l shl 16) or (l shl 8) or l
                }
            }
        }
        if (look == Look.BLACK_WHITE) blackWhite(px, w, h)
    }

    private fun spread(src: FloatArray, w: Int, h: Int) = FloatArray(w * h) { i ->
        var m = 0f
        for (dy in -1..1) for (dx in -1..1) m = maxOf(m, src[(i / w + dy).coerceIn(0, h - 1) * w + (i % w + dx).coerceIn(0, w - 1)])
        m
    }

    private fun smooth(src: FloatArray, w: Int, h: Int) = FloatArray(w * h) { i ->
        var s = 0f
        for (dy in -1..1) for (dx in -1..1) s += src[(i / w + dy).coerceIn(0, h - 1) * w + (i % w + dx).coerceIn(0, w - 1)]
        s / 9f
    }

    /** Ink is what is clearly darker than its surroundings; [px] is already flattened grey. */
    private fun blackWhite(px: IntArray, w: Int, h: Int) {
        val gray = ByteArray(w * h) { (px[it] and 255).toByte() }
        val r = maxOf(8, maxOf(w, h) / 60)
        val column = IntArray(w)                      // running sums of the window rows
        var top = 0
        var bottom = -1
        for (y in 0 until h) {
            while (bottom < minOf(h - 1, y + r)) { bottom++; for (x in 0 until w) column[x] += gray[bottom * w + x].toInt() and 255 }
            while (top < y - r) { for (x in 0 until w) column[x] -= gray[top * w + x].toInt() and 255; top++ }
            var sum = 0L
            var left = 0
            var right = -1
            for (x in 0 until w) {
                while (right < minOf(w - 1, x + r)) sum += column[++right]
                while (left < x - r) sum -= column[left++]
                val mean = sum.toFloat() / ((right - left + 1) * (bottom - top + 1))
                val limit = minOf(mean * 0.88f, 215f)
                val v = gray[y * w + x].toInt() and 255
                // a short ramp instead of a hard cut keeps letter edges smooth on paper; very dark stays black
                val out = if (v < 70) 0 else ((v - limit + 12f) / 24f * 255f).toInt().coerceIn(0, 255)
                px[y * w + x] = (255 shl 24) or (out shl 16) or (out shl 8) or out
            }
        }
    }
}
