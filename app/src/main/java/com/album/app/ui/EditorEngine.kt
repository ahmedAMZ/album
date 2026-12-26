package com.album.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.album.app.util.ExifUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import android.graphics.Canvas as AndroidCanvas
import android.graphics.ColorMatrix as AndroidColorMatrix
import android.graphics.Matrix as AndroidMatrix
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath

/** A freehand stroke. Coordinates are 0..1 of the image; [width] is a fraction of the image width. */
data class EditStroke(val color: Int, val width: Float, val pts: List<Offset>, val mosaic: Boolean = false)

/** A text label. [x]/[y] is its centre (0..1 of the image); [size] is the text height as a fraction of the image width. */
data class EditText(val id: Long, val text: String, val x: Float, val y: Float, val size: Float, val color: Int, val sticker: Boolean = false)

enum class FilterPreset { NONE, MONO, SEPIA, VIVID, COOL, WARM, FADE }

data class Adjustments(val brightness: Float = 0f, val contrast: Float = 1f, val saturation: Float = 1f,
    val exposure: Float = 0f, val warmth: Float = 0f, val tint: Float = 0f, val fade: Float = 0f,
    val skin: Float = 0f, val hdr: Float = 0f, val shadows: Float = 0f, val highlights: Float = 0f,
    val sharpness: Float = 0f, val vignette: Float = 0f,
) {
    val isDefault get() = this == Adjustments()
}

// ---------------------------------------------------------------- colour

private fun contrastM(c: Float) = AndroidColorMatrix(
    floatArrayOf(
        c, 0f, 0f, 0f, (1 - c) * 128f,
        0f, c, 0f, 0f, (1 - c) * 128f,
        0f, 0f, c, 0f, (1 - c) * 128f,
        0f, 0f, 0f, 1f, 0f,
    ),
)

private fun translateM(t: Float) = AndroidColorMatrix(
    floatArrayOf(
        1f, 0f, 0f, 0f, t,
        0f, 1f, 0f, 0f, t,
        0f, 0f, 1f, 0f, t,
        0f, 0f, 0f, 1f, 0f,
    ),
)

fun colorMatrixFor(p: FilterPreset, a: Adjustments): FloatArray {
    val cm = AndroidColorMatrix()
    when (p) {
        FilterPreset.NONE -> {}
        FilterPreset.MONO -> cm.setSaturation(0f)
        FilterPreset.SEPIA -> cm.set(
            floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        FilterPreset.VIVID -> { cm.setSaturation(1.5f); cm.postConcat(contrastM(1.1f)) }
        FilterPreset.COOL -> cm.setScale(0.92f, 1f, 1.1f, 1f)
        FilterPreset.WARM -> cm.setScale(1.1f, 1f, 0.9f, 1f)
        FilterPreset.FADE -> { cm.postConcat(contrastM(0.85f)); cm.postConcat(translateM(18f)) }
    }
    val light = Math.pow(2.0, a.exposure.toDouble()).toFloat()
    cm.postConcat(AndroidColorMatrix().apply {
        setScale(light * (1 + 0.18f * a.warmth + 0.06f * a.tint), light * (1 - 0.12f * a.tint), light * (1 - 0.18f * a.warmth + 0.06f * a.tint), 1f)
    })
    cm.postConcat(AndroidColorMatrix().apply { setSaturation(a.saturation) })
    cm.postConcat(contrastM(a.contrast))
    cm.postConcat(translateM(a.brightness * 255f))
    cm.postConcat(contrastM(1 - 0.25f * a.fade))
    cm.postConcat(translateM(30f * a.fade))
    return cm.array.copyOf()
}

// ---------------------------------------------------------------- annotations

private fun textPaint(t: EditText, w: Float) = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
    textAlign = AndroidPaint.Align.CENTER
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    color = t.color
    textSize = t.size * w
}

/** Touch test with some slack (RectF.inset needs API 34, so do it by hand). */
fun RectF.hits(x: Float, y: Float, pad: Float): Boolean = x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad

/** Bounding box of a text label in a w x h surface. */
fun textRect(t: EditText, w: Float, h: Float): RectF {
    val p = textPaint(t, w)
    val lines = t.text.split('\n')
    val lh = p.fontSpacing
    val total = lh * lines.size
    val maxW = lines.maxOf { p.measureText(it) }
    val top = t.y * h - total / 2
    return RectF(t.x * w - maxW / 2, top, t.x * w + maxW / 2, top + total)
}

