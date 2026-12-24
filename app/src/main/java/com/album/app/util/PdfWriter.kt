package com.album.app.util

import java.io.OutputStream
import java.util.Locale

/**
 * A small PDF writer for scanned pages: one JPEG per A4 page, written straight to [out], so a long document
 * does not have to be kept in memory. Call [addPage] for every page, then [finish] once.
 */
class PdfWriter(private val out: OutputStream) {
    private var written = 0L
    private val offsets = sortedMapOf<Int, Long>()
    private val pages = ArrayList<Int>()
    private var last = 2                                    // 1 = catalog, 2 = page list (written at the end)

    init { text("%PDF-1.4\n") }

    private fun bytes(b: ByteArray) { out.write(b); written += b.size }
    private fun text(s: String) = bytes(s.toByteArray(Charsets.US_ASCII))
    private fun open(id: Int) { offsets[id] = written; text("$id 0 obj\n") }
    private fun num(v: Float) = String.format(Locale.US, "%.2f", v)

    /** [jpeg] must be an RGB JPEG of [width] x [height] pixels. The page is A4, turned to match the picture. */
    fun addPage(jpeg: ByteArray, width: Int, height: Int) {
        val wide = width > height
        val pageW = if (wide) 842f else 595f
        val pageH = if (wide) 595f else 842f
        val k = minOf(pageW / width, pageH / height)
        val w = width * k
        val h = height * k

        val image = ++last
        open(image)
        text("<< /Type /XObject /Subtype /Image /Width $width /Height $height /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n")
        bytes(jpeg)
        text("\nendstream\nendobj\n")

        val draw = "q ${num(w)} 0 0 ${num(h)} ${num((pageW - w) / 2)} ${num((pageH - h) / 2)} cm /P Do Q"
        val content = ++last
        open(content)
        text("<< /Length ${draw.length} >>\nstream\n$draw\nendstream\nendobj\n")

        val page = ++last
        open(page)
        text("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${num(pageW)} ${num(pageH)}] /Resources << /XObject << /P $image 0 R >> >> /Contents $content 0 R >>\nendobj\n")
        pages.add(page)
    }

    fun finish() {
        open(1)
        text("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        open(2)
        text("<< /Type /Pages /Count ${pages.size} /Kids [${pages.joinToString(" ") { "$it 0 R" }}] >>\nendobj\n")
        val xref = written
        text("xref\n0 ${last + 1}\n0000000000 65535 f \n")
        for (offset in offsets.values) text(String.format(Locale.US, "%010d 00000 n \n", offset))
        text("trailer\n<< /Size ${last + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.flush()
    }
}
