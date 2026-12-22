package io.github.hyunjunghoon.docscan.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Every translation has every string, and the same %1$s / %d placeholders as English. */
class TranslationsTest {
    private val res = File("src/main/res")
    private val placeholder = Regex("""%\d\$[sd]|%d""")

    private fun strings(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) }
            .filter { it.attributes.getNamedItem("translatable")?.nodeValue != "false" }
            .associate { it.attributes.getNamedItem("name").nodeValue to it.textContent }
    }

    private fun marks(text: String) = placeholder.findAll(text).map { it.value }.sorted().toList()

    @Test
    fun allLanguagesMatchEnglish() {
        val base = strings(File(res, "values/strings.xml"))
        val dirs = res.listFiles { f -> f.isDirectory && f.name.startsWith("values-") && File(f, "strings.xml").exists() }!!
        assertTrue("expected 28 translations, found ${dirs.size}", dirs.size >= 28)
        for (dir in dirs) {
            val tr = strings(File(dir, "strings.xml"))
            assertEquals("${dir.name}: missing or extra strings", base.keys, tr.keys)
            for ((key, text) in base) {
                assertEquals("${dir.name}/$key placeholders", marks(text), marks(tr.getValue(key)))
            }
        }
    }
}
