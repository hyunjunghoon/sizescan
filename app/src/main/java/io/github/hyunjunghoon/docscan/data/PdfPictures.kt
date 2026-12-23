package io.github.hyunjunghoon.docscan.data

import android.graphics.Bitmap
import io.github.hyunjunghoon.docscan.core.PageEncoder
import io.github.hyunjunghoon.docscan.core.pdf.ImageCodec
import java.io.IOException
import kotlin.math.max

/** Decodes pictures found inside a PDF for [io.github.hyunjunghoon.docscan.core.pdf.PdfShrinker]. */
object PdfPictures : ImageCodec {
    /** Like pages: more than this is not visible at the sizes people ask for. */
    private const val MAX_LONG_SIDE = 2480

    private class Once(private var bitmap: Bitmap?) : BitmapEncoder() {
        override fun decode(): Bitmap = bitmap?.also { bitmap = null } ?: throw IOException("Picture already released")
    }

    override fun jpeg(data: ByteArray): PageEncoder? = Images.decodeSampled(data, MAX_LONG_SIDE)?.let(::Once)

    override fun pixels(width: Int, height: Int, row: (y: Int, out: IntArray) -> Unit): PageEncoder? {
        // Whole-number reduction while reading, so a huge picture never exists as a full bitmap.
        val n = (max(width, height) + MAX_LONG_SIDE - 1) / MAX_LONG_SIDE
        val w = width / n
        val h = height / n
        if (w < 1 || h < 1) return null
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val line = IntArray(width)
        if (n == 1) {
            for (y in 0 until height) { row(y, line); bitmap.setPixels(line, 0, width, 0, y, width, 1) }
            return Once(bitmap)
        }
        val sum = IntArray(3 * w)
        val out = IntArray(w)
        for (y in 0 until h) {
            sum.fill(0)
            for (k in 0 until n) {
                row(y * n + k, line)
                for (x in 0 until w * n) {
                    val p = line[x]
                    val at = 3 * (x / n)
                    sum[at] += p shr 16 and 0xFF
                    sum[at + 1] += p shr 8 and 0xFF
                    sum[at + 2] += p and 0xFF
                }
            }
            val area = n * n
            for (x in 0 until w) {
                out[x] = (0xFF shl 24) or (sum[3 * x] / area shl 16) or (sum[3 * x + 1] / area shl 8) or (sum[3 * x + 2] / area)
            }
            bitmap.setPixels(out, 0, w, 0, y, w, 1)
        }
        return Once(bitmap)
    }
}
