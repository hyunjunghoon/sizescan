package io.github.hyunjunghoon.docscan.data

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.Properties
import java.util.UUID

data class Doc(
    val id: String,
    val name: String,
    val createdAt: Long,
    val pages: List<File>,
    /** Changes when any page is rotated or moved, so the UI redraws pages whose file names stayed the same. */
    val stamp: Long = 0,
    /** The PDF the document was made from. Gone once a page was added, deleted, rotated or moved. */
    val source: File? = null,
    /** Size of the files the pages were made from; null when unknown. */
    val originalBytes: Long? = null,
)

/** Documents live in app-private storage: files/docs/<id>/meta.properties + p0001.jpg... (+ source.pdf) */
class DocRepository(private val context: Context) {
    private val root = File(context.filesDir, "docs").apply { mkdirs() }

    fun list(): List<Doc> {
        val docs = root.listFiles()?.mapNotNull { load(it) } ?: return emptyList()
        // A document with no pages is left over from an interrupted import. Recent ones may still be
        // importing (a long PDF, or files shared in while the list loads), so only old ones are removed.
        val stale = System.currentTimeMillis() - STALE_EMPTY_MS
        docs.filter { it.pages.isEmpty() && it.createdAt < stale }.forEach { delete(it.id) }
        return docs.filter { it.pages.isNotEmpty() }.sortedByDescending { it.createdAt }
    }

    fun get(id: String): Doc? = load(File(root, id))

    fun create(name: String): String {
        val id = UUID.randomUUID().toString()
        val dir = File(root, id).apply { mkdirs() }
        editMeta(dir) {
            setProperty(NAME, name)
            setProperty(CREATED, System.currentTimeMillis().toString())
        }
        return id
    }

    /** Adds images as pages. Returns how many could not be imported. */
    fun addPages(id: String, uris: List<Uri>, fromScanner: Boolean): Int {
        val dir = File(root, id)
        val before = pageFiles(dir)
        var next = (before.maxOfOrNull { it.name.substring(1, 5).toIntOrNull() ?: 0 } ?: 0) + 1
        var failed = 0
        var added: Long? = 0
        if (uris.isNotEmpty()) dropSource(dir)
        for (uri in uris) {
            val out = File(dir, String.format(Locale.ROOT, "p%04d.jpg", next))
            val ok = runCatching {
                if (fromScanner) {
                    // Scanner output is already an upright JPEG.
                    context.contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
                } else {
                    Images.normalizeToJpeg(context, uri, out)
                }
            }.onFailure { Log.w("SizeScan", "Page import failed", it) }.isSuccess
            if (ok) {
                next++
                val size = if (fromScanner) out.length() else sizeOf(uri)
                added = added?.let { sum -> size?.let { sum + it } }
            } else { out.delete(); failed++ }
        }
        if (failed < uris.size) addOriginal(dir, added, fresh = before.isEmpty())
        return failed
    }

    /**
     * Adds every page of a PDF as page images (up to [PdfPages.MAX_PAGES]). Returns the PDF's page count.
     * A new document also keeps the PDF itself, so it can be exported with its text.
     * On failure the pages written so far are removed and the exception is rethrown.
     */
    fun addPdf(id: String, uri: Uri): Int {
        val dir = File(root, id)
        val before = pageFiles(dir)
        val first = (before.maxOfOrNull { it.name.substring(1, 5).toIntOrNull() ?: 0 } ?: 0) + 1
        val copy = File(dir, "import.tmp")
        val written = mutableListOf<File>()
        try {
            // A copy, because some apps hand out streams that can't be read twice.
            (context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open")).use { input ->
                copy.outputStream().use { input.copyTo(it) }
            }
            val total = PdfPages.render(copy) { i ->
                File(dir, String.format(Locale.ROOT, "p%04d.jpg", first + i)).also { written += it }
            }
            val whole = total <= PdfPages.MAX_PAGES
            addOriginal(dir, copy.length().takeIf { whole }, fresh = before.isEmpty())
            if (before.isEmpty() && whole && copy.renameTo(File(dir, SOURCE))) {
                editMeta(dir) { setProperty(SOURCE_PAGES, total.toString()) }
            } else dropSource(dir)
            return total
        } catch (e: Throwable) {
            written.forEach { it.delete() }
            throw e
        } finally {
            copy.delete()
        }
    }

    fun rename(id: String, name: String) {
        if (get(id) == null) return
        editMeta(File(root, id)) { setProperty(NAME, name) }
    }

