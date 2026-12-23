package io.github.hyunjunghoon.docscan.core

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class PageStyleTest {
    private val w = 180
    private val h = 256

    private fun grey(v: Int) = v.coerceIn(0, 255).let { (0xFF shl 24) or (it shl 16) or (it shl 8) or it }

    private fun image(pixel: (x: Int, y: Int) -> Int) = IntArray(w * h) { pixel(it % w, it / w) }

    /** Lines of small dark strokes on paper of the given colour. */
    private fun text(paper: Int, ink: Int) = image { x, y -> if (x in 15..165 && y in 15..240 && y % 7 < 3 && (x * 7 + y) % 5 < 3) ink else paper }

    @Test
    fun printedPagesAreText() {
        assertEquals(PageStyle.TEXT, PageStyle.of(text(grey(248), grey(60)), w, h))
        // Yellowed paper.
        assertEquals(PageStyle.TEXT, PageStyle.of(text(0xFFE0D0A8.toInt(), 0xFF5A4C30.toInt()), w, h))
    }

    @Test
    fun photosAreNot() {
        val portrait = image { x, y -> if (abs(x - 90) + abs(y - 130) < 80) 0xFFD09070.toInt() else grey(245) }
        assertEquals(PageStyle.PICTURE, PageStyle.of(portrait, w, h))
        assertEquals(PageStyle.PICTURE, PageStyle.of(image { x, y -> grey(40 + x + y / 3) }, w, h))
    }

    @Test
    fun aSignatureIsNotAPageOfText() {
        val signature = image { x, y -> if (abs(y - 128 - 40 * sin(x / 9.0)) < 2.5) grey(30) else grey(235) }
        assertEquals(PageStyle.PICTURE, PageStyle.of(signature, w, h))
    }

    @Test
    fun oddInputIsSafe() {
        assertEquals(PageStyle.PICTURE, PageStyle.of(IntArray(0), 0, 0))
        assertEquals(PageStyle.PICTURE, PageStyle.of(IntArray(6) { -1 }, 3, 2))
    }
}
