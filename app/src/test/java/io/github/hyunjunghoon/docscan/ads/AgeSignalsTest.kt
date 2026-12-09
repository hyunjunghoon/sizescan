package io.github.hyunjunghoon.docscan.ads

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.play.agesignals.AgeSignalsAccessResult
import com.google.android.play.agesignals.AgeSignalsException
import com.google.android.play.agesignals.AgeSignalsResult
import com.google.android.play.agesignals.model.AgeRangeSource
import com.google.android.play.agesignals.model.AgeSignalsErrorCode
import com.google.android.play.agesignals.model.AgeSignalsStatus
import com.google.android.play.agesignals.testing.FakeAgeSignalsManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AgeSignalsTest {

    @Test
    fun bandsFollowTheLowerBound() {
        assertEquals(AgeBand.ADULT_OR_UNKNOWN, AgeSignals.bandFor(null))
        assertEquals(AgeBand.UNDER_13, AgeSignals.bandFor(0))
        assertEquals(AgeBand.TEEN, AgeSignals.bandFor(13))
        assertEquals(AgeBand.TEEN, AgeSignals.bandFor(16))
        assertEquals(AgeBand.ADULT_OR_UNKNOWN, AgeSignals.bandFor(18))
    }

    @Test
    fun under13WhenPlaySharesZeroToTwelve() {
        assertEquals(listOf(AgeBand.UNDER_13), resolveWith(shared(), minor(0, 12)))
    }

    @Test
    fun teenWhenPlaySharesThirteenToFifteen() {
        assertEquals(listOf(AgeBand.TEEN), resolveWith(shared(), minor(13, 15)))
    }

    @Test
    fun teenWhenPlaySharesSixteenToSeventeen() {
        assertEquals(listOf(AgeBand.TEEN), resolveWith(shared(), minor(16, 17)))
    }

    @Test
    fun adultStaysAsBefore() {
        val adult = AgeSignalsResult.builder().setAgeRangeSource(AgeRangeSource.TIER_D).setAgeLower(18).build()
        assertEquals(listOf(AgeBand.ADULT_OR_UNKNOWN), resolveWith(shared(), adult))
    }

    @Test
    fun notSharedStaysAsBefore() {
        val notShared = AgeSignalsAccessResult.builder().setAgeSignalsStatus(AgeSignalsStatus.NOT_SHARED).build()
        assertEquals(listOf(AgeBand.ADULT_OR_UNKNOWN), resolveWith(notShared, null))
    }

    @Test
    fun errorStaysAsBefore() {
        val manager = FakeAgeSignalsManager()
        manager.setNextAgeSignalsAccessResult(shared())
        manager.setNextAgeSignalsException(AgeSignalsException(AgeSignalsErrorCode.NETWORK_ERROR))
        assertEquals(listOf(AgeBand.ADULT_OR_UNKNOWN), run(manager))
    }

    private fun shared() = AgeSignalsAccessResult.builder().setAgeSignalsStatus(AgeSignalsStatus.SHARED).build()

    private fun minor(lower: Int, upper: Int) = AgeSignalsResult.builder()
        .setAgeRangeSource(AgeRangeSource.TIER_B)
        .setAgeLower(lower)
        .setAgeUpper(upper)
        .build()

    private fun resolveWith(access: AgeSignalsAccessResult, result: AgeSignalsResult?): List<AgeBand> {
        val manager = FakeAgeSignalsManager()
        manager.setNextAgeSignalsAccessResult(access)
        if (result != null) manager.setNextAgeSignalsResult(result)
        return run(manager)
    }

    // Collects every callback so the test also proves onBand is called exactly once.
    private fun run(manager: FakeAgeSignalsManager): List<AgeBand> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val bands = mutableListOf<AgeBand>()
        AgeSignals.resolve(activity, manager) { bands += it }
        repeat(3) { shadowOf(Looper.getMainLooper()).idle() }
        return bands
    }
}
