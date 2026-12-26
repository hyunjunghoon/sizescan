package io.github.hyunjunghoon.docscan.ads

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import io.github.hyunjunghoon.docscan.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Consent (UMP) first, then AdMob. Ads are only requested after consent allows it.
 * Placement: one banner on the home screen and an interstitial after a finished export,
 * never in the middle of scanning or editing.
 */
object Ads {
    private const val MIN_INTERSTITIAL_GAP_MS = 120_000L
    // Wait this long for the Play age answer before starting ads with the default settings.
    private const val AGE_WAIT_MS = 5_000L
    private val started = AtomicBoolean(false)
    private val ageKnown = AtomicBoolean(false)
    @Volatile private var band = AgeBand.ADULT_OR_UNKNOWN
    private var pendingContext: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready
    private val _privacyRequired = MutableStateFlow(false)
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyRequired

    private val interstitial = FreshAd<InterstitialAd>()
    private var loading = false
    private var lastShownAt = 0L

    fun gatherConsent(activity: Activity) {
        val info = UserMessagingPlatform.getConsentInformation(activity)
        info.requestConsentInfoUpdate(
            activity,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                    updatePrivacy(info)
                    if (info.canRequestAds()) start(activity.applicationContext)
                }
            },
            { if (info.canRequestAds()) start(activity.applicationContext) },
        )
        // Consent from a previous session is enough to start right away.
        if (info.canRequestAds()) start(activity.applicationContext)
    }

    fun showPrivacyOptions(activity: Activity) {
        UserMessagingPlatform.showPrivacyOptionsForm(activity) {}
    }

    private fun updatePrivacy(info: ConsentInformation) {
        _privacyRequired.value =
            info.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
    }

    // General audiences only for everyone (stricter than the T limit asked for teens).
    // Under 13: child-directed. 13 to 17: under the age of consent. Both get non-personalized ads.
    internal fun requestConfiguration(band: AgeBand = AgeBand.ADULT_OR_UNKNOWN): RequestConfiguration {
        val builder = RequestConfiguration.Builder()
            .setMaxAdContentRating(RequestConfiguration.MAX_AD_CONTENT_RATING_G)
        when (band) {
            AgeBand.UNDER_13 ->
                builder.setTagForChildDirectedTreatment(RequestConfiguration.TAG_FOR_CHILD_DIRECTED_TREATMENT_TRUE)
            AgeBand.TEEN ->
                builder.setTagForUnderAgeOfConsent(RequestConfiguration.TAG_FOR_UNDER_AGE_OF_CONSENT_TRUE)
            AgeBand.ADULT_OR_UNKNOWN -> Unit
        }
        return builder.build()
    }

    internal fun adRequest(band: AgeBand = this.band): AdRequest {
        val builder = AdRequest.Builder()
        if (band != AgeBand.ADULT_OR_UNKNOWN) {
            builder.addNetworkExtrasBundle(AdMobAdapter::class.java, Bundle().apply { putString("npa", "1") })
        }
        return builder.build()
    }

    /** Called once with the Play age band (or ADULT_OR_UNKNOWN when there is no answer). */
    fun onAgeBand(band: AgeBand) {
        this.band = band
        MobileAds.setRequestConfiguration(requestConfiguration(band))
        if (ageKnown.compareAndSet(false, true)) launchPending()
    }

    /**
     * Google's own test devices (Play's pre-launch report, Firebase Test Lab) tap everything on the screen.
     * Test Lab documents this setting for telling them apart.
     */
    internal fun isTestLab(context: Context): Boolean =
        runCatching { Settings.System.getString(context.contentResolver, "firebase.test.lab") }.getOrNull() == "true"

    /**
     * The ad unit to ask for. Test devices get Google's demo unit: the same ads in the same places as on
     * people's phones, but a robot's taps never count as clicks on real ones.
     */
    internal fun unit(context: Context, real: String, demo: String): String = if (isTestLab(context)) demo else real

    private fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        if (ageKnown.get()) {
            launch(context.applicationContext)
        } else {
            pendingContext = context.applicationContext
            main.postDelayed({ launchPending() }, AGE_WAIT_MS)
        }
    }

    private fun launchPending() {
        val context = pendingContext ?: return
        pendingContext = null
        launch(context)
    }

    private fun launch(context: Context) {
        MobileAds.setRequestConfiguration(requestConfiguration(band))
        Thread {
            MobileAds.initialize(context) {
                main.post {
                    _ready.value = true
                    preloadInterstitial(context)
                }
            }
        }.start()
    }

    private fun preloadInterstitial(context: Context) {
        if (!_ready.value || loading || interstitial.peek() != null) return
        loading = true
        InterstitialAd.load(
            context,
            unit(context, BuildConfig.AD_INTERSTITIAL_ID, BuildConfig.AD_DEMO_INTERSTITIAL_ID),
            adRequest(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    interstitial.put(ad)
                    loading = false
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    loading = false
                }
            },
        )
    }

    /** The app is on the screen again: a full-screen ad that grew too old meanwhile makes way for a new one. */
    fun onScreen(context: Context) {
        if (interstitial.tooOld) preloadInterstitial(context.applicationContext)
    }

    /** Shows an interstitial if one is loaded and the frequency cap allows it. */
    fun maybeShowInterstitial(activity: Activity) {
        val app = activity.applicationContext // The callback below outlives the screen, so it must not hold it.
        val capped = lastShownAt != 0L && SystemClock.elapsedRealtime() - lastShownAt < MIN_INTERSTITIAL_GAP_MS
        val ad = if (capped) null else interstitial.take()
        if (ad == null) {
            preloadInterstitial(app)
            return
        }
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                lastShownAt = SystemClock.elapsedRealtime()
                preloadInterstitial(app)
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                preloadInterstitial(app)
            }
        }
        ad.show(activity)
    }
}

