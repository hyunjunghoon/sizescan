package io.github.hyunjunghoon.docscan.core.pdf

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Reads the objects of an unencrypted PDF. Handles cross-reference tables, cross-reference streams and
 * object streams, and rebuilds the table by scanning the file when it is damaged.
 */
internal class PdfReader(private val src: Src) {
    private class Entry(val offset: Int, val container: Int, val index: Int) {
        val free get() = offset < 0 && container < 0
    }

    private val table = HashMap<Int, Entry>()
    private val containers = HashMap<Int, Map<Int, PdfObj>>()
    private val loading = HashSet<Int>()
    /** True when the cross-reference data was unusable and the file had to be scanned. */
    var rebuilt = false
        private set

    var trailer = PdfDict()
        private set

    /** True when the file already uses PDF 1.5 cross-reference or object streams. */
    var compact = false
        private set

    val version: String = run {
        val at = (0 until minOf(1024, src.size - 8)).firstOrNull { PdfParser(src, it).startsWith("%PDF-") }
            ?: throw PdfUnsupported("No PDF header")
        String(src.copy(at + 5, at + 8), Charsets.ISO_8859_1).takeIf { it.matches(Regex("\\d\\.\\d")) } ?: "1.4"
    }

    init {
        val ok = try {
            readTables(startXref())
            hasPages()
        } catch (e: PdfUnsupported) {
            false
        } catch (e: IndexOutOfBoundsException) {
            false
        }
        if (!ok) rebuild()
        if (trailer["Encrypt"] != null) throw PdfUnsupported("Encrypted")
        if (!hasPages()) throw PdfUnsupported("No pages")
    }

    val root: PdfDict get() = resolve(trailer["Root"]) as? PdfDict ?: throw PdfUnsupported("No catalog")

    private fun hasPages(): Boolean =
        trailer["Encrypt"] != null || ((resolve(trailer["Root"]) as? PdfDict)?.let { resolve(it["Pages"]) } as? PdfDict) != null

    fun resolve(o: PdfObj?): PdfObj? {
        var v = o
        var hops = 0
        while (v is PdfRef) {
            if (hops++ > 20) return null
            v = load(v.num)
        }
        return v
    }

    /** The object with number [num], or null when the file has no such object. */
    fun load(num: Int): PdfObj? {
        val e = table[num] ?: return null
        if (e.free) return null
        if (!loading.add(num)) throw PdfUnsupported("Circular object")
        try {
            if (e.container >= 0) return container(e.container)[num]
            return try {
                indirect(e.offset, num)
            } catch (x: PdfUnsupported) {
                if (rebuilt) throw x
                // The table points to the wrong place: scan the file once and try again.
                rebuild()
                loading.remove(num)
                load(num)
            }
        } finally {
            loading.remove(num)
        }
    }

    private fun indirect(offset: Int, expect: Int?): PdfObj {
        val p = PdfParser(src, offset)
        val num = p.intOrNull() ?: throw PdfUnsupported("No object at $offset")
        p.intOrNull() ?: throw PdfUnsupported("No generation at $offset")
        p.skipSpace()
        if (!p.startsWith("obj") || (expect != null && num != expect)) throw PdfUnsupported("Other object at $offset")
        p.pos += 3
        val v = p.value()
        if (v !is PdfDict) return v
        p.skipSpace()
        if (!p.startsWith("stream")) return v
        var start = p.pos + 6
        if (start < src.size && src.at(start) == 13) start++
        if (start < src.size && src.at(start) == 10) start++
        val declared = (resolve(v["Length"]) as? PdfRaw)?.int
        if (declared != null && declared >= 0 && start.toLong() + declared <= src.size) {
            val q = PdfParser(src, start + declared)
            q.skipSpace()
            if (q.startsWith("endstream")) return PdfStream(v, start, declared)
        }
        // Wrong or missing length: the data ends at the next "endstream".
        var end = find("endstream", start)
        if (end < 0) throw PdfUnsupported("Open stream")
        if (end > start && src.at(end - 1) == 10) end--
        if (end > start && src.at(end - 1) == 13) end--
        return PdfStream(v, start, end - start)
    }

    private fun find(word: String, from: Int): Int {
        val first = word[0].code
        var i = from
        val last = src.size - word.length
        while (i <= last) {
            if (src.at(i) == first) {
                var k = 1
                while (k < word.length && src.at(i + k) == word[k].code) k++
                if (k == word.length) return i
            }
            i++
        }
        return -1
    }

    // --- Cross-reference data ---

    private fun startXref(): Int {
        val word = "startxref"
        for (i in src.size - word.length downTo maxOf(0, src.size - 4096)) {
            if (src.at(i) == 's'.code && PdfParser(src, i).startsWith(word)) {
                return PdfParser(src, i + word.length).intOrNull()?.takeIf { it < src.size } ?: break
            }
        }
        throw PdfUnsupported("No startxref")
    }

