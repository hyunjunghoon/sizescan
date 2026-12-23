package io.github.hyunjunghoon.docscan.core.pdf

import io.github.hyunjunghoon.docscan.core.JpegInfoReader
import io.github.hyunjunghoon.docscan.core.PageEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Random

class PdfShrinkerTest {
    /** Enough of a JPEG for reading its size: start, frame header, filler, end. */
    private fun jpeg(w: Int, h: Int, bytes: Int, seed: Int = 0x55): ByteArray {
        val out = ByteArrayOutputStream()
        fun put(vararg v: Int) = v.forEach { out.write(it) }
        put(0xFF, 0xD8, 0xFF, 0xC0, 0, 17, 8, h shr 8, h and 0xFF, w shr 8, w and 0xFF, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1)
        while (out.size() < bytes - 2) out.write(seed + out.size() % 7)
        put(0xFF, 0xD9)
        return out.toByteArray()
    }

    /** Sizes grow with pixels and quality like those of real JPEGs. */
    private inner class Encoder(val w: Int, val h: Int) : PageEncoder {
        override val longSide get() = maxOf(w, h)
        override fun encode(scale: Float, quality: Int): ByteArray {
            val nw = maxOf(1, (w * scale).toInt())
            val nh = maxOf(1, (h * scale).toInt())
            return jpeg(nw, nh, maxOf(60, (nw.toLong() * nh * (0.02 + quality / 400.0)).toInt()), seed = 1)
        }
    }

    private val codec = object : ImageCodec {
        override fun jpeg(data: ByteArray) = JpegInfoReader.read(data).let { Encoder(it.width, it.height) }
        override fun pixels(width: Int, height: Int, row: (Int, IntArray) -> Unit): PageEncoder {
            row(height - 1, IntArray(width))
            return Encoder(width, height)
        }
    }

