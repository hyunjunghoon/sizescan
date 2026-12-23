package io.github.hyunjunghoon.docscan

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hyunjunghoon.docscan.data.Doc
import io.github.hyunjunghoon.docscan.data.DocRepository
import io.github.hyunjunghoon.docscan.data.ExportFormat
import io.github.hyunjunghoon.docscan.data.Exporter
import io.github.hyunjunghoon.docscan.data.PdfOutcome
import io.github.hyunjunghoon.docscan.data.PdfPages
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Real-device flow on an emulator (README rule 11, step 2): start the app, share a 22-page PDF into it,
 * and fit the result under common upload limits. Runs the same code as the store build with test ad IDs.
 */
@RunWith(AndroidJUnit4::class)
class DeviceFlowTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repo get() = DocRepository(ctx)

    private fun makePdf(name: String, pages: Int): Uri {
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "$name.pdf")
        val pdf = PdfDocument()
        val text = Paint().apply { textSize = 13f; color = Color.BLACK }
        val bar = Paint().apply { color = Color.rgb(26, 115, 232) }
        repeat(pages) { i ->
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
            page.canvas.drawRect(40f, 40f, 300f, 70f, bar)
            repeat(40) { l ->
                page.canvas.drawText("Page ${i + 1}, line ${l + 1}: candidate details, address and declaration text", 40f, 100f + l * 17, text)
            }
            pdf.finishPage(page)
        }
        file.outputStream().use { pdf.writeTo(it) }
        pdf.close()
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    }

    private fun <T : Any> waitFor(timeoutMs: Long, get: () -> T?): T {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            get()?.let { return it }
            Thread.sleep(250)
        }
        val docs = repo.list().joinToString { "${it.name}(${it.pages.size})" }
        throw AssertionError("Timed out after $timeoutMs ms; docs now: [$docs]")
    }

    @Test
    fun appStartsNormally() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            Thread.sleep(3000)
            assertEquals(Lifecycle.State.RESUMED, sc.state)
        }
    }

    @Test
    fun sharedPdfIsImportedAndFitsUnder200Kb() {
        val before = repo.list().map { it.id }.toSet()
        val uri = makePdf("Admission form", 22)
        val intent = Intent(Intent.ACTION_SEND)
            .setClass(ctx, MainActivity::class.java)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The share intent itself must parse on this Android version, and the file must be readable.
        assertEquals(listOf(uri), SharedFiles.uris(intent))
        assertEquals("application/pdf", ctx.contentResolver.getType(uri))
        ActivityScenario.launch<MainActivity>(intent).use { sc ->
            val doc = waitFor(90_000) { repo.list().firstOrNull { it.id !in before && it.pages.size == 22 } }
            assertEquals("Admission form", doc.name)

            val pdf = runBlocking { Exporter(ctx).export(doc, ExportFormat.PDF, 200, null) { _, _ -> } }
            assertTrue("PDF ${pdf.totalBytes} bytes", pdf.reached && pdf.totalBytes <= 200_000)

            // 50-200 KB window, as some portals require.
            val ranged = runBlocking { Exporter(ctx).export(doc, ExportFormat.PDF, 200, 50) { _, _ -> } }
            assertTrue("PDF ${ranged.totalBytes} bytes", ranged.reached && ranged.totalBytes in 51_200..200_000)

            // A single page as a signature-size JPG.
            val one = Doc(doc.id, "Signature", doc.createdAt, listOf(doc.pages.first()))
            val jpg = runBlocking { Exporter(ctx).export(one, ExportFormat.JPG, 20, 10) { _, _ -> } }
            assertTrue("JPG ${jpg.totalBytes} bytes", jpg.reached && jpg.totalBytes in 10_240..20_000)

            assertEquals(Lifecycle.State.RESUMED, sc.state)
            repo.delete(doc.id)
        }
    }

    /** Text lines plus a detailed colour picture on every page, like a form with photos. */
    private fun makePhotoPdf(name: String, pages: Int): Uri {
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "$name.pdf")
        val pdf = PdfDocument()
        val text = Paint().apply { textSize = 13f; color = Color.BLACK }
        val w = 1400
        val h = 900
        repeat(pages) { i ->
            val random = java.util.Random(i.toLong())
            val pixels = IntArray(w * h) { k ->
                val x = k % w
                val y = k / w
                val n = random.nextInt(40)
                Color.rgb((x * 200 / w + n) and 0xFF, (y * 200 / h + n) and 0xFF, (((x + y) * 160 / (w + h)) + 30 * i + n) and 0xFF)
            }
            val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
            repeat(20) { l -> page.canvas.drawText("Page ${i + 1}, line ${l + 1}: name, address and declaration", 40f, 60f + l * 17, text) }
            page.canvas.drawBitmap(bmp, null, Rect(40, 440, 555, 790), null)
            pdf.finishPage(page)
            bmp.recycle()
        }
        file.outputStream().use { pdf.writeTo(it) }
        pdf.close()
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    }

    private fun imported(uri: Uri, name: String): Doc {
        val id = repo.create(name)
        repo.addPdf(id, uri)
        return repo.get(id)!!
    }

    private fun export(doc: Doc, maxKb: Int?, minKb: Int? = null) =
        runBlocking { Exporter(ctx).export(doc, ExportFormat.PDF, maxKb, minKb) { _, _ -> } }

    /** 1.2.0: a PDF with photos gets smaller, but its text is not turned into a picture. */
    @Test
    fun pdfWithPhotosKeepsItsText() {
        val doc = imported(makePhotoPdf("Form with photos", 6), "Form with photos")
        val source = doc.source!!
        assertEquals(6, doc.pages.size)
        assertEquals(source.length(), doc.originalBytes)
        for (kb in listOf(100, 150, 200, 300, 500, 1000)) {
            val start = System.currentTimeMillis()
            val r = export(doc, kb)
            Log.i("SizeScan", "keep text: ${source.length()} -> ${r.totalBytes} (limit $kb KB, ${r.outcome}) in ${System.currentTimeMillis() - start} ms")
            assertTrue("PDF ${r.totalBytes} bytes", r.reached && r.totalBytes <= kb * 1000L)
            // Android writes whole fonts into its PDFs, which alone can take more than 100 KB.
            if (kb < 300) continue
            assertEquals("limit $kb KB", PdfOutcome.TEXT_KEPT, r.outcome)
            assertTrue("PDF ${r.totalBytes} bytes", r.reached && r.totalBytes in kb * 700L..kb * 1000L)
            assertEquals(source.length(), r.beforeBytes)
            assertTrue("fonts are still there", String(r.files[0].readBytes(), Charsets.ISO_8859_1).contains("/Font"))
            assertTrue(PdfPages.lookSame(source, r.files[0]))
        }
        // Without a limit, or under a limit it already meets, the file is the original.
        for (kb in listOf(null, 50_000)) {
            val r = export(doc, kb)
            assertEquals(PdfOutcome.UNCHANGED, r.outcome)
            assertTrue(r.files[0].readBytes().contentEquals(source.readBytes()))
        }
        // A minimum above the size of the source is met with the text kept.
        val min = (source.length() / 1000 + 200).toInt()
        val padded = export(doc, min * 2, min)
        assertTrue("PDF ${padded.totalBytes} bytes", padded.reached && padded.totalBytes in min * 1024L..min * 2000L)
        assertEquals(PdfOutcome.TEXT_KEPT, padded.outcome)
        repo.delete(doc.id)
    }

    /** Editing pages, or a size too small for text and photos, still works by drawing the pages. */
    @Test
    fun editedOrVerySmallPdfIsSavedAsPictures() {
        var doc = imported(makePhotoPdf("Edited form", 3), "Edited form")
        val tiny = export(doc, 12)
        Log.i("SizeScan", "tiny ${tiny.totalBytes} ${tiny.outcome} reached=${tiny.reached}")
        assertTrue("PDF ${tiny.totalBytes} bytes", tiny.reached && tiny.totalBytes <= 12_000)

        repo.rotatePage(doc.id, doc.pages[1])
        doc = repo.get(doc.id)!!
        assertEquals(null, doc.source)
        assertEquals(3, doc.pages.size)
        val r = export(doc, 200)
        assertEquals(null, r.outcome)
        assertTrue("PDF ${r.totalBytes} bytes", r.reached && r.totalBytes <= 200_000)
        repo.delete(doc.id)
    }

    @Test
    fun sharedImagesBecomeOneDocument() {
        val before = repo.list().map { it.id }.toSet()
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val uris = ArrayList<Uri>()
        repeat(3) { i ->
            val bmp = android.graphics.Bitmap.createBitmap(1200, 1600, android.graphics.Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.rgb(240 - i * 20, 240, 250))
            val f = File(dir, "photo$i.jpg")
            f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
            uris += FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setClass(ctx, MainActivity::class.java)
            .setType("image/jpeg")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(uris, SharedFiles.uris(intent))
        assertEquals("image/jpeg", ctx.contentResolver.getType(uris[0]))
        ActivityScenario.launch<MainActivity>(intent).use {
            val doc = waitFor(60_000) { repo.list().firstOrNull { it.id !in before && it.pages.size == 3 } }
            assertNotNull(doc)
            repo.delete(doc.id)
        }
    }
}