    private fun readTables(start: Int) {
        val seen = HashSet<Int>()
        var at: Int? = start
        var first = true
        while (at != null && seen.add(at)) {
            val p = PdfParser(src, at)
            p.skipSpace()
            val t: PdfDict
            if (p.startsWith("xref")) {
                p.pos += 4
                val freed = ArrayList<Int>()
                t = readTable(p, freed)
                resolveDirectInt(t["XRefStm"])?.takeIf { it < src.size && seen.add(it) }?.let { readXrefStream(it) }
                // Hybrid files list objects of the stream as free in the table, so these come last.
                for (num in freed) if (num !in table) table[num] = Entry(-1, -1, 0)
            } else {
                t = readXrefStream(at)
            }
            if (first) { trailer = t; first = false }
            else for (key in listOf("Root", "Info", "ID", "Encrypt")) if (trailer[key] == null) t[key]?.let { trailer[key] = it }
            at = resolveDirectInt(t["Prev"])?.takeIf { it in 1 until src.size }
        }
    }

    private fun resolveDirectInt(o: PdfObj?): Int? = (o as? PdfRaw)?.int

    private fun readTable(p: PdfParser, freed: MutableList<Int>): PdfDict {
        while (true) {
            p.skipSpace()
            if (p.startsWith("trailer")) {
                p.pos += 7
                return p.value() as? PdfDict ?: throw PdfUnsupported("Bad trailer")
            }
            val first = p.intOrNull() ?: throw PdfUnsupported("Bad xref section")
            val count = p.intOrNull() ?: throw PdfUnsupported("Bad xref section")
            for (i in 0 until count) {
                val offset = p.intOrNull() ?: throw PdfUnsupported("Bad xref entry")
                p.intOrNull() ?: throw PdfUnsupported("Bad xref entry")
                p.skipSpace()
                val used = p.startsWith("n")
                if (!used && !p.startsWith("f")) throw PdfUnsupported("Bad xref entry")
                p.pos++
                val num = first + i
                // Offset 0 is how some writers mark unused entries.
                if (!used || offset == 0) freed += num
                else if (num !in table) table[num] = Entry(offset, -1, 0)
            }
        }
    }

