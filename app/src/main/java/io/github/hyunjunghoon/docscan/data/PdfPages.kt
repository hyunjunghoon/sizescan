package io.github.hyunjunghoon.docscan.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import io.github.hyunjunghoon.docscan.core.pdf.LookCheck
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/** Turns the pages of an existing PDF into page images, so it can be refitted to a size limit like a scan. */
object PdfPages {
    /** Pages beyond this are left out: upload limits are small, and 100 pages already take a while to fit. */
    const val MAX_PAGES = 100

    /** 200 dpi keeps small print readable after compression; the long side is capped like any other page. */
    private const val DPI = 200f
    private const val MAX_LONG_SIDE = 2480

    class PasswordProtected : IOException()

    /** Bitmap size for a page of [widthPt] x [heightPt] points (1/72 inch). */
    fun renderSize(widthPt: Int, heightPt: Int): Pair<Int, Int> {
        var scale = DPI / 72f
        val long = max(widthPt, heightPt) * scale
        if (long > MAX_LONG_SIDE) scale *= MAX_LONG_SIDE / long
        return max(1, (widthPt * scale).roundToInt()) to max(1, (heightPt * scale).roundToInt())
    }

    /** File name of the PDF without ".pdf", for naming the new document. */
    fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.removeSuffix(".pdf")?.removeSuffix(".PDF")?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Renders up to [MAX_PAGES] pages of [pdf] to JPEG files named by [fileFor] (called with 0, 1, 2…).
     * Returns the total page count of the PDF. Throws [PasswordProtected] for encrypted PDFs.
     */
    fun render(pdf: File, fileFor: (Int) -> File): Int = open(pdf).use { r ->
        for (i in 0 until minOf(r.pageCount, MAX_PAGES)) {
            r.openPage(i).use { page ->
                val (w, h) = renderSize(page.width, page.height)
                val bmp = draw(page, w, h)
                try {
                    fileFor(i).outputStream().buffered().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                } finally {
                    bmp.recycle()
                }
            }
        }
        r.pageCount
    }

    /** True when both files have the same pages and a few of them, compared at a small size, look alike. */
    fun lookSame(a: File, b: File): Boolean = open(a).use { before ->
        open(b).use { after ->
            val n = before.pageCount
            n == after.pageCount && listOf(0, n / 4, n / 2, n * 3 / 4, n - 1).distinct().all { i ->
                val x = small(before, i)
                val y = small(after, i)
                x.width == y.width && x.height == y.height && LookCheck.same(x.pixels, y.pixels, x.width, x.height)
            }
        }
    }

    private class Small(val pixels: IntArray, val width: Int, val height: Int)

    private fun small(r: PdfRenderer, index: Int): Small = r.openPage(index).use { page ->
        val scale = LookCheck.SIDE.toFloat() / max(1, max(page.width, page.height))
        val w = max(1, (page.width * scale).roundToInt())
        val h = max(1, (page.height * scale).roundToInt())
        val bmp = draw(page, w, h)
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        bmp.recycle()
        Small(pixels, w, h)
    }

    private fun draw(page: PdfRenderer.Page, width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // PDF pages are transparent where nothing is drawn; paper is white.
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bmp
    }

    private fun open(pdf: File): PdfRenderer {
        val pfd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
        return try {
            PdfRenderer(pfd)
        } catch (e: SecurityException) {
            pfd.close()
            throw PasswordProtected()
        } catch (e: Throwable) {
            pfd.close()
            throw e
        }
    }
}
