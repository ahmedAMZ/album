package com.album.app.ui

import kotlin.math.exp
import kotlin.random.Random

/*
 * Fills a hole with pieces copied from the rest of the picture (PatchMatch, coarse to fine), so that texture
 * and edges carry on into it instead of turning into a blur.
 */
private const val PATCH = 3                                   // patches are 7x7

private class Level(val w: Int, val h: Int, val px: IntArray, val hole: BooleanArray)

private fun half(a: Level): Level {
    val w = a.w / 2
    val h = a.h / 2
    val px = IntArray(w * h)
    val hole = BooleanArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        var r = 0; var g = 0; var b = 0; var n = 0
        for (dy in 0..1) for (dx in 0..1) {
            val i = (y * 2 + dy) * a.w + x * 2 + dx
            if (a.hole[i]) { hole[y * w + x] = true; continue }
            val p = a.px[i]
            r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255; n++
        }
        if (n > 0) px[y * w + x] = rgb(r / n, g / n, b / n)
    }
    return Level(w, h, px, hole)
}

private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b

/** A first guess: the hole is filled ring by ring with the average of its known neighbours. */
private fun peel(l: Level) {
    val todo = l.hole.copyOf()
    var left = todo.indices.filter { todo[it] }
    while (left.isNotEmpty()) {
        val done = ArrayList<Int>()
        for (i in left) {
            var r = 0; var g = 0; var b = 0; var n = 0
            val x = i % l.w
            val y = i / l.w
            for (yy in maxOf(0, y - 1)..minOf(l.h - 1, y + 1)) for (xx in maxOf(0, x - 1)..minOf(l.w - 1, x + 1)) {
                val j = yy * l.w + xx
                if (todo[j]) continue
                val p = l.px[j]
                r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255; n++
            }
            if (n > 0) { l.px[i] = rgb(r / n, g / n, b / n); done += i }
        }
        if (done.isEmpty()) return
        done.forEach { todo[it] = false }
        left = left.filter { todo[it] }
    }
}