/**
 * Rubs out around ([cx], [cy]) (pixels of a w x h surface) with a round eraser of [radius] pixels:
 * strokes are cut where the eraser passes (the rest of the stroke stays), text labels the eraser touches are removed.
 * Returns the very same lists when nothing was touched.
 */
fun eraseAt(
    strokes: List<EditStroke>, texts: List<EditText>, cx: Float, cy: Float, radius: Float, w: Float, h: Float,
): Pair<List<EditStroke>, List<EditText>> {
    var changed = false
    val outS = ArrayList<EditStroke>(strokes.size + 2)
    for (s in strokes) {
        val reach = radius + s.width * w / 2f
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in s.pts) {
            if (p.x < minX) minX = p.x; if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y; if (p.y > maxY) maxY = p.y
        }
        if (s.pts.isEmpty() || cx < minX * w - reach || cx > maxX * w + reach || cy < minY * h - reach || cy > maxY * h + reach) {
            outS += s; continue
        }
        // a quickly drawn stroke has far apart points: add points in between so it can be cut exactly where the eraser is
        val step = (radius * 0.5f).coerceAtLeast(1f)
        val dense = ArrayList<Offset>(s.pts.size * 2)
        for (i in s.pts.indices) {
            val p = s.pts[i]
            if (i > 0) {
                val q = s.pts[i - 1]
                val n = (kotlin.math.hypot((p.x - q.x) * w, (p.y - q.y) * h) / step).toInt()
                for (k in 1..n) {
                    val t = k / (n + 1f)
                    dense += Offset(q.x + (p.x - q.x) * t, q.y + (p.y - q.y) * t)
                }
            }
            dense += p
        }
        val runs = ArrayList<List<Offset>>()
        var cur = ArrayList<Offset>()
        var hit = false
        for (p in dense) {
            val dx = p.x * w - cx
            val dy = p.y * h - cy
            if (dx * dx + dy * dy <= reach * reach) {
                hit = true
                if (cur.isNotEmpty()) { runs += cur; cur = ArrayList() }
            } else cur += p
        }
        if (cur.isNotEmpty()) runs += cur
        if (!hit) { outS += s; continue }
        changed = true
        for (r in runs) if (r.size >= 2) outS += s.copy(pts = r)       // single leftover points would only be specks
    }
    val outT = texts.filterNot { t ->
        val r = textRect(t, w, h)
        val nx = cx.coerceIn(r.left, r.right)
        val ny = cy.coerceIn(r.top, r.bottom)
        kotlin.math.hypot(cx - nx, cy - ny) <= radius
    }
    if (outT.size != texts.size) changed = true
    return if (changed) outS to outT else strokes to texts
}

/** Draws strokes and texts onto [c], scaled to a w x h surface. Used for both the live preview and the export. */
fun drawAnnotations(
    c: AndroidCanvas, w: Float, h: Float, strokes: List<EditStroke>, texts: List<EditText>, selectedId: Long? = null,
    pixels: Bitmap? = null, matrix: FloatArray? = null,
) {
    // a mosaic stroke is painted with the photo itself in big square blocks, with the same filter as the photo
    val blocks = pixels?.let { small ->
        BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(AndroidMatrix().apply { setScale(w / small.width, h / small.height) })
        }
    }
    val blockFilter = matrix?.let { ColorMatrixColorFilter(AndroidColorMatrix(it)) }
    val sp = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    for (s in strokes) {
        if (s.pts.isEmpty()) continue
        sp.color = if (s.mosaic) 0xFF000000.toInt() else s.color
        sp.shader = if (s.mosaic) blocks else null
        sp.colorFilter = if (s.mosaic) blockFilter else null
        sp.isFilterBitmap = false                           // keeps the blocks sharp
        sp.strokeWidth = s.width * w
        if (s.pts.size == 1) {
            sp.style = AndroidPaint.Style.FILL
            c.drawCircle(s.pts[0].x * w, s.pts[0].y * h, s.width * w / 2f, sp)
        } else {
            sp.style = AndroidPaint.Style.STROKE
            val path = AndroidPath()
            path.moveTo(s.pts[0].x * w, s.pts[0].y * h)
            for (i in 1 until s.pts.size) path.lineTo(s.pts[i].x * w, s.pts[i].y * h)
            c.drawPath(path, sp)
        }
    }
    for (t in texts) {
        val p = textPaint(t, w)
        val lines = t.text.split('\n')
        val lh = p.fontSpacing
        val top = t.y * h - lh * lines.size / 2
        p.setShadowLayer(t.size * w * 0.05f, 0f, 0f, 0xAA000000.toInt())
        lines.forEachIndexed { i, line -> c.drawText(line, t.x * w, top + lh * i - p.ascent(), p) }
        if (t.id == selectedId) {
            val r = textRect(t, w, h)
            val pad = t.size * w * 0.2f
            val op = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                style = AndroidPaint.Style.STROKE
                color = 0xFFFFFFFF.toInt()
                strokeWidth = maxOf(2f, w * 0.004f)
                pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
            }
            c.drawRect(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad, op)
        }
    }
}

