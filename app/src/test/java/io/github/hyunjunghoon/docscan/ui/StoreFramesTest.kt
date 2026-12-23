package io.github.hyunjunghoon.docscan.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.hyunjunghoon.docscan.data.Doc
import io.github.hyunjunghoon.docscan.data.ExportFormat
import io.github.hyunjunghoon.docscan.data.ExportResult
import io.github.hyunjunghoon.docscan.data.PdfOutcome
import io.github.hyunjunghoon.docscan.data.ThumbCache
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.sin

/** App screens for the Play listing (1.2.0), with sample documents drawn here. Sizes shown are measured ones. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h780dp-xxhdpi")
open class StoreFramesTest {
    @get:Rule
    val compose = createComposeRule()

    protected open val prefix = ""
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val dir by lazy { File(context.cacheDir, "frames").apply { mkdirs() } }

    private fun paint(size: Float, color: Int = Color.rgb(40, 44, 52), bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun save(name: String, w: Int = 900, h: Int = 1250, draw: Canvas.() -> Unit): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(Color.WHITE); draw() }
        return File(dir, name).also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
    }

    private val filler = listOf(
        "I declare that the details given above are true and complete.",
        "Supporting documents are attached to this form as listed below.",
        "Changes after submission must be reported within thirty days.",
        "Incomplete forms are returned to the applicant without review.",
        "Keep a copy of this page and the reference number for enquiries.",
        "Each document is checked against the original at the counter.",
    )

    /** First page of a form: title band, photo box, fields, paragraph, signature line. */
    private fun form(name: String, title: String, accent: Int, fields: List<Pair<String, String>>) = save(name) {
        drawRect(0f, 0f, 900f, 118f, Paint().apply { color = accent })
        drawText(title, 60f, 76f, paint(44f, Color.WHITE, true))
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.rgb(150, 156, 168) }
        drawRect(640f, 165f, 840f, 415f, Paint().apply { color = Color.rgb(222, 230, 242) })
        val skin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(120, 138, 168) }
        drawCircle(740f, 260f, 48f, skin)
        drawArc(645f, 325f, 835f, 510f, 180f, 180f, true, skin)
        drawRect(640f, 413f, 840f, 520f, Paint().apply { color = Color.WHITE })
        drawRect(640f, 165f, 840f, 415f, box)
        fields.forEachIndexed { i, (k, v) ->
            val y = 205f + i * 76f
            drawText(k, 60f, y, paint(22f, Color.rgb(110, 116, 128)))
            drawText(v, 60f, y + 34f, paint(29f, bold = true))
            drawLine(60f, y + 46f, if (i < 4) 600f else 840f, y + 46f, box)
        }
        repeat(9) { l -> drawText(filler[l % filler.size], 60f, 720f + l * 40f, paint(25f)) }
        drawText("Signature", 60f, 1185f, paint(22f, Color.rgb(110, 116, 128)))
        drawLine(180f, 1188f, 520f, 1188f, box)
        ink(200f, 1165f, 280f, 6f)
        drawText("Page 1", 770f, 1195f, paint(22f, Color.rgb(110, 116, 128)))
    }

    private fun Canvas.ink(x: Float, y: Float, width: Float, stroke: Float) {
        val p = Path()
        for (i in 0..160) {
            val t = i / 160f
            val px = x + width * t + width * 0.03f * sin(t * 38f)
            val py = y + width * 0.13f * sin(t * 23f) * (1 - t * .6f) + width * 0.03f * sin(t * 71f)
            if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
        }
        drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; color = Color.rgb(28, 42, 120) })
    }

    /** Following pages: heading, text, a small table or picture. */
    private fun sheet(name: String, heading: String, accent: Int, number: Int, table: Boolean) = save(name) {
        drawText(heading, 60f, 110f, paint(38f, accent, true))
        repeat(9) { l -> drawText(filler[(l + number) % filler.size], 60f, 175f + l * 40f, paint(25f)) }
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f; color = Color.rgb(160, 166, 178) }
        if (table) {
            drawRect(60f, 560f, 840f, 610f, Paint().apply { color = accent; alpha = 40 })
            for (r in 0..8) {
                drawLine(60f, 560f + r * 50f, 840f, 560f + r * 50f, box)
                if (r in 0..7) listOf("Item ${r + 1}", "${2 * r + 3}", "${(r + 2) * 145}.00").forEachIndexed { c, t -> drawText(if (r == 0) listOf("Description", "Qty", "Amount")[c] else t, 76f + c * 290f, 594f + r * 50f, paint(23f, bold = r == 0)) }
            }
            for (c in listOf(60f, 350f, 640f, 840f)) drawLine(c, 560f, c, 960f, box)
        } else {
            for (y in 0 until 380) drawLine(60f, 560f + y, 840f, 560f + y, Paint().apply { color = Color.rgb(120 + y / 5, 170 + y / 8, 225 - y / 6) })
            drawPath(Path().apply { moveTo(60f, 940f); lineTo(260f, 700f); lineTo(420f, 860f); lineTo(610f, 640f); lineTo(840f, 940f); close() }, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(70, 110, 92) })
            drawCircle(720f, 630f, 34f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 236, 170) })
        }
        repeat(4) { l -> drawText(filler[(l + number + 2) % filler.size], 60f, 1030f + l * 40f, paint(25f)) }
        drawText("Page $number", 770f, 1205f, paint(22f, Color.rgb(110, 116, 128)))
    }

    private val blue = Color.rgb(26, 86, 196)
    private val green = Color.rgb(24, 122, 84)

    private fun application() = Doc("1", "Application form", NOW, listOf(
        form("a1.jpg", "Application form", blue, listOf("Full name" to "Maya Fernandez", "Date of birth" to "14 March 1999", "Address" to "12 Garden Street", "Phone" to "555 0142", "Course applied for" to "Civil engineering, first year", "Reference number" to "AF-2026-00817")),
        sheet("a2.jpg", "Education and experience", blue, 2, table = true),
        sheet("a3.jpg", "Photos of the project", blue, 3, table = false),
        sheet("a4.jpg", "Statement", blue, 4, table = true),
        sheet("a5.jpg", "Site photo", blue, 5, table = false),
        sheet("a6.jpg", "Checklist", blue, 6, table = true),
    ))

    private fun contract() = Doc("2", "Rental contract", NOW - DAY, listOf(
        sheet("b1.jpg", "Rental contract", green, 1, table = true), sheet("b2.jpg", "House rules", green, 2, table = false),
        sheet("b3.jpg", "Inventory", green, 3, table = true),
    ))

    private fun receipts() = Doc("3", "Receipts March", NOW - 4 * DAY, listOf(sheet("c1.jpg", "Receipt 0312", Color.rgb(168, 84, 20), 1, table = true)))

    private fun signature() = Doc("4", "Signature", NOW - 5 * DAY, listOf(save("s1.jpg", 1200, 900) {
        drawColor(Color.rgb(244, 243, 239)); ink(180f, 430f, 820f, 16f); drawLine(200f, 640f, 1010f, 620f, Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 7f; color = Color.rgb(28, 42, 120) })
    }))

    private fun ready(vararg d: Doc) = d.toList().onEach { it.pages.forEach { p -> ThumbCache.get(p) } }

    private fun shot(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent(content)
        compose.waitForIdle()
        Thread.sleep(800)
        compose.waitForIdle()
        captureScreenRoboImage("build/outputs/store/$prefix$name.png")
    }

    @Test
    fun result() {
        val d = ready(application())[0]
        val r = ExportResult(listOf(File("Application form.pdf")), AFTER, 200_000, true, ExportFormat.PDF, null, BEFORE, PdfOutcome.TEXT_KEPT)
        shot("n1_result") { AppTheme(dynamic = false) { DocScreen(d, SnackbarHostState(), {}, {}, {}, {}, {}, {}, {}); ExportResultDialog(r, {}, {}, {}) } }
    }

    @Test
    fun sizes() {
        val d = ready(application())[0]
        shot("n2_sizes") { AppTheme(dynamic = false) { DocScreen(d, SnackbarHostState(), {}, {}, {}, {}, {}, {}, {}); ExportSheet(ExportFormat.PDF, 200, null, {}, { _, _, _ -> }, currentBytes = BEFORE) } }
    }

    @Test
    fun home() {
        val d = ready(application(), contract(), receipts(), signature())
        shot("n3_home") { AppTheme(dynamic = false) { HomeScreen(d, false, SnackbarHostState(), false, {}, {}, {}, {}, {}) } }
    }

    @Test
    fun homeEmpty() = shot("n3_home_empty") { AppTheme(dynamic = false) { HomeScreen(emptyList(), false, SnackbarHostState(), false, {}, {}, {}, {}, {}) } }

    @Test
    fun signature20() {
        val d = ready(signature())[0]
        val r = ExportResult(listOf(File("Signature.jpg")), 19_773, 20_000, true, ExportFormat.JPG, null, SIGNATURE_BEFORE)
        shot("n4_signature") { AppTheme(dynamic = false) { DocScreen(d, SnackbarHostState(), {}, {}, {}, {}, {}, {}, {}); ExportResultDialog(r, {}, {}, {}) } }
    }

    @Test
    fun range() {
        val d = ready(contract())[0]
        shot("n5_range") { AppTheme(dynamic = false) { DocScreen(d, SnackbarHostState(), {}, {}, {}, {}, {}, {}, {}); ExportSheet(ExportFormat.PDF, 200, 50, {}, { _, _, _ -> }, currentBytes = BEFORE) } }
    }

    @Test
    fun document() {
        val d = ready(application())[0]
        shot("n6_document") { AppTheme(dynamic = false) { DocScreen(d, SnackbarHostState(), {}, {}, {}, {}, {}, {}, {}) } }
    }

    @Test
    fun homeDark() {
        val d = ready(application(), contract(), receipts(), signature())
        shot("n7_home_dark") { AppTheme(dynamic = false, mode = ThemeMode.DARK) { HomeScreen(d, false, SnackbarHostState(), false, {}, {}, {}, {}, {}) } }
    }

    @Test
    fun pictures() {
        val d = ready(application())[0]
        val r = ExportResult(listOf(File("Application form.pdf")), 49_200, 50_000, true, ExportFormat.PDF, null, BEFORE, PdfOutcome.PICTURES)
        shot("q_result_pictures") { AppTheme(dynamic = false) { DocScreen(d, SnackbarHostState(), {}, {}, {}, {}, {}, {}, {}); ExportResultDialog(r, {}, {}, {}, onOpen = {}) } }
    }

    private companion object {
        const val DAY = 86_400_000L
        const val NOW = 1_798_000_000_000L

        // A 6-page form with text and photos, fitted under 200 KB with its text kept (lab, 2026-12-23).
        const val BEFORE = 3_590_046L
        const val AFTER = 199_297L

        // A photographed signature, 2400 x 1100 px, fitted under 20 KB.
        const val SIGNATURE_BEFORE = 736161L
    }
}

/** The same screens on a small phone in languages with long words or right-to-left text, for a look at the layout. */
@Config(sdk = [35], qualifiers = "ar-w360dp-h640dp-xhdpi")
class StoreFramesArTest : StoreFramesTest() { override val prefix = "ar_" }

@Config(sdk = [35], qualifiers = "de-w320dp-h568dp-xhdpi")
class StoreFramesDeTest : StoreFramesTest() { override val prefix = "de_" }

@Config(sdk = [35], qualifiers = "ta-w360dp-h640dp-xhdpi")
class StoreFramesTaTest : StoreFramesTest() { override val prefix = "ta_" }

@Config(sdk = [35], qualifiers = "ko-w360dp-h740dp-xhdpi")
class StoreFramesKoTest : StoreFramesTest() { override val prefix = "ko_" }