    private fun latin(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    /** A small PDF: one text line and one picture per page, written as [objects] in order. */
    private class Source(val bytes: ByteArray, val texts: List<String>)

    private fun pdf(pictures: List<ByteArray>, extraTrailer: String = "", badXref: Boolean = false, incremental: Boolean = false): Source {
        val out = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        fun obj(body: ByteArray) {
            offsets += out.size()
            out.write(latin("${offsets.size} 0 obj\n")); out.write(body); out.write(latin("\nendobj\n"))
        }
        fun stream(dict: String, data: ByteArray) = latin("<< $dict /Length ${data.size} >>\nstream\n") + data + latin("\nendstream")
        out.write(latin("%PDF-1.4\n%\u00E2\u00E3\n"))
        val n = pictures.size
        obj(latin("<< /Type /Catalog /Pages 2 0 R /Metadata 4 0 R >>"))
        obj(latin("<< /Type /Pages /Count $n /Kids [${(0 until n).joinToString(" ") { "${5 + 3 * it} 0 R" }}] >>"))
        obj(latin("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"))
        obj(stream("/Type /Metadata /Subtype /XML", latin("<x:xmpmeta/>".padEnd(3000))))
        val texts = pictures.indices.map { "BT /F1 12 Tf 50 700 Td (Page ${it + 1} \\(signed\\) text) Tj ET q 400 0 0 300 50 60 cm /Im0 Do Q" }
        pictures.forEachIndexed { i, jpeg ->
            val p = 5 + 3 * i
            obj(latin("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents ${p + 1} 0 R /Resources << /Font << /F1 3 0 R >> /XObject << /Im0 ${p + 2} 0 R >> >> >>"))
            obj(stream("", latin(texts[i])))
            val info = JpegInfoReader.read(jpeg)
            obj(stream("/Type /XObject /Subtype /Image /Width ${info.width} /Height ${info.height} /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode", jpeg))
        }
        fun xref(from: Int, count: Int, prev: Int?): Int {
            val at = out.size()
            out.write(latin("xref\n"))
            if (from == 1) out.write(latin("0 ${count + 1}\n0000000000 65535 f \n")) else out.write(latin("$from $count\n"))
            for (k in from until from + count) out.write(latin("%010d 00000 n \n".format(offsets[k - 1])))
            out.write(latin("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R $extraTrailer ${prev?.let { "/Prev $it" } ?: ""} >>\nstartxref\n${if (badXref) 7 else at}\n%%EOF\n"))
            return at
        }
        val first = xref(1, offsets.size, null)
        if (incremental) {
            // A newer version of the first page's text, like an edited file.
            val at = out.size()
            val text = latin("BT /F1 12 Tf 50 700 Td (Newer text) Tj ET")
            out.write(latin("6 0 obj\n")); out.write(stream("", text)); out.write(latin("\nendobj\n"))
            offsets[5] = at
            xref(6, 1, first)
            return Source(out.toByteArray(), listOf(String(text, Charsets.ISO_8859_1)) + texts.drop(1))
        }
        return Source(out.toByteArray(), texts)
    }

    private fun shrink(source: ByteArray, limit: Long, min: Long = 0) = PdfShrinker(codec).shrink(ByteBuffer.wrap(source), limit, min)

    private fun PdfShrinker.Result.bytes() = ByteArrayOutputStream().also { writeTo(it) }.toByteArray()

    /** Reads the output back: valid structure, same page texts. Returns the pictures' sizes in pixels. */
    private fun check(out: ByteArray, texts: List<String>): List<Pair<Int, Int>> {
        val r = PdfReader(ArraySrc(out))
        assertFalse("the cross-reference data must be right", r.rebuilt)
        val pages = (r.resolve(r.root["Pages"]) as PdfDict).let { (r.resolve(it["Kids"]) as PdfArr).items.map { k -> r.resolve(k) as PdfDict } }
        assertEquals(texts.size, pages.size)
        return pages.mapIndexed { i, page ->
            assertEquals(texts[i], String(r.decode(r.resolve(page["Contents"]) as PdfStream)!!, Charsets.ISO_8859_1))
            val objects = r.resolve((r.resolve(page["Resources"]) as PdfDict)["XObject"]) as PdfDict
            val picture = r.resolve(objects["Im0"]) as PdfStream
            val info = JpegInfoReader.read(r.raw(picture))
            assertEquals(info.width, (picture.dict["Width"] as PdfRaw).int)
            assertEquals(info.height, (picture.dict["Height"] as PdfRaw).int)
            info.width to info.height
        }
    }

    @Test
    fun picturesGetSmallerAndTextStays() {
        val src = pdf(List(3) { jpeg(1600, 1200, 300_000, it) })
        for (limit in listOf(50_000L, 100_000L, 200_000L, 500_000L)) {
            val r = shrink(src.bytes, limit)
            assertNotNull("limit=$limit", r)
            val out = r!!.bytes()
            assertEquals(r.size, out.size.toLong())
            assertTrue("limit=$limit size=${out.size}", out.size in (limit * 8 / 10).toInt()..limit.toInt())
            assertEquals(3, r.reencoded)
            assertTrue(r.hasText)
            assertTrue(check(out, src.texts).all { it.first <= 1600 })
        }
    }

    @Test
    fun nothingIsReencodedWhenTheFileFits() {
        val src = pdf(listOf(jpeg(800, 600, 40_000)))
        val r = shrink(src.bytes, 60_000)!!
        assertEquals(0, r.reencoded)
        assertEquals(listOf(800 to 600), check(r.bytes(), src.texts))
    }

    @Test
    fun minimumIsMetByPadding() {
        val src = pdf(listOf(jpeg(800, 600, 20_000)))
        for (min in listOf(24_001L, 30_000L, 51_200L)) {
            val out = shrink(src.bytes, 100_000, min)!!.bytes()
            assertTrue("min=$min size=${out.size}", out.size in min.toInt()..100_000)
            check(out, src.texts)
        }
    }

    @Test
    fun samePictureIsStoredOnce() {
        val one = jpeg(1600, 1200, 150_000)
        val src = pdf(List(4) { one })
        val r = shrink(src.bytes, 200_000)!!
        assertEquals(1, r.pictures)
        assertEquals(0, r.reencoded)
        check(r.bytes(), src.texts)
    }

    @Test
    fun outputWithObjectStreamsCanBeReadAgain() {
        // Many small objects: only object streams get this under the limit without touching the pictures.
        val src = pdf(List(60) { jpeg(40, 30, 120, it) })
        val plain = shrink(src.bytes, 1_000_000)!!.bytes()
        val r = shrink(src.bytes, plain.size - 4000L)!!
        val packed = r.bytes()
        assertTrue(packed.size <= plain.size - 4000)
        assertTrue(String(packed, Charsets.ISO_8859_1).contains("/ObjStm"))
        check(packed, src.texts)
        check(shrink(packed, 1_000_000)!!.bytes(), src.texts)
    }

    @Test
    fun damagedCrossReferenceIsRebuilt() {
        val src = pdf(List(2) { jpeg(1600, 1200, 200_000, it) }, badXref = true)
        check(shrink(src.bytes, 100_000)!!.bytes(), src.texts)
    }

    @Test
    fun newestVersionOfAnEditedFileIsKept() {
        val src = pdf(List(2) { jpeg(1600, 1200, 200_000, it) }, incremental = true)
        check(shrink(src.bytes, 100_000)!!.bytes(), src.texts)
    }

    @Test
    fun callerHasToRenderWhenThisCannotWork() {
        val photo = jpeg(1600, 1200, 200_000)
        assertNull("encrypted", shrink(pdf(listOf(photo), extraTrailer = "/Encrypt 3 0 R").bytes, 100_000))
        assertNull("too small for a picture that can be looked at", shrink(pdf(listOf(photo)).bytes, 3_000))
        assertNull("not a PDF", shrink(latin("hello"), 100_000))
        assertNull("cut off", shrink(pdf(listOf(photo)).bytes.copyOf(60), 100_000))
    }

    @Test
    fun uncompressedPicturesAreRead() {
        val w = 900
        val h = 700
        val pixels = ByteArray(w * h * 3).also { Random(3).nextBytes(it) }
        val body = PdfFile.deflate(pixels)
        val out = ByteArrayOutputStream()
        val at = ArrayList<Int>()
        fun obj(b: ByteArray) { at += out.size(); out.write(latin("${at.size} 0 obj\n")); out.write(b); out.write(latin("\nendobj\n")) }
        out.write(latin("%PDF-1.5\n"))
        obj(latin("<</Type/Catalog/Pages 2 0 R>>"))
        obj(latin("<</Type/Pages/Count 1/Kids[3 0 R]>>"))
        obj(latin("<</Type/Page/Parent 2 0 R/MediaBox[0 0 300 300]/Contents 4 0 R/Resources<</XObject<</Im0 5 0 R>>>>>>"))
        obj(latin("<</Length 30>>\nstream\nq 300 0 0 300 0 0 cm /Im0 Do Q\nendstream"))
        obj(latin("<</Subtype/Image/Width $w/Height $h/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/FlateDecode/Length ${body.size}>>\nstream\n") + body + latin("\nendstream"))
        val xref = out.size()
        out.write(latin("xref\n0 6\n0000000000 65535 f \n" + at.joinToString("") { "%010d 00000 n \n".format(it) } + "trailer\n<</Size 6/Root 1 0 R>>\nstartxref\n$xref\n%%EOF"))
        val r = shrink(out.toByteArray(), 40_000)!!
        assertEquals(1, r.reencoded)
        assertFalse(r.hasText)
        val back = PdfReader(ArraySrc(r.bytes()))
        val picture = (1..5).mapNotNull { back.load(it) as? PdfStream }.first { (it.dict["Subtype"] as? PdfName)?.raw == "Image" }
        assertEquals("DCTDecode", (picture.dict["Filter"] as PdfName).raw)
    }

    @Test
    fun textEncodedStreamsAreUnpacked() {
        for ((data, filter) in listOf("87cURD]i,\"Ebo7~>" to "/ASCII85Decode", "48656C6C6F 20576F726C64>" to "[/ASCIIHexDecode]")) {
            val reader = PdfReader(ArraySrc(pdfWith(latin(data), "/Filter $filter")))
            val stream = reader.unwrapped(reader.load(4) as PdfStream)
            assertArrayEquals(latin("Hello World"), reader.raw(stream))
            assertEquals(11, stream.length)
            assertNull(stream.dict["Filter"])
        }
    }

    private fun pdfWith(data: ByteArray, filter: String): ByteArray =
        latin("%PDF-1.4\n1 0 obj\n<</Type/Catalog/Pages 2 0 R>>\nendobj\n2 0 obj\n<</Type/Pages/Count 1/Kids[3 0 R]>>\nendobj\n" +
            "3 0 obj\n<</Type/Page/Parent 2 0 R/MediaBox[0 0 9 9]/Contents 4 0 R>>\nendobj\n4 0 obj\n<<$filter/Length ${data.size}>>\nstream\n") +
            data + latin("\nendstream\nendobj\ntrailer\n<</Root 1 0 R>>\nstartxref\n0\n%%EOF")
}