/**
 * Keeps a loaded full-screen ad until it is shown or too old. Google: ads expire an hour after loading. An older one
 * may not open or not be paid for, so it is replaced a little earlier. Where and how often ads show stays the same.
 */
internal class FreshAd<T : Any>(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var ad: T? = null
    private var loadedAt = 0L

    val tooOld: Boolean get() = ad != null && now() - loadedAt >= MAX_AGE_MS

    fun put(ad: T) {
        this.ad = ad
        loadedAt = now()
    }

    /** The ad, if it can still be shown. */
    fun peek(): T? {
        if (tooOld) ad = null
        return ad
    }

    /** The same, and it won't be handed out again. */
    fun take(): T? = peek().also { ad = null }

    companion object {
        const val MAX_AGE_MS = 55 * 60_000L
    }
}

/**
 * Destroys a banner once it is both off the screen and done with its request.
 *
 * A banner destroyed while its request is still on the way is never let go by the ads library (24.4.0): the ad
 * arrives, and a static list keeps it together with the closed screen, some 2 to 3 MB each time. Seen in a heap
 * dump after quickly leaving the home screen many times (docs/qa-log.md, 2026-12-24).
 */
internal class BannerEnd(private val destroy: () -> Unit) {
    private var answered = false
    private var closed = false
    private var destroyed = false

    /** The request was answered, with an ad or with an error. */
    fun answered() {
        answered = true
        finish()
    }

    /** The banner is off the screen for good. */
    fun closed() {
        closed = true
        finish()
    }

    private fun finish() {
        if (!answered || !closed || destroyed) return
        destroyed = true
        destroy()
    }
}

/** A banner that asks for its ad when it is created and cleans up after itself when it leaves the composition. */
private class Banner(context: Context, widthDp: Int) : RememberObserver {
    val view = AdView(context)

    // Posted, so the library finishes handling the answer before its banner goes away.
    private val end = BannerEnd { Handler(Looper.getMainLooper()).post { view.destroy() } }

    init {
        view.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, widthDp))
        view.adUnitId = Ads.unit(context, BuildConfig.AD_BANNER_ID, BuildConfig.AD_DEMO_BANNER_ID)
        view.adListener = object : AdListener() {
            override fun onAdLoaded() = end.answered()
            override fun onAdFailedToLoad(error: LoadAdError) = end.answered()
        }
        view.loadAd(Ads.adRequest())
    }

    override fun onRemembered() = Unit
    override fun onForgotten() = end.closed()
    override fun onAbandoned() = end.closed()
}

@Composable
fun BannerAd(modifier: Modifier = Modifier) {
    val ready by Ads.ready.collectAsStateWithLifecycle()
    if (!ready) return
    val context = LocalContext.current
    val widthDp = LocalConfiguration.current.screenWidthDp
    val banner = remember(widthDp) { Banner(context, widthDp) }
    key(banner) { AndroidView(factory = { banner.view }, modifier = modifier.fillMaxWidth()) }
}
