package io.github.hyunjunghoon.docscan.data

import android.content.Context
import android.util.Log
import io.github.hyunjunghoon.docscan.core.JpegPadding
import io.github.hyunjunghoon.docscan.core.JpegPdfWriter
import io.github.hyunjunghoon.docscan.core.Ladder
import io.github.hyunjunghoon.docscan.core.SizeFitter
import io.github.hyunjunghoon.docscan.core.pdf.PdfShrinker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

enum class ExportFormat { PDF, JPG }

/** What became of an imported PDF. */
enum class PdfOutcome {
    /** It met the size already, so the file is the original. */
    UNCHANGED,

    /** Only pictures in it were made smaller; text is still text. */
    TEXT_KEPT,

    /** Its pictures were made smaller, and it had no text (a plain scan). */
    SMALLER,

    /** Every page was turned into a picture. */
    PICTURES,
}

data class ExportResult(
    val files: List<File>,
    val totalBytes: Long,
    /** Size limit in bytes (per file for JPG), or null for original quality. */
    val limitBytes: Long?,
    val reached: Boolean,
    val format: ExportFormat,
    /** Lower size bound in bytes (per file for JPG), or null when only a maximum was asked for. */
    val minBytes: Long? = null,
    /** Size of the files the document was made from, when known. */
    val beforeBytes: Long? = null,
    /** Only for PDFs made from a PDF whose pages were not edited. */
    val outcome: PdfOutcome? = null,
)

class Exporter(private val context: Context) {
    private val outDir get() = File(context.cacheDir, "exports")

    suspend fun export(
        doc: Doc,
        format: ExportFormat,
        limitKb: Int?,
        minKb: Int? = null,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExportResult = withContext(Dispatchers.Default) {
        require(doc.pages.isNotEmpty())
        outDir.deleteRecursively()
        outDir.mkdirs()
        val base = FileNames.safe(doc.name)
        // 1 KB = 1000 bytes, so the file also passes portals that count 1 KB as 1024 bytes.
        val limit = limitKb?.let { it * 1000L }
        // The minimum uses 1 KB = 1024 bytes for the same reason, so both ways of counting are met.
        val min = if (limit != null) minKb?.let { it * 1024L }?.takeIf { it < limit } else null
        when (format) {
            ExportFormat.PDF -> {
                val file = File(outDir, "$base.pdf")
                doc.source?.let { fromPdf(it, doc.pages.size, file, limit, min, onProgress) }?.let { return@withContext it }
                val outcome = if (doc.source != null) PdfOutcome.PICTURES else null
                val fitter = SizeFitter()
                if (limit == null) {
                    file.outputStream().buffered().use { out ->
                        JpegPdfWriter.write(doc.pages.size, { i -> onProgress(i, doc.pages.size); doc.pages[i].readBytes() }, out)
                    }
                    return@withContext ExportResult(listOf(file), file.length(), null, true, format, null, doc.originalBytes, outcome)
                }
                val overhead = JpegPdfWriter.overheadBytes(doc.pages.size)
                var budget = (limit - overhead).coerceAtLeast(1)
                val minBudget = ((min ?: 0) - overhead).coerceAtLeast(0)
                var reached = false
                for (attempt in 0 until 3) {
                    val results = fitter.fitMany(doc.pages.map { AndroidPageEncoder(it) }, budget, minBudget, onProgress)
                    val pages = results.map { it.bytes }.toMutableList()
                    file.outputStream().buffered().use { JpegPdfWriter.write(pages, it) }
                    if (min != null && file.length() < min) {
                        // The overhead estimate was too large: top up the last page by the difference.
                        pages[pages.lastIndex] = JpegPadding.pad(pages.last(), pages.last().size + min - file.length())
                        file.outputStream().buffered().use { JpegPdfWriter.write(pages, it) }
                    }
                    val over = file.length() - limit
                    val fitted = results.all { it.reached }
                    reached = fitted && over <= 0 && file.length() >= (min ?: 0)
                    if (reached || !fitted) break
                    // Safety net in case the overhead estimate was too small: retry with a tighter budget.
                    budget = (budget - over - 512).coerceAtLeast(1)
                }
                ExportResult(listOf(file), file.length(), limit, reached, format, min, doc.originalBytes, outcome)
            }
            ExportFormat.JPG -> {
                val fitter = SizeFitter(picture = Ladder.PHOTO)
                var reached = true
                val files = doc.pages.mapIndexed { i, page ->
                    onProgress(i, doc.pages.size)
                    val name = if (doc.pages.size == 1) "$base.jpg" else "${base}_${i + 1}.jpg"
                    val out = File(outDir, name)
                    if (limit == null) {
                        page.copyTo(out, overwrite = true)
                    } else {
                        val enc = AndroidPageEncoder(page)
                        val r = try { fitter.fitSingle(enc, limit, min ?: 0) } finally { enc.release() }
                        if (!r.reached) reached = false
                        out.writeBytes(r.bytes)
                    }
                    out
                }
                onProgress(doc.pages.size, doc.pages.size)
                ExportResult(files, files.sumOf { it.length() }, limit, reached, format, min, doc.originalBytes)
            }
        }
    }

    /**
     * Fits the PDF a document was made from without drawing its pages, so its text stays text.
     * Returns null when that can't meet the size; the pages are then exported as pictures.
     */
    private fun fromPdf(
        source: File,
        pages: Int,
        out: File,
        limit: Long?,
        min: Long?,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExportResult? {
        val size = source.length()
        val floor = min ?: 0L
        if (limit == null || size in floor..limit) {
            source.copyTo(out, overwrite = true)
            return ExportResult(listOf(out), size, limit, true, ExportFormat.PDF, min, size, PdfOutcome.UNCHANGED)
        }
        onProgress(0, pages)
        val outcome = try {
            RandomAccessFile(source, "r").use { f ->
                val map = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, size)
                val result = PdfShrinker(PdfPictures).shrink(map, limit, floor) { done, total ->
                    // Counted in pictures; shown as pages like everywhere else.
                    onProgress(if (total == 0) 0 else done * pages / total, pages)
                }
                if (result == null) Log.i(TAG, "PDF can't get from $size to $limit bytes with its text")
                result?.let { r ->
                    out.outputStream().buffered().use(r::writeTo)
                    if (r.hasText) PdfOutcome.TEXT_KEPT else PdfOutcome.SMALLER
                }
            }?.takeIf {
                (out.length() in floor..limit && PdfPages.lookSame(source, out)).also { ok ->
                    if (!ok) Log.w(TAG, "PDF looks different after shrinking; pages are drawn instead")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "PDF text not kept", e)
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "PDF text not kept: out of memory")
            null
        }
        if (outcome == null) {
            out.delete()
            return null
        }
        return ExportResult(listOf(out), out.length(), limit, true, ExportFormat.PDF, min, size, outcome)
    }

    private companion object {
        const val TAG = "SizeScan"
    }
}

object FileNames {
    private val illegal = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    fun safe(name: String): String =
        name.replace(illegal, "_").trim().trim('.').take(80).ifBlank { "scan" }
}
