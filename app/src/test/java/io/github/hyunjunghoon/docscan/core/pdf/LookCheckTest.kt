package io.github.hyunjunghoon.docscan.core.pdf

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class LookCheckTest {
    private val w = 170
    private val h = 240
    private val random = Random(7)

    /** White page with grey text lines and a coloured picture at the bottom. */
    private fun page(picture: Int = 0xFF3366AA.toInt(), noise: Int = 0): IntArray = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val base = when {
            y in 160..220 && x in 20..150 -> picture
            y < 150 && y % 8 < 3 && x in 12..158 -> 0xFF555555.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
        fun ch(shift: Int) = ((base shr shift and 0xFF) + if (noise > 0) random.nextInt(2 * noise) - noise else 0).coerceIn(0, 255) shl shift
        (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }

    @Test
    fun strongerCompressionLooksTheSame() {
        assertTrue(LookCheck.same(page(), page(), w, h))
        assertTrue(LookCheck.same(page(), page(noise = 25), w, h))
    }

    @Test
    fun missingOrWrongPictureIsNoticed() {
        assertFalse("blank", LookCheck.same(page(), page(0xFFFFFFFF.toInt()), w, h))
        assertFalse("black", LookCheck.same(page(), page(0xFF000000.toInt()), w, h))
        assertFalse("red and blue swapped", LookCheck.same(page(), page(0xFFAA6633.toInt()), w, h))
        assertFalse("everything gone", LookCheck.same(page(), IntArray(w * h) { -1 }, w, h))
    }
}
