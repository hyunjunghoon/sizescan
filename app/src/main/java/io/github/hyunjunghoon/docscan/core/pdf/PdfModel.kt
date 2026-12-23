package io.github.hyunjunghoon.docscan.core.pdf

import java.io.ByteArrayOutputStream
import java.nio.Buffer
import java.nio.ByteBuffer

/** Random access to PDF bytes. */
internal abstract class Src {
    abstract val size: Int
    abstract fun at(i: Int): Int
    abstract fun copy(from: Int, to: Int): ByteArray
}

internal class ArraySrc(private val a: ByteArray) : Src() {
    override val size get() = a.size
    override fun at(i: Int) = a[i].toInt() and 0xFF
    override fun copy(from: Int, to: Int): ByteArray = a.copyOfRange(from, to)
}

/** Usually a memory-mapped file, so a big PDF never has to fit into the app's heap. */
internal class BufferSrc(private val buf: ByteBuffer) : Src() {
    override val size get() = buf.limit()
    override fun at(i: Int) = buf.get(i).toInt() and 0xFF
    override fun copy(from: Int, to: Int): ByteArray {
        val out = ByteArray(to - from)
        val d = buf.duplicate()
        // Through Buffer: ByteBuffer.position(int) has another signature on older Android versions.
        (d as Buffer).position(from)
        d.get(out)
        return out
    }
}

/** A PDF value. Everything that is only passed through keeps its original spelling. */
internal sealed class PdfObj

/** Numbers, booleans, null and strings: copied to the output unchanged. */
internal class PdfRaw(val bytes: ByteArray) : PdfObj() {
    constructor(s: String) : this(s.toByteArray(Charsets.ISO_8859_1))

    private val text: String get() = String(bytes, Charsets.ISO_8859_1)
    val int: Int? get() = text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt()
    val number: Double? get() = text.toDoubleOrNull()
    val isTrue: Boolean get() = text == "true"
    val isNull: Boolean get() = text == "null"
    val isString: Boolean get() = bytes.isNotEmpty() && (bytes[0] == '('.code.toByte() || bytes[0] == '<'.code.toByte())
}

/** [raw] is the name as written in the file, without the slash. */
internal class PdfName(val raw: String) : PdfObj()

internal class PdfRef(val num: Int) : PdfObj()

internal class PdfArr(val items: MutableList<PdfObj>) : PdfObj()

internal class PdfDict(val map: LinkedHashMap<String, PdfObj> = LinkedHashMap()) : PdfObj() {
    operator fun get(key: String): PdfObj? = map[key]
    operator fun set(key: String, value: PdfObj) { map[key] = value }
    fun remove(key: String) { map.remove(key) }
    fun copy() = PdfDict(LinkedHashMap(map))
}

/**
 * A stream whose data stays in the source file until it is written. [length] is the size of the data without
 * the text encodings named in [wrappers] (ASCII85, hex), which [PdfReader.raw] removes when it reads the data.
 */
internal class PdfStream(
    val dict: PdfDict,
    val offset: Int,
    val stored: Int,
    val length: Int = stored,
    val wrappers: List<String> = emptyList(),
) : PdfObj()

/** The file is not a PDF this reader can handle; callers fall back to rendering the pages. */
internal class PdfUnsupported(message: String) : Exception(message)

internal object PdfText {
    fun isSpace(c: Int) = c == 32 || c == 10 || c == 13 || c == 9 || c == 12 || c == 0
    fun isDelimiter(c: Int) = when (c) {
        '('.code, ')'.code, '<'.code, '>'.code, '['.code, ']'.code, '{'.code, '}'.code, '/'.code, '%'.code -> true
        else -> false
    }
    fun isRegular(c: Int) = !isSpace(c) && !isDelimiter(c)
    fun isDigit(c: Int) = c in 48..57

    /** Writes [o]; [number] maps a source object number to the number in the new file (null = missing object). */
    fun write(o: PdfObj, out: ByteArrayOutputStream, number: (Int) -> Int?) {
        when (o) {
            is PdfRaw -> out.write(o.bytes, 0, o.bytes.size)
            is PdfName -> { out.write('/'.code); ascii(o.raw, out) }
            is PdfRef -> {
                val n = number(o.num)
                if (n == null) ascii("null", out) else ascii("$n 0 R", out)
            }
            is PdfArr -> {
                out.write('['.code)
                o.items.forEachIndexed { i, v -> if (i > 0) out.write(32); write(v, out, number) }
                out.write(']'.code)
            }
            is PdfDict -> {
                ascii("<<", out)
                for ((k, v) in o.map) {
                    out.write('/'.code); ascii(k, out)
                    // Names, arrays, dictionaries and strings start with their own delimiter.
                    if (v is PdfRef || (v is PdfRaw && !v.isString)) out.write(32)
                    write(v, out, number)
                }
                ascii(">>", out)
            }
            is PdfStream -> throw IllegalStateException("Streams are written by PdfWriter")
        }
    }

