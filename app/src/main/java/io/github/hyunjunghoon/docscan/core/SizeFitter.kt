package io.github.hyunjunghoon.docscan.core

import kotlin.math.sqrt

/** Encodes one page as JPEG at a relative [scale] (1 = working resolution) and [quality] (0..100). */
interface PageEncoder {
    /** Long side in pixels at scale 1. */
    val longSide: Int get() = 2480

    /** What the page shows; decides whether sharpness or clean tones matter more. */
    val style: PageStyle get() = PageStyle.TEXT

    fun encode(scale: Float, quality: Int): ByteArray
    /** Frees decoded pixels; the encoder may be used again afterwards (it re-decodes). */
    fun release() {}
}

data class FitResult(val bytes: ByteArray, val quality: Int, val scale: Float, val reached: Boolean)

/**
 * What to give up first: quality stays at [quality] or better while the image shrinks to [side] pixels,
 * then it may drop to [minQuality], and only then does the image shrink further.
 */
class Ladder(val quality: Int, val side: Int, val minQuality: Int) {
    companion object {
        /**
         * Text stays readable longer with more pixels at a lower quality. On 18 real pages at 100 KB each this
         * (with better downscaling) kept 1.2 times the resolution of quality 55, with 14% less error (SSIM).
         */
        val TEXT = Ladder(26, 1040, 12)

        /** Pages of a PDF that are photos, or photographed in poor light: text may still matter. */
        val MIXED = Ladder(40, 900, 22)

        /** Single photos: low quality shows as coloured blocks in faces, a smaller photo still looks clean. */
        val PHOTO = Ladder(50, 420, 25)
    }
}

/**
 * Finds the best-looking JPEG that is not larger than a byte budget and, when [minBytes] is given,
 * not smaller than it (some portals reject files that are too small).
 * The order in which resolution and quality drop depends on the page, see [Ladder]. Within a scale,
 * binary search picks the highest quality that fits.
 */
class SizeFitter(
    private val picture: Ladder = Ladder.MIXED,
    private val text: Ladder = Ladder.TEXT,
    private val maxQuality: Int = 92,
    private val minSide: Int = 50,
) {
    fun fitSingle(encoder: PageEncoder, budget: Long, minBytes: Long = 0): FitResult {
        val ladder = if (encoder.style == PageStyle.TEXT) text else picture
        val long = encoder.longSide.coerceAtLeast(1).toFloat()
        val readableScale = minOf(1f, ladder.side / long)
        val minScale = minOf(1f, minSide / long)
        var scale = 1f
        var floor = ladder.quality
        var smallest: FitResult? = null
        repeat(MAX_STEPS) {
            val low = encoder.encode(scale, floor)
            if (low.size <= budget) {
                var best = low
                var bestQ = floor
                var lo = floor + 1
                var hi = maxQuality
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    val enc = encoder.encode(scale, mid)
                    if (enc.size <= budget) { best = enc; bestQ = mid; lo = mid + 1 } else hi = mid - 1
                }
                if (best.size < minBytes && bestQ == maxQuality && scale >= 1f) {
                    for (q in maxQuality + 1..100) {
                        val enc = encoder.encode(scale, q)
                        if (enc.size > budget) break
                        best = enc
                        bestQ = q
                        if (enc.size >= minBytes) break
                    }
                }
                // Still too small even at top quality: pad with JPEG comment segments (image unchanged).
                if (best.size < minBytes) best = JpegPadding.pad(best, minBytes)
                return FitResult(best, bestQ, scale, best.size <= budget)
            }
            if (smallest == null || low.size < smallest!!.bytes.size) smallest = FitResult(low, floor, scale, false)
            if (floor > ladder.minQuality && scale <= readableScale) {
                floor = ladder.minQuality
                return@repeat
            }
            if (scale <= minScale) return smallest!!
            // JPEG size is roughly proportional to pixel count.
            val factor = (sqrt(budget.toDouble() / low.size) * 0.95).coerceIn(0.25, 0.92).toFloat()
            var next = scale * factor
            if (floor > ladder.minQuality) next = maxOf(next, readableScale)
            scale = maxOf(next, minScale)
        }
        return smallest!!
    }

    /**
     * Fits several pages into one shared budget. Each page gets a share proportional to its
     * size at a reference setting, so detailed pages keep more bytes than blank ones.
     */
    fun fitMany(
        encoders: List<PageEncoder>,
        budget: Long,
        minBytes: Long = 0,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<FitResult> {
        require(encoders.isNotEmpty())
        val weights = encoders.map { e ->
            e.encode(1f, REFERENCE_QUALITY).size.toDouble().also { e.release() }
        }
        val sum = weights.sum()
        return encoders.mapIndexed { i, e ->
            onProgress(i, encoders.size)
            val share = (budget * (weights[i] / sum)).toLong().coerceAtLeast(1)
            val minShare = (minBytes * (weights[i] / sum)).toLong()
            fitSingle(e, share, minShare).also { e.release() }
        }.also { onProgress(encoders.size, encoders.size) }
    }

    companion object {
        private const val MAX_STEPS = 16
        private const val REFERENCE_QUALITY = 75
    }
}

object JpegPadding {
    private const val MAX_SEGMENT = 65_537 // marker (2) + length field (2) + 65,533 payload bytes

    /** Inserts COM (0xFFFE) segments right after SOI until the data is at least [target] bytes. */
    fun pad(jpeg: ByteArray, target: Long): ByteArray {
        var deficit = target - jpeg.size
        if (deficit <= 0) return jpeg
        val out = java.io.ByteArrayOutputStream(target.toInt() + 4)
        out.write(jpeg, 0, 2)
        while (deficit > 0) {
            var seg = minOf(deficit, MAX_SEGMENT.toLong()).toInt().coerceAtLeast(4)
            // Never leave a remainder too small for its own segment.
            if (deficit - seg in 1..3) seg -= 4
            val len = seg - 2
            out.write(0xFF); out.write(0xFE); out.write(len ushr 8); out.write(len and 0xFF)
            out.write(ByteArray(seg - 4), 0, seg - 4)
            deficit -= seg
        }
        out.write(jpeg, 2, jpeg.size - 2)
        return out.toByteArray()
    }
}
