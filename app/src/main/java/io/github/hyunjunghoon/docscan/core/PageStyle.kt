package io.github.hyunjunghoon.docscan.core

import kotlin.math.abs

enum class PageStyle {
    /** Printed or written text on light paper. */
    TEXT,

    /** Anything else: photos, signatures, drawings, dark or uneven shots. */
    PICTURE;

    companion object {
        /** Long side of the small copy [of] looks at. */
        const val SAMPLE_SIDE = 256

        private const val WINDOW = 32
        private const val CELL = 8

        /**
         * Judges a small copy of the page ([argb], [width] x [height]). Text pages have one light tone for the
         * paper, little colour besides it, and strong contrast in many small spots.
         */
        fun of(argb: IntArray, width: Int, height: Int): PageStyle {
            val n = width * height
            if (n == 0 || argb.size < n) return PICTURE
            val luma = IntArray(n)
            val colour = IntArray(n)
            val tones = IntArray(256)
            for (i in 0 until n) {
                val r = argb[i] shr 16 and 0xFF
                val g = argb[i] shr 8 and 0xFF
                val b = argb[i] and 0xFF
                luma[i] = (r * 299 + g * 587 + b * 114) / 1000
                colour[i] = maxOf(r, g, b) - minOf(r, g, b)
                tones[luma[i]]++
            }
            // The most common range of tones: the paper.
            var count = (0 until WINDOW).sumOf { tones[it] }
            var paper = count
            var from = 0
            for (low in 1..256 - WINDOW) {
                count += tones[low + WINDOW - 1] - tones[low - 1]
                if (count > paper) { paper = count; from = low }
            }
            if (paper < n * 0.5 || from + WINDOW / 2 < 150) return PICTURE

            // Yellowed paper is fine; colours that differ from the paper are not.
            val shades = IntArray(256)
            for (i in 0 until n) if (luma[i] in from until from + WINDOW) shades[colour[i]]++
            var seen = 0
            val paperColour = shades.indices.first { seen += shades[it]; seen * 2 >= paper }
            if ((0 until n).count { abs(colour[it] - paperColour) > 40 } >= n * 0.15) return PICTURE

            var cells = 0
            var busy = 0
            for (y in 0..height - CELL step CELL) for (x in 0..width - CELL step CELL) {
                var lo = 255
                var hi = 0
                for (dy in 0 until CELL) for (dx in 0 until CELL) {
                    val v = luma[(y + dy) * width + x + dx]
                    if (v < lo) lo = v
                    if (v > hi) hi = v
                }
                cells++
                if (hi - lo >= 48) busy++
            }
            return if (busy >= cells * 0.25 && cells > 0) TEXT else PICTURE
        }
    }
}
