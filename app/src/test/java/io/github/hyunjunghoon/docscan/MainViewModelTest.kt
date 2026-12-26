package io.github.hyunjunghoon.docscan

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.hyunjunghoon.docscan.data.ExportFormat
import io.github.hyunjunghoon.docscan.data.ExportResult
import io.github.hyunjunghoon.docscan.data.PdfOutcome
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/** Android may close the app while the system's "save as" screen is in front of it (checked for real by ci/robot.py). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class MainViewModelTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val file = File(app.cacheDir, "exports/form.pdf").apply {
        parentFile!!.mkdirs()
        writeText("%PDF-1.4 a small file")
    }
    private val done = ExportUi.Done(
        ExportResult(listOf(file), file.length(), 200_000, true, ExportFormat.PDF, null, 2_743_469, PdfOutcome.TEXT_KEPT),
        showAd = true,
    )
    private val state = Bundle().apply {
        putString("doc", "abc")
        putBundle("result", done.toBundle())
    }

    /** Through a Parcel, as on the way to the system and back. */
    private fun Bundle.travel(): Bundle {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(this)
            parcel.setDataPosition(0)
            parcel.readBundle(javaClass.classLoader)!!
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun finishedFileCanStillBeSavedAfterTheAppWasClosed() {
        val vm = MainViewModel(app).apply { restore(state.travel()) }
        assertEquals("abc", vm.openDocId.value)
        assertEquals(done, vm.export.value)

        val target = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fform.pdf")
        val saved = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(target, saved)
        vm.saveTo(target)
        val end = System.currentTimeMillis() + 10_000
        while (saved.size() == 0 && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertArrayEquals(file.readBytes(), saved.toByteArray())
    }

    @Test
    fun stateIsWhatRestoreReads() {
        val first = MainViewModel(app).apply { restore(state.travel()) }
        val second = MainViewModel(app).apply { restore(first.state().travel()) }
        assertEquals("abc", second.openDocId.value)
        assertEquals(done, second.export.value)
    }

    /** Photos: several files, no PDF outcome, nothing known about the size before. */
    @Test
    fun missingValuesStayMissing() {
        val photos = done.copy(
            result = done.result.copy(
                files = listOf(file, file), format = ExportFormat.JPG, limitBytes = null, beforeBytes = null, outcome = null,
            ),
            showAd = false,
        )
        assertEquals(photos, ExportUi.Done.from(photos.toBundle().travel()))
    }

    @Test
    fun resultIsForgottenWhenItsFileIsGone() {
        file.delete()
        val vm = MainViewModel(app).apply { restore(state.travel()) }
        assertEquals("the document is still there to make it again", "abc", vm.openDocId.value)
        assertEquals(ExportUi.Hidden, vm.export.value)
    }

    @Test
    fun rotationDoesNotBringOldThingsBack() {
        val vm = MainViewModel(app)
        vm.restore(null)
        vm.openDoc("newer")
        vm.restore(state)
        assertEquals("newer", vm.openDocId.value)
        assertEquals(ExportUi.Hidden, vm.export.value)
    }
}