    fun delete(id: String) {
        File(root, id).deleteRecursively()
    }

    /** Deletes one page; deletes the whole document when it was the last page. */
    fun deletePage(id: String, page: File) {
        if (page.parentFile?.name != id) return
        val dir = File(root, id)
        dropSource(dir)
        // How much of the original size this page was is not known.
        editMeta(dir) { remove(ORIGINAL) }
        page.delete()
        if (pageFiles(dir).isEmpty()) delete(id)
    }

    /** Rotates one page 90° clockwise. */
    fun rotatePage(id: String, page: File) {
        if (page.parentFile?.name != id || !page.exists()) return
        dropSource(File(root, id))
        val tmp = File(page.parentFile, page.name + ".tmp")
        Images.rotateJpeg(page, tmp)
        if (!tmp.renameTo(page)) { tmp.delete(); return }
        page.setLastModified(System.currentTimeMillis())
    }

    /** Swaps [page] with its neighbour ([by] = -1 earlier, +1 later). Page order is file name order. */
    fun movePage(id: String, page: File, by: Int) {
        if (page.parentFile?.name != id) return
        val pages = pageFiles(File(root, id))
        val i = pages.indexOfFirst { it.name == page.name }
        val j = i + by
        if (i < 0 || j !in pages.indices) return
        dropSource(File(root, id))
        val a = pages[i]
        val b = pages[j]
        val tmp = File(a.parentFile, a.name + ".swap")
        if (!a.renameTo(tmp)) return
        if (!b.renameTo(a)) { tmp.renameTo(a); return }
        tmp.renameTo(b)
        // New timestamps so cached thumbnails (keyed by path + time) aren't reused for the swapped content.
        val now = System.currentTimeMillis()
        a.setLastModified(now)
        b.setLastModified(now + 1)
    }

    /** Forgets the PDF because the pages no longer match it. */
    private fun dropSource(dir: File) {
        File(dir, SOURCE).delete()
    }

    /** Adds [bytes] to the size of the document's originals; once a part is unknown, the total is too. */
    private fun addOriginal(dir: File, bytes: Long?, fresh: Boolean) = editMeta(dir) {
        val old = if (fresh) 0L else getProperty(ORIGINAL)?.toLongOrNull()
        if (old == null || bytes == null) remove(ORIGINAL) else setProperty(ORIGINAL, (old + bytes).toString())
    }

    private fun sizeOf(uri: Uri): Long? = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
    }.getOrNull()?.takeIf { it > 0 }

    private fun pageFiles(dir: File): List<File> =
        dir.listFiles { f -> f.name.matches(PAGE_NAME) }?.sortedBy { it.name } ?: emptyList()

    private fun load(dir: File): Doc? {
        if (!dir.isDirectory || !File(dir, META).exists()) return null
        val p = readMeta(dir)
        val pages = pageFiles(dir)
        return Doc(
            id = dir.name,
            name = p.getProperty(NAME).orEmpty(),
            createdAt = p.getProperty(CREATED)?.toLongOrNull() ?: dir.lastModified(),
            pages = pages,
            // The count guards against an import that was cut off halfway.
            source = File(dir, SOURCE).takeIf { it.isFile && p.getProperty(SOURCE_PAGES) == pages.size.toString() },
            originalBytes = p.getProperty(ORIGINAL)?.toLongOrNull(),
        ).let { it.copy(stamp = it.pages.sumOf { f -> f.lastModified() }) }
    }

    private fun readMeta(dir: File) = Properties().apply {
        File(dir, META).takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }

    /** Replaces the file in one step, so it is never half written. Does nothing once the document is deleted. */
    private fun editMeta(dir: File, change: Properties.() -> Unit) {
        val next = File(dir, "$META.tmp")
        try {
            val p = readMeta(dir).apply(change)
            next.outputStream().use { p.store(it, null) }
            next.renameTo(File(dir, META))
        } catch (e: IOException) {
            Log.w("SizeScan", "Document details not saved", e)
        }
    }

    companion object {
        private const val META = "meta.properties"
        private const val SOURCE = "source.pdf"
        private const val SOURCE_PAGES = "source.pages"
        private const val NAME = "name"
        private const val CREATED = "created"
        private const val ORIGINAL = "original"
        internal const val STALE_EMPTY_MS = 60 * 60 * 1000L
        private val PAGE_NAME = Regex("p\\d{4}\\.jpg")
    }
}
