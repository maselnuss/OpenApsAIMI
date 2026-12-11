package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.math.max
import kotlin.math.min

/**
 * No insulin on a rise that comes right after a near low. Recovery of a low (a sip of cola, glucose tablets) looks to the
 * loop like a rise without a meal and gets insulin, which ends in the next low.
 *
 * ## Why
 *
 * Replay 04. to 15.12.2026: of 77 rises of 15 to 60 mg/dL without a meal flag, the 24 that started at 80 to 95 mg/dL got a
 * median 1.0 U and 45 % ended in a value under 80; the rises of 10 samples that started at 95 or more and peaked under 135 had
 * one low. 15.12.2026 11:56 to 12:21: after a fall to 92 a sip of cola took glucose to 113 and the loop gave 0.45 U and 1.0 U/h.
 *
 * ## Rule
 *
 * Applies when glucose is under [releaseBg], no meal is declared, the rise is **not** a fast one ([RiseReferenceCap.Gate]) and
 * the lowest glucose of the last [WINDOW_MIN] minutes (not counting the newest sample) was under [lowMgdl]. The SMB is then
 * 0 and the temp basal at most the profile basal. A fast rise or a declared meal lifts it; so the automatic meal prebolus
 * is not touched by it.
 *
 * Replay of the rule with low 95, window 60 min, release 120 (3095 ticks, a tick rate counted for 5 minutes): it would have
 * removed 33 U in 10.9 days (about 11 % of the SMB), 17.6 U of that before a low under 80 mg/dL, 1.3 U before a meal-like rise
 * (50 mg/dL in an hour) and 3.8 U before a later value over 180; a rule with low 80 and window 90 removes 11 U. It is a ranking
 * without the loop's feedback; the first use is [IobCorrectionCeiling.Mode.OBSERVE].
 */
internal object RecoveryGuard {

    const val DEFAULT_LOW_MGDL = 95.0
    const val DEFAULT_RELEASE_BG = 120.0
    const val WINDOW_MIN = 60L

    data class Result(
        val mode: IobCorrectionCeiling.Mode,
        val applies: Boolean,
        /** The lowest glucose of the window, or null when there is none. */
        val minBgMgdl: Double?,
        val features: RiseReferenceCap.Features?,
        val reason: String,
    ) {
        /** The SMB after the guard; only ACTIVE changes it. */
        fun limitSmb(units: Double): Double = if (mode == IobCorrectionCeiling.Mode.ACTIVE && applies) 0.0 else units

        /** What [limitSmb] removes from [units]. */
        fun withheldSmb(units: Double): Double = if (applies) units.coerceAtLeast(0.0) else 0.0

        /** The rate after the guard: at most the profile basal; never raises it. */
        fun limitRate(rateUph: Double, profileBasalUph: Double): Double =
            if (mode == IobCorrectionCeiling.Mode.ACTIVE && applies && profileBasalUph.isFinite() && profileBasalUph > 0.0) min(rateUph, profileBasalUph) else rateUph

        /** What [limitRate] removes from [rateUph], in U/h. */
        fun withheldRate(rateUph: Double, profileBasalUph: Double): Double =
            if (applies && profileBasalUph.isFinite() && profileBasalUph > 0.0) max(0.0, rateUph - profileBasalUph) else 0.0
    }

    /** [samples] newest first, as the other Boost functions read them (the window needs the last [WINDOW_MIN] minutes). */
    fun evaluate(
        mode: IobCorrectionCeiling.Mode,
        bg: Double,
        samples: List<TimestampedBgSample>,
        mealDeclared: Boolean,
        lowMgdl: Double = DEFAULT_LOW_MGDL,
        releaseBg: Double = DEFAULT_RELEASE_BG,
        gate: RiseReferenceCap.Gate = RiseReferenceCap.Gate(),
    ): Result {
        val feats = RiseReferenceCap.features(samples)
        val newest = samples.firstOrNull()
        val lowest = newest?.let { first ->
            samples.drop(1).filter { first.timestampMs - it.timestampMs <= WINDOW_MIN * 60_000L }.minOfOrNull { it.bgMgdl }
        }
        fun result(applies: Boolean, why: String) = Result(mode, applies, lowest, feats, why)
        return when {
            mode == IobCorrectionCeiling.Mode.OFF -> result(false, "off")
            !bg.isFinite() || bg >= releaseBg -> result(false, "bg_at_or_above_release")
            mealDeclared -> result(false, "meal_declared")
            lowest == null -> result(false, "no_history")
            lowest >= lowMgdl -> result(false, "no_recent_near_low")
            feats != null && gate.isFast(feats) -> result(false, "fast_rise")
            else -> result(true, "rise_after_near_low")
        }
    }
}
