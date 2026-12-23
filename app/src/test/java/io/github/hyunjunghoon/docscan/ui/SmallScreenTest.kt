package io.github.hyunjunghoon.docscan.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.hyunjunghoon.docscan.R
import io.github.hyunjunghoon.docscan.data.Doc
import io.github.hyunjunghoon.docscan.data.ExportFormat
import io.github.hyunjunghoon.docscan.data.ExportResult
import io.github.hyunjunghoon.docscan.data.PdfOutcome
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** Smallest common phone width with long German labels: every action must stay on screen. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "de-w320dp-h568dp-mdpi")
open class SmallScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int) = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    @Test
    fun resultDialogShowsAllButtons() {
        val result = ExportResult(listOf(File("a.pdf")), 98_000, 100_000, true, ExportFormat.PDF)
        compose.setContent { AppTheme(dynamic = false) { ExportResultDialog(result, {}, {}, {}, onOpen = {}) } }
        listOf(R.string.action_open, R.string.action_save, R.string.action_share, R.string.close).forEach {
            compose.onNodeWithText(str(it)).assertIsDisplayed()
        }
    }

    @Test
    fun resultDialogWithSizeChangeAndNoteShowsAllButtons() {
        val result = ExportResult(listOf(File("a.pdf")), 199_000, 200_000, true, ExportFormat.PDF, null, 3_590_046, PdfOutcome.PICTURES)
        compose.setContent { AppTheme(dynamic = false) { ExportResultDialog(result, {}, {}, {}, onOpen = {}) } }
        compose.onNodeWithText(str(R.string.export_pdf_pictures)).assertExists()
        compose.onNodeWithText(formatSize(3_590_046), substring = true).assertExists()
        val buttons = listOf(R.string.action_open, R.string.action_save, R.string.action_share, R.string.close).map {
            compose.onNodeWithText(str(it)).assertIsDisplayed().getUnclippedBoundsInRoot()
        }
        // None of them may cover another one.
        for (i in buttons.indices) for (k in 0 until i) {
            val a = buttons[i]
            val b = buttons[k]
            assertTrue("$a $b", a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top)
        }
    }

    @Test
    fun docScreenShowsBottomActions() {
        val doc = Doc("1", "Antrag", 0L, emptyList())
        compose.setContent {
            AppTheme(dynamic = false) {
                DocScreen(doc, SnackbarHostState(), {}, {}, {}, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText(str(R.string.action_add_pages)).assertIsDisplayed()
        compose.onNodeWithText(str(R.string.action_export)).assertIsDisplayed()
    }

    @Test
    fun docScreenWithPagesShowsHintAndActions() {
        // Missing file: the thumbnail stays empty, which is all this layout check needs.
        val doc = Doc("1", "Antrag", 0L, listOf(File("missing.jpg")))
        compose.setContent {
            AppTheme(dynamic = false) {
                DocScreen(doc, SnackbarHostState(), {}, {}, {}, {}, {}, {}, {})
            }
        }
        listOf(R.string.page_tap_hint, R.string.action_add_pages, R.string.action_export).forEach {
            compose.onNodeWithText(str(it)).assertIsDisplayed()
        }
    }

    @Test
    fun homeShowsAllImportActions() {
        compose.setContent {
            AppTheme(dynamic = false) {
                HomeScreen(emptyList(), false, SnackbarHostState(), false, {}, {}, {}, {}, {})
            }
        }
        listOf(R.string.action_scan, R.string.action_photos, R.string.action_shrink_pdf).forEach {
            compose.onNodeWithText(str(it)).assertIsDisplayed()
        }
    }

    @Test
    fun exportSheetShowsPresetsAndCreateButton() {
        compose.setContent {
            AppTheme(dynamic = false) { ExportSheet(ExportFormat.PDF, 200, null, {}, { _, _, _ -> }, currentBytes = 3_590_046) }
        }
        compose.waitForIdle()
        compose.onNodeWithText(formatSize(3_590_046), substring = true).assertExists()
        compose.onNodeWithText(str(R.string.presets_label)).assertExists()
        compose.onNodeWithText(str(R.string.preset_signature) + " 10–20 KB").assertExists()
        // Visible without scrolling, or people don't find it.
        compose.onNodeWithText(str(R.string.export_create)).assertIsDisplayed()
    }

    @Test
    fun helpDialogFits() {
        compose.setContent { AppTheme(dynamic = false) { HelpDialog {} } }
        compose.onNodeWithText(str(R.string.ok)).assertIsDisplayed()
    }

    @Test
    fun themeDialogShowsAllChoices() {
        compose.setContent { AppTheme(dynamic = false, mode = ThemeMode.DARK) { ThemeDialog(ThemeMode.DARK, {}, {}) } }
        listOf(R.string.theme_system, R.string.theme_light, R.string.theme_dark, R.string.close).forEach {
            compose.onNodeWithText(str(it)).assertIsDisplayed()
        }
    }
}

/** Same checks with the 1.1.3 languages that have the longest labels, including right-to-left. */
@Config(sdk = [35], qualifiers = "ru-w320dp-h568dp-mdpi")
class SmallScreenRuTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "ar-w320dp-h568dp-mdpi")
class SmallScreenArTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "ur-w320dp-h568dp-mdpi")
class SmallScreenUrTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "ne-w320dp-h568dp-mdpi")
class SmallScreenNeTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "bn-w320dp-h568dp-mdpi")
class SmallScreenBnTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "th-w320dp-h568dp-mdpi")
class SmallScreenThTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "ta-w320dp-h568dp-mdpi")
class SmallScreenTaTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "ml-w320dp-h568dp-mdpi")
class SmallScreenMlTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "te-w320dp-h568dp-mdpi")
class SmallScreenTeTest : SmallScreenTest()

@Config(sdk = [35], qualifiers = "fa-w320dp-h568dp-mdpi")
class SmallScreenFaTest : SmallScreenTest()
