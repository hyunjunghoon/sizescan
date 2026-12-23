package io.github.hyunjunghoon.docscan.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.hyunjunghoon.docscan.core.JpegInfoReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PdfPicturesTest {
    private fun near(expected: Int, actual: Int) {
        val d = listOf(16, 8, 0).maxOf { abs((expected shr it and 0xFF) - (actual shr it and 0xFF)) }
        assertTrue("${Integer.toHexString(expected)} ${Integer.toHexString(actual)}", d <= 12)
    }

    @Test
    fun hugePixelDataIsReducedWithRightColours() {
        // Left half red, right half blue; 6200 px is reduced to 2066 px.
        val e = PdfPictures.pixels(6200, 900) { _, out ->
            for (x in out.indices) out[x] = if (x < 3100) Color.RED else Color.BLUE
        }!!
        assertEquals(2066, e.longSide)
        val jpeg = e.encode(0.5f, 90)
        e.release()
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(1033, bmp.width)
        near(Color.RED, bmp.getPixel(200, 75))
        near(Color.BLUE, bmp.getPixel(900, 75))
    }

    @Test
    fun jpegDataIsReadAndGarbageIsNot() {
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(20, 160, 90)) }
        val data = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val e = PdfPictures.jpeg(data)!!
        assertEquals(640, e.longSide)
        assertEquals(320, JpegInfoReader.read(e.encode(0.5f, 80)).width)
        assertNull(PdfPictures.jpeg(ByteArray(500) { 7 }))
    }

    /** Thin strokes must survive a big reduction; plain bilinear scaling loses most of them. */
    @Test
    fun bigReductionsAverageAllPixels() {
        val bmp = Bitmap.createBitmap(1600, 1600, Bitmap.Config.ARGB_8888)
        bmp.setPixels(IntArray(1600 * 1600) { if (it % 1600 % 8 == 0) Color.BLACK else Color.WHITE }, 0, 1600, 0, 0, 1600, 1600)
        val small = Images.resize(bmp, 200, 200)
        // One black column in eight: every result pixel should be about 7/8 white.
        val mean = (0 until 200).map { Color.red(small.getPixel(it, 100)) }
        assertTrue("$mean", mean.drop(1).dropLast(1).all { abs(it - 223) < 16 })
    }
}