/** Final picture: filter/adjustments applied to the photo, annotations drawn on top at full resolution. */
fun renderEdit(base: Bitmap, matrix: FloatArray, strokes: List<EditStroke>, texts: List<EditText>): Bitmap {
    val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(out)
    val p = AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(AndroidColorMatrix(matrix)) }
    c.drawBitmap(base, 0f, 0f, p)
    val pixels = if (strokes.any { it.mosaic }) pixelate(base) else null
    drawAnnotations(c, base.width.toFloat(), base.height.toFloat(), strokes, texts, pixels = pixels, matrix = matrix)
    return out
}

/** [src] shrunk to about 48 blocks on its long side. Halving step by step averages every pixel into its block. */
fun pixelate(src: Bitmap, blocks: Int = 48): Bitmap {
    val k = minOf(1f, blocks.toFloat() / maxOf(src.width, src.height))
    val w = (src.width * k).roundToInt().coerceAtLeast(1)
    val h = (src.height * k).roundToInt().coerceAtLeast(1)
    var cur = src
    while (cur.width / 2 > w && cur.height / 2 > h) {
        val next = Bitmap.createScaledBitmap(cur, cur.width / 2, cur.height / 2, true)
        if (cur !== src) cur.recycle()
        cur = next
    }
    val out = Bitmap.createScaledBitmap(cur, w, h, true)
    if (cur !== src && cur !== out) cur.recycle()
    return out
}

// ---------------------------------------------------------------- geometry

fun fitRect(cw: Float, ch: Float, bw: Int, bh: Int): Rect {
    val s = minOf(cw / bw, ch / bh)
    val w = bw * s
    val h = bh * s
    val l = (cw - w) / 2f
    val t = (ch - h) / 2f
    return Rect(l, t, l + w, t + h)
}

/** Normalised (l, t, r, b) of the biggest centred crop with the given width/height ratio. */
fun cropFor(bw: Int, bh: Int, ratio: Float): FloatArray {
    val cur = bw.toFloat() / bh
    val cw: Float
    val ch: Float
    if (cur > ratio) { cw = bh * ratio; ch = bh.toFloat() } else { cw = bw.toFloat(); ch = bw / ratio }
    val l = (1f - cw / bw) / 2f
    val t = (1f - ch / bh) / 2f
    return floatArrayOf(l, t, 1f - l, 1f - t)
}

// ---------------------------------------------------------------- free crop box

private const val LEFT = 1
private const val TOP = 2
private const val RIGHT = 4
private const val BOTTOM = 8

/**
 * What a finger at ([x], [y]) takes hold of, for a box (l, t, r, b as fractions) on a picture of [w] x [h] pixels:
 * a corner, a side, the whole box (inside it) or nothing (0).
 */
fun cropGrip(box: FloatArray, x: Float, y: Float, w: Float, h: Float, reach: Float): Int {
    val l = box[0] * w
    val t = box[1] * h
    val r = box[2] * w
    val b = box[3] * h
    if (x < l - reach || x > r + reach || y < t - reach || y > b + reach) return 0
    var grip = 0
    // the nearer of two opposite sides, so a small box can still be resized both ways
    val dl = kotlin.math.abs(x - l)
    val dr = kotlin.math.abs(x - r)
    val dt = kotlin.math.abs(y - t)
    val db = kotlin.math.abs(y - b)
    if (minOf(dl, dr) <= minOf(reach, (r - l) / 3f)) grip = grip or (if (dl < dr) LEFT else RIGHT)
    if (minOf(dt, db) <= minOf(reach, (b - t) / 3f)) grip = grip or (if (dt < db) TOP else BOTTOM)
    return if (grip != 0) grip else LEFT or TOP or RIGHT or BOTTOM
}

