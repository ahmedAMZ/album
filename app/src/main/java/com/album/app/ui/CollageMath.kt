package com.album.app.ui

// How one photo sits in its cell of the grid. Kept free of Android classes, it is plain arithmetic.

internal const val GRIP_LEFT = 1
internal const val GRIP_TOP = 2
internal const val GRIP_RIGHT = 4
internal const val GRIP_BOTTOM = 8

private const val MAX_CELL_ZOOM = 5f
private const val MIN_WINDOW = 0.2f

/**
 * [zoom] over the plain centre crop, ([cx], [cy]) the point of the photo (0..1) in the middle of the cell, and
 * [left]..[bottom] the part of the cell (0..1) still shown after the edges were trimmed.
 */
data class CellFrame(
    val zoom: Float = 1f,
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
)

/** The part of a bw x bh photo that fills a whole dw x dh cell. [scale] is cell units per photo pixel. */
internal class CellView(val x: Float, val y: Float, val w: Float, val h: Float, val scale: Float)

internal fun cellView(f: CellFrame, bw: Int, bh: Int, dw: Float, dh: Float): CellView {
    val k = maxOf(dw / bw, dh / bh) * f.zoom
    val w = dw / k
    val h = dh / k
    val x = (f.cx * bw - w / 2f).coerceIn(0f, maxOf(0f, bw - w))
    val y = (f.cy * bh - h / 2f).coerceIn(0f, maxOf(0f, bh - h))
    return CellView(x, y, w, h, k)
}

/**
 * Zooms by [factor] keeping what is under (px, py) (cell units, from the cell's top left) in place, then moves the photo
 * by (dx, dy). The photo can never leave a gap inside the cell.
 */
internal fun moveInCell(
    f: CellFrame, bw: Int, bh: Int, dw: Float, dh: Float,
    factor: Float, px: Float, py: Float, dx: Float, dy: Float,
): CellFrame {
    val old = cellView(f, bw, bh, dw, dh)
    val zoomed = f.copy(zoom = (f.zoom * factor).coerceIn(1f, MAX_CELL_ZOOM))
    val k = maxOf(dw / bw, dh / bh) * zoomed.zoom
    val w = dw / k
    val h = dh / k
    val x = (old.x + px / old.scale - (px + dx) / k).coerceIn(0f, maxOf(0f, bw - w))
    val y = (old.y + py / old.scale - (py + dy) / k).coerceIn(0f, maxOf(0f, bh - h))
    return zoomed.copy(cx = (x + w / 2f) / bw, cy = (y + h / 2f) / bh)
}

/** Moves the edges named by [grip] by (dx, dy), both as fractions of the cell. */
internal fun trimCell(f: CellFrame, grip: Int, dx: Float, dy: Float): CellFrame = f.copy(
    left = if (grip and GRIP_LEFT != 0) (f.left + dx).coerceIn(0f, f.right - MIN_WINDOW) else f.left,
    top = if (grip and GRIP_TOP != 0) (f.top + dy).coerceIn(0f, f.bottom - MIN_WINDOW) else f.top,
    right = if (grip and GRIP_RIGHT != 0) (f.right + dx).coerceIn(f.left + MIN_WINDOW, 1f) else f.right,
    bottom = if (grip and GRIP_BOTTOM != 0) (f.bottom + dy).coerceIn(f.top + MIN_WINDOW, 1f) else f.bottom,
)