    fun ascii(s: String, out: ByteArrayOutputStream) {
        for (c in s) out.write(c.code)
    }
}

/** Reads values at [pos] and moves [pos] behind them. */
internal class PdfParser(private val s: Src, var pos: Int, private val end: Int = s.size) {
    fun skipSpace() {
        while (pos < end) {
            val c = s.at(pos)
            if (PdfText.isSpace(c)) pos++
            else if (c == '%'.code) { while (pos < end && s.at(pos) != 10 && s.at(pos) != 13) pos++ }
            else return
        }
    }

    fun startsWith(word: String): Boolean {
        if (pos + word.length > end) return false
        for (i in word.indices) if (s.at(pos + i) != word[i].code) return false
        return true
    }

    fun intOrNull(): Int? {
        skipSpace()
        val start = pos
        var v = 0L
        while (pos < end && PdfText.isDigit(s.at(pos)) && pos - start < 10) { v = v * 10 + (s.at(pos) - 48); pos++ }
        if (pos == start || v > Int.MAX_VALUE) { pos = start; return null }
        return v.toInt()
    }

    fun value(depth: Int = 0): PdfObj {
        if (depth > MAX_DEPTH) throw PdfUnsupported("Nested too deeply")
        skipSpace()
        if (pos >= end) throw PdfUnsupported("Unexpected end")
        val c = s.at(pos)
        return when {
            c == '/'.code -> name()
            c == '['.code -> {
                pos++
                val items = ArrayList<PdfObj>()
                while (true) {
                    skipSpace()
                    if (pos >= end) throw PdfUnsupported("Open array")
                    if (s.at(pos) == ']'.code) { pos++; break }
                    items += value(depth + 1)
                }
                PdfArr(items)
            }
            c == '<'.code && pos + 1 < end && s.at(pos + 1) == '<'.code -> {
                pos += 2
                val d = PdfDict()
                while (true) {
                    skipSpace()
                    if (pos + 1 >= end) throw PdfUnsupported("Open dictionary")
                    if (s.at(pos) == '>'.code && s.at(pos + 1) == '>'.code) { pos += 2; break }
                    if (s.at(pos) != '/'.code) throw PdfUnsupported("Bad dictionary key")
                    val key = name().raw
                    d[key] = value(depth + 1)
                }
                d
            }
            c == '<'.code -> {
                val start = pos
                while (pos < end && s.at(pos) != '>'.code) pos++
                if (pos >= end) throw PdfUnsupported("Open hex string")
                pos++
                PdfRaw(s.copy(start, pos))
            }
            c == '('.code -> {
                val start = pos
                var open = 0
                while (pos < end) {
                    val b = s.at(pos)
                    if (b == '\\'.code) { pos += 2; continue }
                    if (b == '('.code) open++
                    if (b == ')'.code) { open--; if (open == 0) break }
                    pos++
                }
                if (pos >= end) throw PdfUnsupported("Open string")
                pos++
                PdfRaw(s.copy(start, pos))
            }
            PdfText.isDigit(c) -> reference() ?: word()
            else -> word()
        }
    }

    private fun name(): PdfName {
        val start = ++pos
        while (pos < end && PdfText.isRegular(s.at(pos))) pos++
        return PdfName(String(s.copy(start, pos), Charsets.ISO_8859_1))
    }

    /** "12 0 R", or null with [pos] unchanged. */
    private fun reference(): PdfRef? {
        val start = pos
        val num = intOrNull()
        if (num != null && pos < end && PdfText.isSpace(s.at(pos))) {
            val gen = intOrNull()
            if (gen != null) {
                skipSpace()
                if (pos < end && s.at(pos) == 'R'.code && (pos + 1 >= end || !PdfText.isRegular(s.at(pos + 1)))) {
                    pos++
                    return PdfRef(num)
                }
            }
        }
        pos = start
        return null
    }

    private fun word(): PdfRaw {
        val start = pos
        while (pos < end && PdfText.isRegular(s.at(pos))) pos++
        if (pos == start) throw PdfUnsupported("Unexpected character")
        val w = s.copy(start, pos)
        val first = w[0].toInt()
        val ok = first in 48..57 || first == '-'.code || first == '+'.code || first == '.'.code ||
            String(w, Charsets.ISO_8859_1).let { it == "true" || it == "false" || it == "null" }
        if (!ok) throw PdfUnsupported("Unexpected word")
        return PdfRaw(w)
    }

    private companion object { const val MAX_DEPTH = 200 }
}