/** The box after moving what [grip] holds by ([dx], [dy]); it stays on the picture and never below the minimum size. */
fun dragCrop(box: FloatArray, grip: Int, dx: Float, dy: Float, minW: Float, minH: Float): FloatArray {
    var l = box[0]
    var t = box[1]
    var r = box[2]
    var b = box[3]
    if (grip == (LEFT or TOP or RIGHT or BOTTOM)) {
        val mx = dx.coerceIn(-l, 1f - r)
        val my = dy.coerceIn(-t, 1f - b)
        return floatArrayOf(l + mx, t + my, r + mx, b + my)
    }
    if (grip and LEFT != 0) l = (l + dx).coerceIn(0f, maxOf(0f, r - minW))
    if (grip and RIGHT != 0) r = (r + dx).coerceIn(minOf(1f, l + minW), 1f)
    if (grip and TOP != 0) t = (t + dy).coerceIn(0f, maxOf(0f, b - minH))
    if (grip and BOTTOM != 0) b = (b + dy).coerceIn(minOf(1f, t + minH), 1f)
    return floatArrayOf(l, t, r, b)
}

class Annotated(val strokes: List<EditStroke>, val texts: List<EditText>)

fun rotateBitmap(src: Bitmap, clockwise: Boolean): Bitmap =
    Bitmap.createBitmap(src, 0, 0, src.width, src.height, AndroidMatrix().apply { postRotate(if (clockwise) 90f else -90f) }, true)

fun flipBitmap(src: Bitmap): Bitmap =
    Bitmap.createBitmap(src, 0, 0, src.width, src.height, AndroidMatrix().apply { preScale(-1f, 1f) }, true)

fun cropBitmap(src: Bitmap, r: FloatArray): Bitmap {
    val x = (r[0] * src.width).roundToInt().coerceIn(0, src.width - 1)
    val y = (r[1] * src.height).roundToInt().coerceIn(0, src.height - 1)
    val w = ((r[2] - r[0]) * src.width).roundToInt().coerceIn(1, src.width - x)
    val h = ((r[3] - r[1]) * src.height).roundToInt().coerceIn(1, src.height - y)
    return Bitmap.createBitmap(src, x, y, w, h)
}

/** Keeps drawings in place after the photo is rotated 90 degrees. [oldW]/[oldH] are the size before rotating. */
fun Annotated.rotated(clockwise: Boolean, oldW: Int, oldH: Int): Annotated {
    val k = oldW.toFloat() / oldH   // new width = old height -> widths expressed relative to the new width
    fun m(o: Offset) = if (clockwise) Offset(1f - o.y, o.x) else Offset(o.y, 1f - o.x)
    return Annotated(
        strokes.map { it.copy(width = it.width * k, pts = it.pts.map(::m)) },
        texts.map { val p = m(Offset(it.x, it.y)); it.copy(x = p.x, y = p.y, size = it.size * k) },
    )
}

fun Annotated.flipped(): Annotated = Annotated(
    strokes.map { s -> s.copy(pts = s.pts.map { Offset(1f - it.x, it.y) }) },
    texts.map { it.copy(x = 1f - it.x) },
)

fun Annotated.cropped(r: FloatArray): Annotated {
    val w = r[2] - r[0]
    val h = r[3] - r[1]
    fun m(o: Offset) = Offset((o.x - r[0]) / w, (o.y - r[1]) / h)
    return Annotated(
        strokes.map { it.copy(width = it.width / w, pts = it.pts.map(::m)) },
        texts.map { val p = m(Offset(it.x, it.y)); it.copy(x = p.x, y = p.y, size = it.size / w) },
    )
}

suspend fun loadEditBitmap(ctx: Context, uri: Uri, maxSide: Int = 3072): Bitmap = withContext(Dispatchers.IO) {
    // BitmapFactory ignores EXIF, so rotation AND mirroring are applied explicitly (front-camera mirrored photos).
    ExifUtil.decodeDisplay(ctx, uri, maxSide) ?: throw IllegalStateException("decode failed")
}
