package io.github.hyunjunghoon.docscan.ads

import android.app.Activity
import com.google.android.play.agesignals.AgeSignalsAccessRequest
import com.google.android.play.agesignals.AgeSignalsManager
import com.google.android.play.agesignals.AgeSignalsManagerFactory
import com.google.android.play.agesignals.AgeSignalsRequest
import com.google.android.play.agesignals.model.AgeSignalsStatus
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Age range band from Google Play, used only to adjust ad request settings.
 * It is kept in memory for this app run and is never stored, sent, logged or used for targeting.
 */
enum class AgeBand { UNDER_13, TEEN, ADULT_OR_UNKNOWN }

/**
 * Asks Google Play for the user's age range once per app start (Play Age Signals API).
 * Nothing in the app is blocked or changed by the answer; only ad settings are.
 */
object AgeSignals {
    private val requested = AtomicBoolean(false)

    /** A range that starts below 13 counts as under 13, below 18 as a teen. No answer = unknown. */
    fun bandFor(ageLower: Int?): AgeBand = when {
        ageLower == null -> AgeBand.ADULT_OR_UNKNOWN
        ageLower < 13 -> AgeBand.UNDER_13
        ageLower < 18 -> AgeBand.TEEN
        else -> AgeBand.ADULT_OR_UNKNOWN
    }

    fun request(activity: Activity, onBand: (AgeBand) -> Unit) {
        if (!requested.compareAndSet(false, true)) return
        val manager = try {
            AgeSignalsManagerFactory.create(activity.applicationContext)
        } catch (e: RuntimeException) {
            onBand(AgeBand.ADULT_OR_UNKNOWN)
            return
        }
        resolve(activity, manager, onBand)
    }

    /** Calls [onBand] exactly once: the band when the age is shared, otherwise ADULT_OR_UNKNOWN. */
    internal fun resolve(activity: Activity, manager: AgeSignalsManager, onBand: (AgeBand) -> Unit) {
        val done = AtomicBoolean(false)
        val finish = { band: AgeBand -> if (done.compareAndSet(false, true)) onBand(band) }
        try {
            manager.requestAgeSignalsAccess(AgeSignalsAccessRequest.builder().setActivity(activity).build())
                .addOnSuccessListener { access ->
                    if (access.ageSignalsStatus() != AgeSignalsStatus.SHARED) {
                        finish(AgeBand.ADULT_OR_UNKNOWN)
                    } else {
                        manager.checkAgeSignals(AgeSignalsRequest.builder().build())
                            .addOnSuccessListener { result -> finish(bandFor(result.ageLower())) }
                            .addOnFailureListener { finish(AgeBand.ADULT_OR_UNKNOWN) }
                    }
                }
                .addOnFailureListener { finish(AgeBand.ADULT_OR_UNKNOWN) }
        } catch (e: RuntimeException) {
            finish(AgeBand.ADULT_OR_UNKNOWN)
        }
    }
}
