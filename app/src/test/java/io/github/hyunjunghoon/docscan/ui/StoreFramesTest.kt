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
import org.junit.Assume.assumeTrue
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

    /** Names of the sample documents: application form, rental contract, receipts, signature. */
    protected open val names = listOf("Application form", "Rental contract", "Receipts March", "Signature")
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

    private fun application() = Doc("1", names[0], NOW, listOf(
        form("a1.jpg", names[0], blue, listOf("Full name" to "Maya Fernandez", "Date of birth" to "14 March 1999", "Address" to "12 Garden Street", "Phone" to "555 0142", "Course applied for" to "Civil engineering, first year", "Reference number" to "AF-2026-00817")),
        sheet("a2.jpg", "Education and experience", blue, 2, table = true),
        sheet("a3.jpg", "Photos of the project", blue, 3, table = false),
        sheet("a4.jpg", "Statement", blue, 4, table = true),
        sheet("a5.jpg", "Site photo", blue, 5, table = false),
        sheet("a6.jpg", "Checklist", blue, 6, table = true),
    ))

    private fun contract() = Doc("2", names[1], NOW - DAY, listOf(
        sheet("b1.jpg", "Rental contract", green, 1, table = true), sheet("b2.jpg", "House rules", green, 2, table = false),
        sheet("b3.jpg", "Inventory", green, 3, table = true),
    ))

    private fun receipts() = Doc("3", names[2], NOW - 4 * DAY, listOf(sheet("c1.jpg", "Receipt 0312", Color.rgb(168, 84, 20), 1, table = true)))

    private fun signature() = Doc("4", names[3], NOW - 5 * DAY, listOf(save("s1.jpg", 1200, 900) {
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
    fun homeEmpty() {
        assumeTrue(prefix.isEmpty())
        shot("n3_home_empty") { AppTheme(dynamic = false) { HomeScreen(emptyList(), false, SnackbarHostState(), false, {}, {}, {}, {}, {}) } }
    }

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
        assumeTrue(prefix.isEmpty())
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
        assumeTrue(prefix.isEmpty())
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

/** The same screens in the languages of the app, for the localized store listings. */
@Config(sdk = [35], qualifiers = "hi-w400dp-h780dp-xxhdpi")
class StoreFramesHiTest : StoreFramesTest() {
    override val prefix = "hi_"
    override val names = listOf("आवेदन पत्र", "किराया अनुबंध", "मार्च की रसीदें", "हस्ताक्षर")
}

@Config(sdk = [35], qualifiers = "in-w400dp-h780dp-xxhdpi")
class StoreFramesInTest : StoreFramesTest() {
    override val prefix = "in_"
    override val names = listOf("Formulir pendaftaran", "Kontrak sewa", "Struk Maret", "Tanda tangan")
}

@Config(sdk = [35], qualifiers = "ko-w400dp-h780dp-xxhdpi")
class StoreFramesKoTest : StoreFramesTest() {
    override val prefix = "ko_"
    override val names = listOf("지원서", "임대 계약서", "3월 영수증", "서명")
}

@Config(sdk = [35], qualifiers = "ja-w400dp-h780dp-xxhdpi")
class StoreFramesJaTest : StoreFramesTest() {
    override val prefix = "ja_"
    override val names = listOf("申請書", "賃貸契約書", "3月の領収書", "署名")
}

@Config(sdk = [35], qualifiers = "es-w400dp-h780dp-xxhdpi")
class StoreFramesEsTest : StoreFramesTest() {
    override val prefix = "es_"
    override val names = listOf("Solicitud", "Contrato de alquiler", "Recibos de marzo", "Firma")
}

@Config(sdk = [35], qualifiers = "pt-rBR-w400dp-h780dp-xxhdpi")
class StoreFramesPtTest : StoreFramesTest() {
    override val prefix = "pt_"
    override val names = listOf("Formulário de inscrição", "Contrato de aluguel", "Recibos de março", "Assinatura")
}

@Config(sdk = [35], qualifiers = "de-w400dp-h780dp-xxhdpi")
class StoreFramesDeTest : StoreFramesTest() {
    override val prefix = "de_"
    override val names = listOf("Antragsformular", "Mietvertrag", "Belege März", "Unterschrift")
}

@Config(sdk = [35], qualifiers = "fr-w400dp-h780dp-xxhdpi")
class StoreFramesFrTest : StoreFramesTest() {
    override val prefix = "fr_"
    override val names = listOf("Formulaire de demande", "Contrat de location", "Reçus de mars", "Signature")
}

@Config(sdk = [35], qualifiers = "zh-rTW-w400dp-h780dp-xxhdpi")
class StoreFramesTwTest : StoreFramesTest() {
    override val prefix = "tw_"
    override val names = listOf("申請表", "租賃契約", "3 月收據", "簽名")
}

@Config(sdk = [35], qualifiers = "tr-w400dp-h780dp-xxhdpi")
class StoreFramesTrTest : StoreFramesTest() {
    override val prefix = "tr_"
    override val names = listOf("Başvuru formu", "Kira sözleşmesi", "Mart fişleri", "İmza")
}

@Config(sdk = [35], qualifiers = "vi-w400dp-h780dp-xxhdpi")
class StoreFramesViTest : StoreFramesTest() {
    override val prefix = "vi_"
    override val names = listOf("Đơn đăng ký", "Hợp đồng thuê nhà", "Biên lai tháng 3", "Chữ ký")
}

@Config(sdk = [35], qualifiers = "th-w400dp-h780dp-xxhdpi")
class StoreFramesThTest : StoreFramesTest() {
    override val prefix = "th_"
    override val names = listOf("แบบฟอร์มใบสมัคร", "สัญญาเช่า", "ใบเสร็จเดือนมีนาคม", "ลายเซ็น")
}

@Config(sdk = [35], qualifiers = "it-w400dp-h780dp-xxhdpi")
class StoreFramesItTest : StoreFramesTest() {
    override val prefix = "it_"
    override val names = listOf("Modulo di domanda", "Contratto di affitto", "Ricevute di marzo", "Firma")
}

@Config(sdk = [35], qualifiers = "pl-w400dp-h780dp-xxhdpi")
class StoreFramesPlTest : StoreFramesTest() {
    override val prefix = "pl_"
    override val names = listOf("Formularz wniosku", "Umowa najmu", "Paragony z marca", "Podpis")
}

@Config(sdk = [35], qualifiers = "ru-w400dp-h780dp-xxhdpi")
class StoreFramesRuTest : StoreFramesTest() {
    override val prefix = "ru_"
    override val names = listOf("Заявление", "Договор аренды", "Чеки за март", "Подпись")
}

@Config(sdk = [35], qualifiers = "ar-w400dp-h780dp-xxhdpi")
class StoreFramesArTest : StoreFramesTest() {
    override val prefix = "ar_"
    override val names = listOf("نموذج الطلب", "عقد الإيجار", "إيصالات مارس", "التوقيع")
}

@Config(sdk = [35], qualifiers = "fa-w400dp-h780dp-xxhdpi")
class StoreFramesFaTest : StoreFramesTest() {
    override val prefix = "fa_"
    override val names = listOf("فرم درخواست", "قرارداد اجاره", "رسیدهای مارس", "امضا")
}

@Config(sdk = [35], qualifiers = "ur-w400dp-h780dp-xxhdpi")
class StoreFramesUrTest : StoreFramesTest() {
    override val prefix = "ur_"
    override val names = listOf("درخواست فارم", "کرایہ نامہ", "مارچ کی رسیدیں", "دستخط")
}

@Config(sdk = [35], qualifiers = "bn-w400dp-h780dp-xxhdpi")
class StoreFramesBnTest : StoreFramesTest() {
    override val prefix = "bn_"
    override val names = listOf("আবেদনপত্র", "ভাড়ার চুক্তি", "মার্চের রসিদ", "স্বাক্ষর")
}

@Config(sdk = [35], qualifiers = "ne-w400dp-h780dp-xxhdpi")
class StoreFramesNeTest : StoreFramesTest() {
    override val prefix = "ne_"
    override val names = listOf("आवेदन फारम", "भाडा सम्झौता", "मार्चका रसिद", "हस्ताक्षर")
}

@Config(sdk = [35], qualifiers = "ms-w400dp-h780dp-xxhdpi")
class StoreFramesMsTest : StoreFramesTest() {
    override val prefix = "ms_"
    override val names = listOf("Borang permohonan", "Kontrak sewa", "Resit Mac", "Tandatangan")
}

@Config(sdk = [35], qualifiers = "sw-w400dp-h780dp-xxhdpi")
class StoreFramesSwTest : StoreFramesTest() {
    override val prefix = "sw_"
    override val names = listOf("Fomu ya maombi", "Mkataba wa kupanga", "Risiti za Machi", "Sahihi")
}

@Config(sdk = [35], qualifiers = "ta-w400dp-h780dp-xxhdpi")
class StoreFramesTaTest : StoreFramesTest() {
    override val prefix = "ta_"
    override val names = listOf("விண்ணப்பப் படிவம்", "வாடகை ஒப்பந்தம்", "மார்ச் ரசீதுகள்", "கையொப்பம்")
}

@Config(sdk = [35], qualifiers = "te-w400dp-h780dp-xxhdpi")
class StoreFramesTeTest : StoreFramesTest() {
    override val prefix = "te_"
    override val names = listOf("దరఖాస్తు ఫారం", "అద్దె ఒప్పందం", "మార్చి రసీదులు", "సంతకం")
}

@Config(sdk = [35], qualifiers = "mr-w400dp-h780dp-xxhdpi")
class StoreFramesMrTest : StoreFramesTest() {
    override val prefix = "mr_"
    override val names = listOf("अर्ज", "भाडे करार", "मार्चच्या पावत्या", "स्वाक्षरी")
}

@Config(sdk = [35], qualifiers = "kn-w400dp-h780dp-xxhdpi")
class StoreFramesKnTest : StoreFramesTest() {
    override val prefix = "kn_"
    override val names = listOf("ಅರ್ಜಿ ನಮೂನೆ", "ಬಾಡಿಗೆ ಒಪ್ಪಂದ", "ಮಾರ್ಚ್ ರಸೀದಿಗಳು", "ಸಹಿ")
}

@Config(sdk = [35], qualifiers = "ml-w400dp-h780dp-xxhdpi")
class StoreFramesMlTest : StoreFramesTest() {
    override val prefix = "ml_"
    override val names = listOf("അപേക്ഷാ ഫോം", "വാടക കരാർ", "മാർച്ച് രസീതുകൾ", "ഒപ്പ്")
}

@Config(sdk = [35], qualifiers = "gu-w400dp-h780dp-xxhdpi")
class StoreFramesGuTest : StoreFramesTest() {
    override val prefix = "gu_"
    override val names = listOf("અરજી ફોર્મ", "ભાડા કરાર", "માર્ચની રસીદો", "સહી")
}