/** Replaces the [hole] pixels of [px] (w x h) in place. False when there is nothing around to copy from. */
fun inpaint(px: IntArray, hole: BooleanArray, w: Int, h: Int, check: () -> Unit): Boolean {
    val levels = arrayListOf(Level(w, h, px, hole))
    while (minOf(levels.last().w, levels.last().h) >= 64) levels += half(levels.last())
    val rnd = Random(7)
    var previous: IntArray? = null                        // best source of every pixel on the coarser level
    var prevW = 0
    var prevH = 0
    var filled = false

    for (li in levels.indices.reversed()) {
        val l = levels[li]
        val lw = l.w
        val lh = l.h
        // how many hole pixels are around each pixel, to know which patches are clean
        val sum = IntArray((lw + 1) * (lh + 1))
        for (y in 0 until lh) for (x in 0 until lw) {
            sum[(y + 1) * (lw + 1) + x + 1] = (if (l.hole[y * lw + x]) 1 else 0) +
                sum[y * (lw + 1) + x + 1] + sum[(y + 1) * (lw + 1) + x] - sum[y * (lw + 1) + x]
        }
        fun holes(x: Int, y: Int): Int {
            val x0 = maxOf(0, x - PATCH); val x1 = minOf(lw, x + PATCH + 1)
            val y0 = maxOf(0, y - PATCH); val y1 = minOf(lh, y + PATCH + 1)
            return sum[y1 * (lw + 1) + x1] - sum[y0 * (lw + 1) + x1] - sum[y1 * (lw + 1) + x0] + sum[y0 * (lw + 1) + x0]
        }
        val valid = BooleanArray(lw * lh) {
            val x = it % lw
            val y = it / lw
            x >= PATCH && y >= PATCH && x < lw - PATCH && y < lh - PATCH && holes(x, y) == 0
        }
        val sources = valid.indices.filter { valid[it] }.toIntArray()
        if (sources.isEmpty()) continue
        val targets = l.hole.indices.filter { holes(it % lw, it / lw) > 0 }.toIntArray()

        fun cost(t: Int, s: Int, limit: Int): Int {
            val tx = t % lw
            val ty = t / lw
            var total = 0
            var n = 0
            for (dy in -PATCH..PATCH) {
                val y = ty + dy
                if (y < 0 || y >= lh) continue
                for (dx in -PATCH..PATCH) {
                    val x = tx + dx
                    if (x < 0 || x >= lw) continue
                    val a = l.px[y * lw + x]
                    val b = l.px[s + dy * lw + dx]
                    val r = (a shr 16 and 255) - (b shr 16 and 255)
                    val g = (a shr 8 and 255) - (b shr 8 and 255)
                    val c = (a and 255) - (b and 255)
                    total += r * r + g * g + c * c
                    n++
                }
                // already worse than the best one found
                if (total.toLong() > limit.toLong() * (2 * PATCH + 1) * (2 * PATCH + 1)) return Int.MAX_VALUE
            }
            return total / maxOf(1, n)
        }

        val best = IntArray(lw * lh) { -1 }
        val score = IntArray(lw * lh) { Int.MAX_VALUE }
        for (t in targets) {
            var s = sources[rnd.nextInt(sources.size)]
            val coarse = previous
            if (coarse != null) {
                val cx = minOf(prevW - 1, t % lw / 2)
                val cy = minOf(prevH - 1, t / lw / 2)
                val c = coarse[cy * prevW + cx]
                if (c >= 0) {
                    val guess = minOf(lh - 1, c / prevW * 2 + t / lw % 2) * lw + minOf(lw - 1, c % prevW * 2 + t % lw % 2)
                    if (valid[guess]) s = guess
                }
            }
            best[t] = s
        }

        // every hole pixel becomes the weighted average of what the patches over it suggest
        fun vote() {
            val out = IntArray(targets.size)
            for ((n, i) in targets.withIndex()) {
                if (!l.hole[i]) continue
                val x = i % lw
                val y = i / lw
                var r = 0f; var g = 0f; var b = 0f; var sumW = 0f
                for (dy in -PATCH..PATCH) for (dx in -PATCH..PATCH) {
                    val tx = x - dx
                    val ty = y - dy
                    if (tx < 0 || ty < 0 || tx >= lw || ty >= lh) continue
                    val t = ty * lw + tx
                    val s = best[t]
                    if (s < 0) continue
                    val p = l.px[s + dy * lw + dx]
                    val weight = exp(-minOf(score[t], 20000) / 600f) + 1e-6f
                    r += (p shr 16 and 255) * weight; g += (p shr 8 and 255) * weight; b += (p and 255) * weight
                    sumW += weight
                }
                out[n] = if (sumW > 0) rgb((r / sumW).toInt(), (g / sumW).toInt(), (b / sumW).toInt()) else l.px[i]
            }
            for ((n, i) in targets.withIndex()) if (l.hole[i]) l.px[i] = out[n]
        }

        if (previous == null) peel(l) else vote()
        filled = true
        repeat(if (li == 0) 3 else 6) { pass ->
            check()
            for (t in targets) score[t] = cost(t, best[t], Int.MAX_VALUE / 64)
            for (round in 0..1) {
                val step = if (round == 0) 1 else -1
                var n = if (step == 1) 0 else targets.lastIndex
                while (n in targets.indices) {
                    val t = targets[n]
                    n += step
                    fun tryOut(s: Int) {
                        if (s < 0 || s >= valid.size || !valid[s] || s == best[t]) return
                        val c = cost(t, s, score[t])
                        if (c < score[t]) { score[t] = c; best[t] = s }
                    }
                    // the neighbour's choice, shifted by one
                    val left = t - step
                    if (left >= 0 && left < best.size && best[left] >= 0) tryOut(best[left] + step)
                    val above = t - step * lw
                    if (above >= 0 && above < best.size && best[above] >= 0) tryOut(best[above] + step * lw)
                    // random tries, closer and closer to the best one
                    var radius = maxOf(lw, lh)
                    while (radius >= 1) {
                        val sx = (best[t] % lw + rnd.nextInt(-radius, radius + 1)).coerceIn(0, lw - 1)
                        val sy = (best[t] / lw + rnd.nextInt(-radius, radius + 1)).coerceIn(0, lh - 1)
                        tryOut(sy * lw + sx)
                        radius /= 2
                    }
                }
            }
            vote()
        }
        previous = best
        prevW = lw
        prevH = lh
    }
    return filled && previous != null
}
