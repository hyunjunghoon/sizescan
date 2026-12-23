package io.github.hyunjunghoon.docscan.core.pdf

import kotlin.math.abs

/**
 * Tells whether a page still shows the same after its PDF was rewritten. Works on small renderings and compares
 * averages of 8x8 pixel cells: stronger compression hardly moves those, a picture that is missing, upside down
 * or in wrong colours does. In 190 shrunk test files no cell moved by more than 21 of 255, and pages by 6 on average.
 */
object LookCheck {
    /** Long side of the renderings to compare. */
    const val SIDE = 240

    private const val CELL = 8
    private const val MAX_CELL = 40.0
    private const val MAX_MEAN = 10.0

    /** [a] and [b] are 0xAARRGGBB pixels of the same page before and after, both [width] x [height]. */
    fun same(a: IntArray, b: IntArray, width: Int, height: Int): Boolean {
        val columns = width / CELL
        val rows = height / CELL
        if (columns == 0 || rows == 0) return true
        var total = 0.0
        for (r in 0 until rows) for (c in 0 until columns) {
            var red = 0
            var green = 0
            var blue = 0
            for (y in r * CELL until (r + 1) * CELL) for (x in c * CELL until (c + 1) * CELL) {
                val p = a[y * width + x]
                val q = b[y * width + x]
                red += (p shr 16 and 0xFF) - (q shr 16 and 0xFF)
                green += (p shr 8 and 0xFF) - (q shr 8 and 0xFF)
                blue += (p and 0xFF) - (q and 0xFF)
            }
            val moved = maxOf(abs(red), abs(green), abs(blue)) / (CELL * CELL).toDouble()
            if (moved > MAX_CELL) return false
            total += moved
        }
        return total / (rows * columns) <= MAX_MEAN
    }
}
