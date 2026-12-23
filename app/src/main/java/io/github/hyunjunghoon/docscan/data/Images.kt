package io.github.hyunjunghoon.docscan.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import io.github.hyunjunghoon.docscan.core.PageEncoder
import io.github.hyunjunghoon.docscan.core.PageStyle
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

object Images {
    private fun sampleSize(w: Int, h: Int, maxLongSide: Int): Int {
        var s = 1
        while (max(w, h) / (s * 2) >= maxLongSide) s *= 2
        return s
    }

    private fun scaleDown(src: Bitmap, maxLongSide: Int): Bitmap {
        val long = max(src.width, src.height)
        if (long <= maxLongSide) return src
        val f = maxLongSide.toFloat() / long
        val out = resize(src, max(1, (src.width * f).roundToInt()), max(1, (src.height * f).roundToInt()))
        if (out !== src) src.recycle()
        return out
    }

    /**
     * Scales [src] (which stays usable) down to [width] x [height]. Bitmap scaling only looks at the nearest
     * four pixels, so big reductions go in halves; otherwise thin strokes of letters get lost.
     */
    fun resize(src: Bitmap, width: Int, height: Int): Bitmap {
        var b = src
        fun step(w: Int, h: Int) {
            val next = Bitmap.createScaledBitmap(b, w, h, true)
            if (next !== b && b !== src) b.recycle()
            b = next
        }
        while (b.width >= 2 * width && b.height >= 2 * height) step(b.width / 2, b.height / 2)
        if (b.width != width || b.height != height) step(width, height)
        return b
    }

    /** Decodes a JPEG held in memory so that its long side is at most [maxLongSide] pixels; null if unreadable. */
    fun decodeSampled(data: ByteArray, maxLongSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxLongSide) }
        return BitmapFactory.decodeByteArray(data, 0, data.size, opts)?.let { scaleDown(it, maxLongSide) }
    }

    /** Decodes [file] so that its long side is at most [maxLongSide] pixels. */
    fun decodeSampled(file: File, maxLongSide: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxLongSide) }
        val bmp = BitmapFactory.decodeFile(file.path, opts) ?: throw IOException("Cannot decode ${file.name}")
        return scaleDown(bmp, maxLongSide)
    }

    /** Writes [src] rotated 90° clockwise to [out]. */
    fun rotateJpeg(src: File, out: File, maxLongSide: Int = 4000) {
        val bmp = decodeSampled(src, maxLongSide)
        val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(90f) }, true)
        if (r !== bmp) bmp.recycle()
        try {
            out.outputStream().buffered().use { r.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        } finally {
            r.recycle()
        }
    }

    /** Copies any picked image into an upright, opaque JPEG (EXIF rotation applied, alpha on white). */
    fun normalizeToJpeg(context: Context, uri: Uri, out: File, maxLongSide: Int = 4000) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only decode always returns null, so the stream itself is checked, then the size it reported.
        (resolver.openInputStream(uri) ?: throw IOException("Cannot open")).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Not an image")
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxLongSide) }
        var bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw IOException("Cannot decode")
        val exif = runCatching { resolver.openInputStream(uri)?.use { ExifInterface(it) } }.getOrNull()
        val rotation = exif?.rotationDegrees ?: 0
        val flipped = exif?.isFlipped ?: false
        if (rotation != 0 || flipped) {
            val m = Matrix().apply {
                if (flipped) postScale(-1f, 1f)
                postRotate(rotation.toFloat())
            }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            bmp = r
        }
        bmp = scaleDown(bmp, maxLongSide)
        if (bmp.hasAlpha()) {
            val opaque = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            Canvas(opaque).apply { drawColor(Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
            bmp.recycle()
            bmp = opaque
        }
        try {
            out.outputStream().buffered().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        } finally {
            bmp.recycle()
        }
    }
}

/** Small in-memory thumbnail cache keyed by path + modification time. */
object ThumbCache {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun get(file: File): Bitmap? {
        val key = "${file.path}:${file.lastModified()}"
        cache.get(key)?.let { return it }
        return runCatching { Images.decodeSampled(file, 400) }.getOrNull()?.also { cache.put(key, it) }
    }
}

/** Encodes a bitmap that is decoded when it is first needed. */
abstract class BitmapEncoder : PageEncoder {
    private var base: Bitmap? = null
    private var scaled: Bitmap? = null
    private var scaledFor = -1f

    protected abstract fun decode(): Bitmap

    private fun base(): Bitmap = base ?: decode().also { base = it }

    override val longSide: Int get() = base().let { max(it.width, it.height) }

    override val style: PageStyle by lazy {
        val b = base()
        val f = minOf(1f, PageStyle.SAMPLE_SIDE.toFloat() / max(b.width, b.height))
        val small = Images.resize(b, max(1, (b.width * f).roundToInt()), max(1, (b.height * f).roundToInt()))
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        PageStyle.of(pixels, small.width, small.height).also { if (small !== b) small.recycle() }
    }

    override fun encode(scale: Float, quality: Int): ByteArray {
        val b = base()
        val bmp = if (scale >= 0.999f) b else {
            if (scaledFor != scale) {
                scaled?.let { if (it !== b) it.recycle() }
                scaled = Images.resize(b, max(1, (b.width * scale).roundToInt()), max(1, (b.height * scale).roundToInt()))
                scaledFor = scale
            }
            scaled!!
        }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    override fun release() {
        scaled?.let { if (it !== base) it.recycle() }
        base?.recycle()
        scaled = null
        base = null
        scaledFor = -1f
    }
}

/** Encodes a stored page at a working resolution of at most [maxLongSide] pixels. */
class AndroidPageEncoder(private val file: File, private val maxLongSide: Int = 2480) : BitmapEncoder() {
    override fun decode(): Bitmap = Images.decodeSampled(file, maxLongSide)
}
