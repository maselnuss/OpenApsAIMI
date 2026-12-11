package app.aaps.plugins.aps.openAPSAIMI.safety

import kotlin.math.min

/**
 * Upper bound for the temp basal while the glucose rises without a meal. The basal side of [IobCorrectionCeiling].
 *
 * ## Why
 *
 * [IobCorrectionCeiling] and [RiseReferenceCap] limit the SMB. The temp basal is a second way for the same insulin to
 * reach the pump, and it was left free. 14.12.2026, 11:11 to 11:56 (flat glucose 103 to 109 mg/dL, IOB about 0): the rule
 * "calm meal and timing" (a meal guessed from the clock) and the multiplier stack lifted a profile of 0.55 U/h to 1.1 to
 * 1.9 U/h, about 1 U in 45 minutes, and glucose fell to 86 afterwards. The bound on the SMB cannot see that.
 *
 * ## Rule
 *
 * The same condition as [IobCorrectionCeiling] (glucose under the release value, no declared meal, the rise is not a fast
 * one) and the same budget: the insulin the glucose still asks for, `max(floorU, (glucose - target) / isf - IOB)`. A temp
 * basal runs [WINDOW_H] hours, so the rate may be at most `profile + budget / WINDOW_H`. It never goes below the profile
 * basal and it never raises a rate: it is a `min`.
 *
 * It is the last bound before the rate is written, after every multiplier (see the terminal stage in
 * `DetermineBasalAIMI2`). The first use is [IobCorrectionCeiling.Mode.OBSERVE]: the log line says what it would remove.
 *
 * Replay 04. to 15.12.2026 (3075 ticks, a rate of a tick counted for 5 minutes): the temp basal was 71 U above the profile,
 * the bound would have removed 18 U (26 %). Before the 23 lows under 75 mg/dL it would have taken out 0.2 U or more in 5
 * cases and 0.5 U or more in 2; most insulin before a low was SMB. Meal ticks are only known by the log flag.
 */
internal object BasalCorrectionLimit {

    /** A temp basal is set for 30 minutes. */
    const val WINDOW_H = 0.5

    data class Result(
        val mode: IobCorrectionCeiling.Mode,
        /** The bound is in force this tick. */
        val applies: Boolean,
        /** The largest rate the bound allows this tick, in U/h. */
        val capUph: Double,
        val reason: String,
        /** The budget the rate comes from, for the log. */
        val ceiling: IobCorrectionCeiling.Result,
    ) {
        /** The rate after the bound; only ACTIVE changes it, and it never raises it. */
        fun limit(rateUph: Double): Double =
            if (mode == IobCorrectionCeiling.Mode.ACTIVE && applies) min(rateUph, capUph) else rateUph

        /** What [limit] would remove from [rateUph], in U/h, for the log in OBSERVE. */
        fun withheldIfActive(rateUph: Double): Double = if (applies) (rateUph - capUph).coerceAtLeast(0.0) else 0.0
    }

    /**
     * @param ceiling the verdict of [IobCorrectionCeiling.evaluate] for this tick (same glucose, IOB, target, ISF, gate and
     * release value). Its mode only says whether the bound is on; it is not used for the dose here.
     */
    fun evaluate(mode: IobCorrectionCeiling.Mode, rateUph: Double, profileBasalUph: Double, ceiling: IobCorrectionCeiling.Result): Result {
        val usableProfile = profileBasalUph.isFinite() && profileBasalUph > 0.0
        val cap = if (usableProfile) profileBasalUph + ceiling.capU / WINDOW_H else Double.MAX_VALUE
        fun result(applies: Boolean, why: String) = Result(mode, applies, cap, why, ceiling)
        return when {
            mode == IobCorrectionCeiling.Mode.OFF -> result(false, "off")
            !usableProfile -> result(false, "no_profile_basal")
            !rateUph.isFinite() || rateUph <= profileBasalUph -> result(false, "not_above_profile")
            !ceiling.applies -> result(false, ceiling.reason)
            else -> result(true, ceiling.reason)
        }
    }
}
