package io.github.hyunjunghoon.docscan.core.pdf

import io.github.hyunjunghoon.docscan.core.JpegInfoReader
import io.github.hyunjunghoon.docscan.core.PageEncoder
import io.github.hyunjunghoon.docscan.core.SizeFitter
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.Deflater

/** Turns picture data into something [SizeFitter] can re-encode. Returns null for data it cannot read. */
interface ImageCodec {
    fun jpeg(data: ByteArray): PageEncoder?

    /** [row] puts the opaque 0xAARRGGBB pixels of line y into its array. Lines are read once, top to bottom. */
    fun pixels(width: Int, height: Int, row: (y: Int, out: IntArray) -> Unit): PageEncoder?
}

/**
 * Makes a PDF smaller without turning its pages into pictures: only the pictures inside it are
 * re-encoded, so text stays sharp, selectable and searchable. Also drops data no reader shows: old
 * versions of objects, duplicate streams, and (when they take up room that is needed) metadata and tags.
 *
 * Returns null when the limit can't be met this way with pictures that are still fit to look at,
 * or when the file uses something this code doesn't handle. The caller then renders the pages instead.
 */
class PdfShrinker(private val codec: ImageCodec) {

    fun shrink(
        source: ByteBuffer,
        limit: Long,
        minBytes: Long = 0,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result? = try {
        Job(PdfReader(BufferSrc(source)), limit, minBytes, onProgress).run()
    } catch (e: PdfUnsupported) {
        null
    } catch (e: IndexOutOfBoundsException) {
        null
    } catch (e: StackOverflowError) {
        null
    }

    class Result internal constructor(
        private val file: PdfFile,
        private val pad: Long,
        /** Pictures in the file, and how many of them were made smaller. */
        val pictures: Int,
        val reencoded: Int,
        /** False for plain scans, which have no text to select. */
        val hasText: Boolean,
    ) {
        val size: Long = file.size + pad
        fun writeTo(out: OutputStream) = file.write(out, pad)
    }

    private inner class Job(
        private val reader: PdfReader,
        private val limit: Long,
        private val minBytes: Long,
        private val onProgress: (Int, Int) -> Unit,
    ) {
        private val numbers = HashMap<Int, Int>()
        private val objects = ArrayList<PdfObj>()
        private val masks = HashSet<Int>()

        /** False once metadata and structure tags have to go. */
        private var keepExtras = true

        fun run(): Result? {
            var rootNumber = collect()
            val full = build(rootNumber, emptyMap(), compact = reader.compact)
            if (full.size <= limit) return done(full, pictures().size, 0)
            keepExtras = false
            rootNumber = collect()
            // Screen readers use the tags and PDF/A needs the metadata, so they stay while they cost little.
            if (full.size - build(rootNumber, emptyMap(), compact = reader.compact).size <= limit / 20) {
                keepExtras = true
                rootNumber = collect()
            }

            val pictures = pictures()
            // Pictures that may be re-encoded, with the size they have now.
            val candidates = pictures.filter { i -> (objects[i] as PdfStream).let { it.length >= MIN_PICTURE && kind(it) != null } }
            val keepAll = build(rootNumber, emptyMap(), compact = reader.compact)
            if (keepAll.size <= limit) return done(keepAll, pictures.size, 0)
            val compact = build(rootNumber, emptyMap(), compact = true)
            if (compact.size <= limit) return done(compact, pictures.size, 0)
            if (candidates.isEmpty()) return null

            val now = candidates.associateWith { (objects[it] as PdfStream).length.toLong() }.toMutableMap()
            var tries = MAX_TRIES
            for (useCompact in if (reader.compact) listOf(true) else listOf(false, true)) {
                val whole = if (useCompact) compact else keepAll
                while (now.isNotEmpty() && tries-- > 0) {
                    val fixed = whole.size - now.values.sum()
                    // 40 bytes per picture: its dictionary changes a little when the data does.
                    val budget = limit - fixed - 40L * now.size - 64
                    if (budget < now.size * MIN_PICTURE_BUDGET) break
                    val replaced = try {
                        fit(now, budget)
                    } catch (e: Stubborn) {
                        // This picture stays as it is; the others have to make up for it.
                        now.remove(e.index)
                        continue
                    } ?: break
                    val file = build(rootNumber, replaced, useCompact)
                    if (file.size <= limit) return done(file, pictures.size, replaced.size)
                    break
                }
            }
            return null
        }

        private fun pictures() = objects.indices.filter { (objects[it] as? PdfStream)?.let(::isPicture) == true && it !in masks }

        private fun done(file: PdfFile, pictures: Int, reencoded: Int): Result {
            val pad = (minBytes - file.size).coerceAtLeast(0).let { if (it in 1..2) 3 else it }
            val hasText = objects.any { ((it as? PdfDict)?.get("Type") as? PdfName)?.raw == "Font" }
            return Result(file, pad, pictures, reencoded, hasText)
        }

        // --- Objects in use ---

        /** Collects every object reachable from the catalog. Returns the new number of the catalog. */
        private fun collect(): Int {
            numbers.clear()
            objects.clear()
            masks.clear()
            val info = reader.trailer["Info"]
            val rootRef = reader.trailer["Root"] as? PdfRef ?: throw PdfUnsupported("Direct catalog")
            val same = HashMap<String, Int>()
            val queue = ArrayDeque<Int>()

            fun visit(num: Int) {
                if (num in numbers) return
                val o = reader.load(num)?.let { if (it is PdfStream) reader.unwrapped(it) else it } ?: return
                if (o is PdfRef) {
                    // An object that is only a reference: use its target.
                    visit(o.num)
                    numbers[o.num]?.let { numbers[num] = it }
                    return
                }
                clean(o)
                if (o is PdfStream && o.length >= MIN_DEDUPE) {
                    val key = fingerprint(o)
                    val twin = same[key]
                    if (twin != null) { numbers[num] = twin; return }
                    same[key] = objects.size + 1
                }
                objects += o
                numbers[num] = objects.size
                queue.addLast(objects.size - 1)
            }

            fun scan(o: PdfObj, depth: Int) {
                if (depth > 200) throw PdfUnsupported("Nested too deeply")
                when (o) {
                    is PdfRef -> visit(o.num)
                    is PdfArr -> o.items.forEach { scan(it, depth + 1) }
                    is PdfDict -> { if (depth > 0) clean(o); o.map.values.forEach { scan(it, depth + 1) } }
                    is PdfStream -> o.dict.map.forEach { (k, v) -> if (k != "Length") scan(v, depth + 1) }
                    else -> Unit
                }
            }

            visit(rootRef.num)
            val root = numbers[rootRef.num] ?: throw PdfUnsupported("No catalog")
            while (queue.isNotEmpty()) scan(objects[queue.removeFirst()], 0)
            if (info is PdfRef) {
                visit(info.num)
                while (queue.isNotEmpty()) scan(objects[queue.removeFirst()], 0)
            }
            for (o in objects) if (o is PdfStream) ((o.dict["SMask"] ?: o.dict["Mask"]) as? PdfRef)?.let { r -> numbers[r.num]?.let { masks += it - 1 } }
            return root
        }

        /** Removes entries that only matter to other software, and signatures, which a changed file breaks anyway. */
        private fun clean(o: PdfObj) {
            val d = when (o) { is PdfDict -> o; is PdfStream -> o.dict; else -> return }
            d.remove("PieceInfo")
            if (!keepExtras) d.remove("Metadata")
            when ((d["Type"] as? PdfName)?.raw) {
                "Catalog" -> {
                    d.remove("Perms")
                    d.remove("DSS")
                    if (!keepExtras) { d.remove("StructTreeRoot"); d.remove("MarkInfo") }
                }
                "Page" -> { d.remove("Thumb"); d.remove("LastModified") }
            }
            if ((d["FT"] as? PdfName)?.raw == "Sig") d.remove("V")
        }

        private fun fingerprint(s: PdfStream): String {
            val head = ByteArrayOutputStream()
            val d = s.dict.copy().apply { remove("Length") }
            PdfText.write(d, head) { it }
            val md = MessageDigest.getInstance("SHA-1")
            md.update(head.toByteArray())
            md.update(reader.raw(s))
            return s.length.toString() + ":" + md.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
        }

        // --- Pictures ---

        private fun name(o: PdfObj?): String? = (reader.resolve(o) as? PdfName)?.raw
        private fun int(o: PdfObj?): Int? = (reader.resolve(o) as? PdfRaw)?.int

        private fun isPicture(s: PdfStream) = name(s.dict["Subtype"]) == "Image"

        private fun filters(s: PdfStream): List<String?> = when (val f = reader.resolve(s.dict["Filter"])) {
            is PdfName -> listOf(f.raw)
            is PdfArr -> f.items.map { name(it) }
            else -> emptyList()
        }

        /** How to read the picture, or null when it has to stay as it is. */
        private fun kind(s: PdfStream): Kind? {
            val d = s.dict
            if ((reader.resolve(d["ImageMask"]) as? PdfRaw)?.isTrue == true) return null
            if (reader.resolve(d["Mask"]) is PdfArr) return null // colour key: exact pixel values matter
            (reader.resolve(d["SMask"]) as? PdfStream)?.let { if (it.dict["Matte"] != null) return null }
            val filters = filters(s)
            if (filters.lastOrNull().let { it == "DCTDecode" || it == "DCT" } && (filters.size == 1 || deflatedJpeg(s))) {
                val parms = reader.resolve(d["DecodeParms"]).let { if (it is PdfArr) reader.resolve(it.items.lastOrNull()) else it }
                if ((parms as? PdfDict)?.get("ColorTransform") != null) return null
                val n = colours(d["ColorSpace"]) ?: return null
                if (n == 1 && !plainDecode(d["Decode"], 1)) return null
                return if (n == 1) Kind.GRAY_JPEG else Kind.RGB_JPEG
            }
            if (filters.isEmpty() || filters == listOf("FlateDecode") || filters == listOf("Fl")) {
                if (int(d["BitsPerComponent"]) != 8) return null
                val space = reader.resolve(d["ColorSpace"])
                if (space is PdfArr && name(space.items.firstOrNull()).let { it == "Indexed" || it == "I" }) {
                    if (d["Decode"] != null || colours(space.items.getOrNull(1)) == null) return null
                    return Kind.PALETTE
                }
                val n = colours(d["ColorSpace"]) ?: return null
                if (!plainDecode(d["Decode"], n)) return null
                return if (n == 1) Kind.GRAY else Kind.RGB
            }
            return null
        }

        /** Some writers deflate JPEG data once more. */
        private fun deflatedJpeg(s: PdfStream): Boolean = filters(s).let { it.size == 2 && (it[0] == "FlateDecode" || it[0] == "Fl") }

        /** 1 for grey, 3 for RGB, null for anything else (CMYK, Lab, spot colours). */
        private fun colours(space: PdfObj?): Int? = when (val c = reader.resolve(space)) {
            is PdfName -> when (c.raw) { "DeviceGray", "G", "CalGray" -> 1; "DeviceRGB", "RGB", "CalRGB" -> 3; else -> null }
            is PdfArr -> when (name(c.items.firstOrNull())) {
                "CalGray" -> 1
                "CalRGB" -> 3
                "ICCBased" -> int((reader.resolve(c.items.getOrNull(1)) as? PdfStream)?.dict?.get("N"))?.takeIf { it == 1 || it == 3 }
                "DeviceRGB" -> 3
                "DeviceGray" -> 1
                else -> null
            }
            else -> null
        }

        private fun plainDecode(o: PdfObj?, n: Int): Boolean {
            val a = reader.resolve(o) as? PdfArr ?: return true
            val v = a.items.map { (reader.resolve(it) as? PdfRaw)?.number }
            return v == List(n) { listOf(0.0, 1.0) }.flatten()
        }

        private fun open(s: PdfStream, kind: Kind): PageEncoder? {
            if (kind == Kind.RGB_JPEG || kind == Kind.GRAY_JPEG) {
                val data = reader.raw(s).let { if (deflatedJpeg(s)) PdfReader.inflate(it) ?: return null else it }
                val info = runCatching { JpegInfoReader.read(data) }.getOrNull() ?: return null
                if (info.components != (if (kind == Kind.GRAY_JPEG) 1 else 3)) return null
                return codec.jpeg(data)
            }
            val w = int(s.dict["Width"]) ?: return null
            val h = int(s.dict["Height"]) ?: return null
            if (w < 1 || h < 1 || w.toLong() * h > MAX_PIXELS) return null
            val data = reader.decode(s) ?: return null
            val per = if (kind == Kind.RGB) 3 else 1
            if (data.size < w * h * per) return null
            fun byte(i: Int) = data[i].toInt() and 0xFF
            if (kind == Kind.RGB) return codec.pixels(w, h) { y, out ->
                var i = y * w * 3
                for (x in 0 until w) { out[x] = OPAQUE or (byte(i) shl 16) or (byte(i + 1) shl 8) or byte(i + 2); i += 3 }
            }
            if (kind == Kind.GRAY) return codec.pixels(w, h) { y, out ->
                for (x in 0 until w) out[x] = OPAQUE or byte(y * w + x) * 0x010101
            }
            val space = reader.resolve(s.dict["ColorSpace"]) as PdfArr
            val n = colours(space.items[1]) ?: return null
            val table = when (val t = reader.resolve(space.items.getOrNull(3))) {
                is PdfStream -> reader.decode(t)
                is PdfRaw -> PdfStrings.bytes(t.bytes)
                else -> null
            } ?: return null
            val colours = IntArray(table.size / n) { e ->
                (0..2).fold(OPAQUE) { v, k -> v or ((table[e * n + if (n == 3) k else 0].toInt() and 0xFF) shl (16 - 8 * k)) }
            }
            if (colours.isEmpty()) return null
            return codec.pixels(w, h) { y, out ->
                for (x in 0 until w) out[x] = colours[byte(y * w + x).coerceAtMost(colours.size - 1)]
            }
        }

        /** Re-encodes pictures so that together they take at most [budget] bytes; null when that would ruin them. */
        private fun fit(now: Map<Int, Long>, budget: Long): Map<Int, PdfStreamData>? {
            // How much each picture should get: its size, but uncompressed-style data counts like a JPEG would.
            val weight = now.mapValues { (i, bytes) ->
                val s = objects[i] as PdfStream
                val pixels = (int(s.dict["Width"]) ?: 0).toLong() * (int(s.dict["Height"]) ?: 0)
                minOf(bytes, maxOf(pixels / 5, MIN_PICTURE.toLong())).toDouble()
            }
            // Small pictures keep their data; what they don't need goes to the others.
            val open = now.keys.toMutableSet()
            var left = budget
            while (true) {
                val sum = open.sumOf { weight.getValue(it) }
                val fine = open.filter { now.getValue(it) <= left * (weight.getValue(it) / sum) }
                if (fine.isEmpty()) break
                open.removeAll(fine.toSet())
                left -= fine.sumOf { now.getValue(it) }
                if (open.isEmpty()) return emptyMap()
            }
            val out = HashMap<Int, PdfStreamData>()
            // Smallest first, so bytes a picture leaves over go to the bigger ones after it.
            val order = open.sortedBy { weight.getValue(it) }
            var sum = order.sumOf { weight.getValue(it) }
            order.forEachIndexed { k, i ->
                onProgress(k, order.size)
                val s = objects[i] as PdfStream
                val kind = kind(s)!!
                val share = (left * (weight.getValue(i) / sum)).toLong()
                sum -= weight.getValue(i)
                if (share < MIN_PICTURE_BUDGET) return null
                val encoder = open(s, kind) ?: throw Stubborn(i)
                // Small pictures may shrink in proportion; a page-size one must stay readable.
                val fitter = SizeFitter(maxQuality = 90, minSide = minOf(READABLE_SIDE, encoder.longSide / 3))
                val r = try { fitter.fitSingle(encoder, share) } finally { encoder.release() }
                if (!r.reached) throw Stubborn(i)
                if (r.bytes.size >= s.length) { left -= s.length; return@forEachIndexed }
                val info = JpegInfoReader.read(r.bytes)
                val d = s.dict.copy()
                for (key in listOf("DecodeParms", "DP", "Length", "Name", "F", "FFilter", "FDecodeParms", "DL")) d.remove(key)
                d["Width"] = PdfRaw(info.width.toString())
                d["Height"] = PdfRaw(info.height.toString())
                d["BitsPerComponent"] = PdfRaw("8")
                d["Filter"] = PdfName("DCTDecode")
                // The encoder writes three colour channels; an RGB colour space can stay.
                if (kind != Kind.RGB_JPEG && kind != Kind.RGB) { d["ColorSpace"] = PdfName("DeviceRGB"); d.remove("Decode") }
                out[i] = PdfStreamData(d, r.bytes)
                left -= r.bytes.size
            }
            onProgress(order.size, order.size)
            return out
        }

        // --- Output ---

        private fun build(root: Int, replaced: Map<Int, PdfStreamData>, compact: Boolean): PdfFile {
            val id = (reader.trailer["ID"] as? PdfArr)?.takeIf { a -> a.items.size == 2 && a.items.all { it is PdfRaw } }
            val info = (reader.trailer["Info"] as? PdfRef)?.let { numbers[it.num] }
            return PdfFile.build(reader, objects, replaced, { numbers[it] }, root, info, id, compact)
        }
    }

    private enum class Kind { RGB_JPEG, GRAY_JPEG, RGB, GRAY, PALETTE }

    /** A picture that can't be read, or doesn't get smaller as a JPEG that is still fit to look at. */
    private class Stubborn(val index: Int) : Exception()

    private companion object {
        /** Pictures below this are icons and rules; re-encoding them gains nothing. */
        const val MIN_PICTURE = 3000
        const val MIN_PICTURE_BUDGET = 900L
        const val MAX_TRIES = 30
        const val MIN_DEDUPE = 512
        const val MAX_PIXELS = 24_000_000L
        const val OPAQUE = 0xFF shl 24

        /** Pictures that would have to get smaller than this look broken; rendering the page is no worse then. */
        const val READABLE_SIDE = 480
    }
}

internal class PdfStreamData(val dict: PdfDict, val bytes: ByteArray)

internal object PdfStrings {
    /** The bytes of a "(literal)" or "<hex>" string token. */
    fun bytes(token: ByteArray): ByteArray? {
        if (token.size < 2) return null
        val out = ByteArrayOutputStream(token.size)
        if (token[0] == '<'.code.toByte()) {
            var high = -1
            for (i in 1 until token.size - 1) {
                val v = Character.digit(token[i].toInt().toChar(), 16)
                if (v < 0) continue
                if (high < 0) high = v else { out.write(high * 16 + v); high = -1 }
            }
            if (high >= 0) out.write(high * 16)
            return out.toByteArray()
        }
        var i = 1
        val end = token.size - 1
        while (i < end) {
            val c = token[i].toInt() and 0xFF
            i++
            if (c == 13) { out.write(10); if (i < end && token[i].toInt() == 10) i++; continue }
            if (c != '\\'.code) { out.write(c); continue }
            if (i >= end) break
            val e = token[i].toInt() and 0xFF
            i++
            when (e.toChar()) {
                'n' -> out.write(10)
                'r' -> out.write(13)
                't' -> out.write(9)
                'b' -> out.write(8)
                'f' -> out.write(12)
                '\r' -> if (i < end && token[i].toInt() == 10) i++
                '\n' -> Unit
                in '0'..'7' -> {
                    var v = e - 48
                    var k = 1
                    while (k < 3 && i < end && token[i].toInt() in 48..55) { v = v * 8 + (token[i].toInt() - 48); i++; k++ }
                    out.write(v)
                }
                else -> out.write(e)
            }
        }
        return out.toByteArray()
    }
}

/** A planned output file: everything but unchanged stream data is already serialized, so its size is exact. */
internal class PdfFile private constructor(
    private val reader: PdfReader,
    private val header: ByteArray,
    private val parts: List<Part>,
    private val tail: (offsets: LongArray, xrefAt: Long) -> ByteArray,
    private val tailSize: Int,
    private val count: Int,
) {
    private class Part(val number: Int, val head: ByteArray, val data: ByteArray?, val source: PdfStream?, val foot: ByteArray) {
        val size: Long get() = head.size.toLong() + (data?.size ?: source?.length ?: 0) + foot.size
    }

    val size: Long = header.size + parts.sumOf { it.size } + tailSize

    /** Writes the file with [pad] bytes of comment before the cross-reference data. */
    fun write(out: OutputStream, pad: Long) {
        val offsets = LongArray(count + 1)
        var at = header.size.toLong()
        out.write(header)
        for (p in parts) {
            offsets[p.number] = at
            out.write(p.head)
            p.data?.let(out::write)
            p.source?.let { out.write(reader.raw(it)) }
            out.write(p.foot)
            at += p.size
        }
        var left = pad
        while (left > 0) {
            var n = minOf(left, 100L).toInt()
            if (left - n in 1..2) n -= 2
            out.write(ByteArray(n) { k -> if (k == 0) '%'.code.toByte() else if (k == n - 1) 10 else 32 })
            left -= n
        }
        out.write(tail(offsets, at + pad))
        out.flush()
    }

    companion object {
        private const val PER_CONTAINER = 150
        private val END = "\nendstream\nendobj\n".toByteArray(Charsets.ISO_8859_1)
        private val NONE = ByteArray(0)

        fun build(
            reader: PdfReader,
            objects: List<PdfObj>,
            replaced: Map<Int, PdfStreamData>,
            number: (Int) -> Int?,
            root: Int,
            info: Int?,
            id: PdfArr?,
            compact: Boolean,
        ): PdfFile {
            val version = if (compact && reader.version < "1.5") "1.5" else reader.version
            val header = "%PDF-$version\n%".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 10)
            val parts = ArrayList<Part>(objects.size)
            val packed = ArrayList<Int>()
            fun bytes(o: PdfObj) = ByteArrayOutputStream().also { PdfText.write(o, it, number) }.toByteArray()
            fun text(s: String) = s.toByteArray(Charsets.ISO_8859_1)

            objects.forEachIndexed { i, o ->
                val n = i + 1
                if (o !is PdfStream) {
                    if (compact) packed += i
                    else parts += Part(n, text("$n 0 obj\n") + bytes(o) + text("\nendobj\n"), null, null, NONE)
                    return@forEachIndexed
                }
                val r = replaced[i]
                var dict = (r?.dict ?: o.dict).copy()
                var data = r?.bytes
                if (r == null && dict["Filter"].let { it == null || (it is PdfRaw && it.isNull) } && dict["F"] == null && o.length > 60 && (dict["Type"] as? PdfName)?.raw != "Metadata") {
                    // Some writers leave page contents uncompressed.
                    val packedData = deflate(reader.raw(o))
                    if (packedData.size + 24 < o.length) {
                        data = packedData
                        dict["Filter"] = PdfName("FlateDecode")
                        dict.remove("DecodeParms")
                    }
                }
                dict["Length"] = PdfRaw((data?.size ?: o.length).toString())
                parts += Part(n, text("$n 0 obj\n") + bytes(dict) + text("\nstream\n"), data, if (data == null) o else null, END)
            }

            // Where each packed object went: container number and index in it.
            val where = HashMap<Int, Pair<Int, Int>>()
            var last = objects.size
            packed.chunked(PER_CONTAINER).forEach { group ->
                val c = ++last
                val index = StringBuilder()
                val body = ByteArrayOutputStream()
                group.forEachIndexed { k, i ->
                    index.append(i + 1).append(' ').append(body.size()).append(' ')
                    val b = bytes(objects[i])
                    body.write(b, 0, b.size)
                    body.write(10)
                    where[i + 1] = c to k
                }
                val first = index.length
                val data = deflate(text(index.toString()) + body.toByteArray())
                parts += Part(c, text("$c 0 obj\n<</Type/ObjStm/N ${group.size}/First $first/Filter/FlateDecode/Length ${data.size}>>\nstream\n"), data, null, END)
            }

            val entries = ByteArrayOutputStream()
            id?.let { entries.write(text("/ID")); val b = bytes(it); entries.write(b, 0, b.size) }
            val extra = "/Root $root 0 R" + (info?.let { "/Info $it 0 R" } ?: "") + String(entries.toByteArray(), Charsets.ISO_8859_1)

            if (!compact) {
                val table = 20 * (last + 1) + text("xref\n0 ${last + 1}\n").size
                val tail: (LongArray, Long) -> ByteArray = { offsets, xrefAt ->
                    val sb = StringBuilder(table + 200)
                    sb.append("xref\n0 ").append(last + 1).append('\n').append("0000000000 65535 f \n")
                    for (n in 1..last) sb.append(offsets[n].toString().padStart(10, '0')).append(" 00000 n \n")
                    sb.append("trailer\n<</Size ").append(last + 1).append(extra).append(">>\nstartxref\n")
                    sb.append(xrefAt.toString().padEnd(10)).append("\n%%EOF\n")
                    text(sb.toString())
                }
                return PdfFile(reader, header, parts, tail, tail(LongArray(last + 1), 0).size, last)
            }

            val x = last + 1
            val tail: (LongArray, Long) -> ByteArray = { offsets, xrefAt ->
                // Columns: type (1), offset or container (4), index (2). Stored uncompressed so its size is known.
                val rows = ByteArray(7 * (x + 1))
                fun row(n: Int, type: Int, b: Long, c: Int) {
                    val p = 7 * n
                    rows[p] = type.toByte()
                    for (k in 0..3) rows[p + 1 + k] = (b shr (24 - 8 * k)).toByte()
                    rows[p + 5] = (c shr 8).toByte()
                    rows[p + 6] = c.toByte()
                }
                row(0, 0, 0, 65535)
                for (n in 1..last) {
                    val w = where[n]
                    if (w != null) row(n, 2, w.first.toLong(), w.second) else row(n, 1, offsets[n], 0)
                }
                row(x, 1, xrefAt, 0)
                text("$x 0 obj\n<</Type/XRef/Size ${x + 1}/W[1 4 2]$extra/Length ${rows.size}>>\nstream\n") + rows + END +
                    text("startxref\n" + xrefAt.toString().padEnd(10) + "\n%%EOF\n")
            }
            return PdfFile(reader, header, parts, tail, tail(LongArray(x + 1), 0).size, x)
        }

        fun deflate(data: ByteArray): ByteArray {
            val d = Deflater(Deflater.BEST_COMPRESSION)
            try {
                d.setInput(data)
                d.finish()
                val out = ByteArrayOutputStream(data.size / 2 + 64)
                val buf = ByteArray(32 * 1024)
                while (!d.finished()) out.write(buf, 0, d.deflate(buf))
                return out.toByteArray()
            } finally {
                d.end()
            }
        }
    }
}
