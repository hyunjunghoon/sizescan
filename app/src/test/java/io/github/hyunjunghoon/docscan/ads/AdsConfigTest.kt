package io.github.hyunjunghoon.docscan.ads

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.RequestConfiguration
import io.github.hyunjunghoon.docscan.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /** Destroying a banner before its request is answered makes the ads library keep it and its screen forever. */
    @Test
    fun bannerIsDestroyedOnceAfterItsAnswer() {
        var destroyed = 0
        fun banner(): BannerEnd {
            destroyed = 0
            return BannerEnd { destroyed++ }
        }

        banner().run {
            closed()
            assertEquals("left before the ad came", 0, destroyed)
            answered()
            assertEquals(1, destroyed)
            answered()
            assertEquals("only once", 1, destroyed)
        }
        banner().run {
            answered()
            answered() // The library may load a new ad into the same banner.
            assertEquals("still on screen", 0, destroyed)
            closed()
            assertEquals(1, destroyed)
        }
    }

    /** Google: a loaded ad expires after an hour. It is replaced a little earlier and handed out only once. */
    @Test
    fun fullScreenAdIsReplacedWhenItIsTooOld() {
        var now = 1_000L
        val ads = FreshAd<String> { now }
        assertNull(ads.peek())
        assertFalse("nothing loaded yet", ads.tooOld)

        ads.put("first")
        now += FreshAd.MAX_AGE_MS - 1
        assertEquals("first", ads.peek())
        now += 1
        assertTrue(ads.tooOld)
        assertNull(ads.take())
        assertFalse("already dropped", ads.tooOld)

        ads.put("second")
        assertEquals("second", ads.take())
        assertNull("shown once", ads.take())
        assertTrue(FreshAd.MAX_AGE_MS < 60 * 60_000L)
    }

    /** Robots of the pre-launch report get Google's demo ads; people's phones are not affected. */
    @Test
    fun googleTestDevicesGetDemoAds() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(Ads.isTestLab(context))
        assertEquals("real", Ads.unit(context, "real", "demo"))
        Settings.System.putString(context.contentResolver, "firebase.test.lab", "true")
        assertTrue(Ads.isTestLab(context))
        assertEquals("demo", Ads.unit(context, "real", "demo"))
        for (id in listOf(BuildConfig.AD_DEMO_BANNER_ID, BuildConfig.AD_DEMO_INTERSTITIAL_ID)) {
            assertTrue(id, id.startsWith("ca-app-pub-3940256099942544/"))
        }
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