    private fun readXrefStream(at: Int): PdfDict {
        val s = indirect(at, null) as? PdfStream ?: throw PdfUnsupported("No xref at $at")
        if ((s.dict["Type"] as? PdfName)?.raw != "XRef") throw PdfUnsupported("No xref at $at")
        compact = true
        val data = decode(s) ?: throw PdfUnsupported("Unreadable xref stream")
        val w = (s.dict["W"] as? PdfArr)?.items?.map { (it as? PdfRaw)?.int ?: 0 } ?: throw PdfUnsupported("Bad xref stream")
        if (w.size < 3 || w.any { it !in 0..8 }) throw PdfUnsupported("Bad xref stream")
        val size = (s.dict["Size"] as? PdfRaw)?.int ?: 0
        val index = (s.dict["Index"] as? PdfArr)?.items?.map { (it as? PdfRaw)?.int ?: 0 } ?: listOf(0, size)
        var i = 0
        fun field(width: Int, default: Long): Long {
            if (width == 0) return default
            var v = 0L
            repeat(width) { v = (v shl 8) or (data[i++].toLong() and 0xFF) }
            return v
        }
        val row = w[0] + w[1] + w[2]
        for (k in 0 until index.size / 2) {
            for (num in index[2 * k] until index[2 * k] + index[2 * k + 1]) {
                if (i + row > data.size) return s.dict
                val type = field(w[0], 1)
                val b = field(w[1], 0)
                val c = field(w[2], 0)
                if (num in table) continue
                table[num] = when (type) {
                    1L -> Entry(b.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), -1, 0)
                    2L -> Entry(-1, b.toInt(), c.toInt())
                    else -> Entry(-1, -1, 0)
                }
            }
        }
        return s.dict
    }

    private fun container(num: Int): Map<Int, PdfObj> = containers.getOrPut(num) {
        val s = load(num) as? PdfStream ?: throw PdfUnsupported("No object stream $num")
        compact = true
        val data = decode(s) ?: throw PdfUnsupported("Unreadable object stream")
        val n = (resolve(s.dict["N"]) as? PdfRaw)?.int ?: throw PdfUnsupported("Bad object stream")
        val first = (resolve(s.dict["First"]) as? PdfRaw)?.int ?: throw PdfUnsupported("Bad object stream")
        val a = ArraySrc(data)
        val head = PdfParser(a, 0, minOf(first, data.size))
        val nums = IntArray(n)
        val offsets = IntArray(n)
        for (k in 0 until n) {
            nums[k] = head.intOrNull() ?: throw PdfUnsupported("Bad object stream")
            offsets[k] = head.intOrNull() ?: throw PdfUnsupported("Bad object stream")
        }
        val out = HashMap<Int, PdfObj>(n * 2)
        for (k in 0 until n) if (first + offsets[k] < data.size) out[nums[k]] = PdfParser(a, first + offsets[k]).value()
        out
    }

    /** Finds every "n g obj" in the file; the last one with a number wins, like the last saved version. */
    private fun rebuild() {
        rebuilt = true
        table.clear()
        containers.clear()
        val streams = ArrayList<Int>()
        var found = PdfDict()
        var i = 0
        val n = src.size
        while (i < n - 3) {
            val c = src.at(i)
            if (c == 'o'.code && src.at(i + 1) == 'b'.code && src.at(i + 2) == 'j'.code) {
                var k = i - 1
                fun back(test: (Int) -> Boolean): Int { val from = k; while (k >= 0 && test(src.at(k))) k--; return from - k }
                back(PdfText::isSpace)
                val gen = back(PdfText::isDigit)
                val gap = back(PdfText::isSpace)
                val digits = back(PdfText::isDigit)
                if (gen in 1..5 && gap > 0 && digits in 1..10) {
                    val num = PdfParser(src, k + 1).intOrNull()
                    if (num != null) { table[num] = Entry(k + 1, -1, 0); streams += num }
                }
                i += 3
            } else if (c == 't'.code && PdfParser(src, i).startsWith("trailer")) {
                val t = runCatching { PdfParser(src, i + 7).value() as? PdfDict }.getOrNull()
                if (t != null) { val old = found; found = t; for ((key, v) in old.map) if (found[key] == null) found[key] = v }
                i += 7
            } else i++
        }
        // Objects inside object streams, and trailers written as cross-reference streams.
        for (num in streams.distinct()) {
            val s = runCatching { load(num) }.getOrNull() ?: continue
            val dict = (s as? PdfStream)?.dict ?: s as? PdfDict ?: continue
            when ((dict["Type"] as? PdfName)?.raw) {
                "XRef" -> for (key in listOf("Root", "Info", "ID", "Encrypt")) dict[key]?.let { if (found[key] == null) found[key] = it }
                "ObjStm" -> runCatching { container(num) }.getOrNull()?.keys?.forEach { k ->
                    if (table[k].let { it == null || it.free }) table[k] = Entry(-1, num, 0)
                }
                "Catalog" -> if (found["Root"] == null) found["Root"] = PdfRef(num)
            }
        }
        trailer = found
    }

    // --- Stream data ---

    fun raw(s: PdfStream): ByteArray {
        var data = src.copy(s.offset, s.offset + s.stored)
        for (w in s.wrappers) data = unwrap(data, w)
        return data
    }

    /**
     * Some writers store binary data as text, which makes it a quarter bigger. Returns [s] with those
     * encodings taken off its filter list.
     */
    fun unwrapped(s: PdfStream): PdfStream {
        val filter = resolve(s.dict["Filter"])
        val names = when (filter) {
            is PdfName -> listOf(filter.raw)
            is PdfArr -> filter.items.map { (resolve(it) as? PdfName)?.raw ?: return s }
            else -> return s
        }
        val wrappers = names.takeWhile { it in TEXT_ENCODINGS }
        if (wrappers.isEmpty()) return s
        val d = s.dict.copy()
        val rest = names.drop(wrappers.size)
        when (rest.size) {
            0 -> d.remove("Filter")
            1 -> d["Filter"] = PdfName(rest[0])
            else -> d["Filter"] = PdfArr(rest.mapTo(ArrayList()) { PdfName(it) })
        }
        val parms = resolve(d["DecodeParms"])
        if (parms is PdfArr) {
            val left = parms.items.drop(wrappers.size)
            when {
                left.size == 1 && rest.size == 1 && (left[0] as? PdfRaw)?.isNull != true -> d["DecodeParms"] = left[0]
                left.size == rest.size && left.any { (it as? PdfRaw)?.isNull != true } -> d["DecodeParms"] = PdfArr(ArrayList(left))
                else -> d.remove("DecodeParms")
            }
        } else if (rest.isEmpty()) d.remove("DecodeParms")
        val probe = PdfStream(d, s.offset, s.stored, 0, wrappers)
        return PdfStream(d, s.offset, s.stored, raw(probe).size, wrappers)
    }

    /** Decoded data for no filter or a single FlateDecode; null for any other filter. */
    fun decode(s: PdfStream): ByteArray? {
        val filter = resolve(s.dict["Filter"])
        val parms = resolve(s.dict["DecodeParms"] ?: s.dict["DP"])
        val name = when (filter) {
            null -> return raw(s)
            is PdfRaw -> if (filter.isNull) return raw(s) else return null
            is PdfName -> filter.raw
            is PdfArr -> when (filter.items.size) {
                0 -> return raw(s)
                1 -> (resolve(filter.items[0]) as? PdfName)?.raw
                else -> null
            }
            else -> null
        }
        if (name != "FlateDecode" && name != "Fl") return null
        val p = (if (parms is PdfArr) resolve(parms.items.firstOrNull()) else parms) as? PdfDict
        val data = inflate(raw(s)) ?: return null
        val predictor = (resolve(p?.get("Predictor")) as? PdfRaw)?.int ?: 1
        if (predictor <= 1) return data
        return unpredict(
            data, predictor,
            (resolve(p?.get("Colors")) as? PdfRaw)?.int ?: 1,
            (resolve(p?.get("BitsPerComponent")) as? PdfRaw)?.int ?: 8,
            (resolve(p?.get("Columns")) as? PdfRaw)?.int ?: 1,
        )
    }

    companion object {
        private val TEXT_ENCODINGS = setOf("ASCII85Decode", "A85", "ASCIIHexDecode", "AHx")

        /** More than any page image needs; stops data made to blow up memory. */
        private const val MAX_INFLATED = 160_000_000

        private fun unwrap(data: ByteArray, encoding: String): ByteArray {
            val out = ByteArrayOutputStream(data.size)
            if (encoding == "ASCIIHexDecode" || encoding == "AHx") {
                var high = -1
                for (b in data) {
                    if (b == '>'.code.toByte()) break
                    val v = Character.digit(b.toInt().toChar(), 16)
                    if (v < 0) continue
                    if (high < 0) high = v else { out.write(high * 16 + v); high = -1 }
                }
                if (high >= 0) out.write(high * 16)
                return out.toByteArray()
            }
            var v = 0L
            var n = 0
            var i = 0
            // Optional "<~" in front.
            while (i < data.size && PdfText.isSpace(data[i].toInt())) i++
            if (i + 1 < data.size && data[i] == '<'.code.toByte() && data[i + 1] == '~'.code.toByte()) i += 2
            while (i < data.size) {
                val c = data[i++].toInt()
                if (c == '~'.code) break
                if (c == 'z'.code && n == 0) { repeat(4) { out.write(0) }; continue }
                if (c !in 33..117) continue
                v = v * 85 + (c - 33)
                if (++n == 5) {
                    for (k in 3 downTo 0) out.write((v shr (8 * k)).toInt() and 0xFF)
                    v = 0
                    n = 0
                }
            }
            if (n > 1) {
                for (k in n until 5) v = v * 85 + 84
                for (k in 3 downTo 5 - n) out.write((v shr (8 * k)).toInt() and 0xFF)
            }
            return out.toByteArray()
        }

        fun inflate(data: ByteArray): ByteArray? {
            val inf = Inflater()
            try {
                inf.setInput(data)
                val out = ByteArrayOutputStream(data.size * 3)
                val buf = ByteArray(64 * 1024)
                while (!inf.finished()) {
                    val n = inf.inflate(buf)
                    if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_INFLATED) return null
                }
                return out.toByteArray()
            } catch (e: DataFormatException) {
                return null
            } finally {
                inf.end()
            }
        }

        fun unpredict(data: ByteArray, predictor: Int, colors: Int, bits: Int, columns: Int): ByteArray? {
            if (colors !in 1..32 || bits !in 1..16 || columns < 1) return null
            val bpp = maxOf(1, colors * bits / 8)
            val row = ((colors.toLong() * bits * columns + 7) / 8).toInt()
            if (row <= 0) return null
            if (predictor == 2) {
                if (bits != 8) return null
                for (start in 0..data.size - row step row) for (x in bpp until row) {
                    data[start + x] = (data[start + x] + data[start + x - bpp]).toByte()
                }
                return data
            }
            val rows = data.size / (row + 1)
            val out = ByteArray(rows * row)
            for (y in 0 until rows) {
                val type = data[y * (row + 1)].toInt()
                val from = y * (row + 1) + 1
                val to = y * row
                for (x in 0 until row) {
                    val v = data[from + x].toInt() and 0xFF
                    val a = if (x >= bpp) out[to + x - bpp].toInt() and 0xFF else 0
                    val b = if (y > 0) out[to + x - row].toInt() and 0xFF else 0
                    val c = if (x >= bpp && y > 0) out[to + x - row - bpp].toInt() and 0xFF else 0
                    out[to + x] = when (type) {
                        0 -> v
                        1 -> v + a
                        2 -> v + b
                        3 -> v + (a + b) / 2
                        4 -> {
                            val e = a + b - c
                            val pa = kotlin.math.abs(e - a)
                            val pb = kotlin.math.abs(e - b)
                            val pc = kotlin.math.abs(e - c)
                            v + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                        }
                        else -> return null
                    }.toByte()
                }
            }
            return out
        }
    }
}
