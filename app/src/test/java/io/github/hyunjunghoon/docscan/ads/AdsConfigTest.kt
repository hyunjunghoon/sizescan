package io.github.hyunjunghoon.docscan.ads

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.RequestConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AdsConfigTest {
    @Test
    fun adContentIsLimitedToGeneralAudiences() {
        assertEquals(
            RequestConfiguration.MAX_AD_CONTENT_RATING_G,
            Ads.requestConfiguration().maxAdContentRating,
        )
    }

    @Test
    fun under13IsChildDirectedWithGeneralAudienceAds() {
        val config = Ads.requestConfiguration(AgeBand.UNDER_13)
        assertEquals(RequestConfiguration.TAG_FOR_CHILD_DIRECTED_TREATMENT_TRUE, config.tagForChildDirectedTreatment)
        assertEquals(RequestConfiguration.MAX_AD_CONTENT_RATING_G, config.maxAdContentRating)
        assertEquals("1", Ads.adRequest(AgeBand.UNDER_13).getNetworkExtrasBundle(AdMobAdapter::class.java)?.getString("npa"))
    }

    @Test
    fun teenIsUnderAgeOfConsentWithoutPersonalizedAds() {
        val config = Ads.requestConfiguration(AgeBand.TEEN)
        assertEquals(RequestConfiguration.TAG_FOR_UNDER_AGE_OF_CONSENT_TRUE, config.tagForUnderAgeOfConsent)
        assertEquals(RequestConfiguration.MAX_AD_CONTENT_RATING_G, config.maxAdContentRating)
        assertEquals("1", Ads.adRequest(AgeBand.TEEN).getNetworkExtrasBundle(AdMobAdapter::class.java)?.getString("npa"))
    }

    @Test
    fun adultOrUnknownIsUnchanged() {
        val config = Ads.requestConfiguration(AgeBand.ADULT_OR_UNKNOWN)
        assertEquals(RequestConfiguration.TAG_FOR_CHILD_DIRECTED_TREATMENT_UNSPECIFIED, config.tagForChildDirectedTreatment)
        assertEquals(RequestConfiguration.TAG_FOR_UNDER_AGE_OF_CONSENT_UNSPECIFIED, config.tagForUnderAgeOfConsent)
        assertNull(Ads.adRequest(AgeBand.ADULT_OR_UNKNOWN).getNetworkExtrasBundle(AdMobAdapter::class.java)?.getString("npa"))
    }
}
