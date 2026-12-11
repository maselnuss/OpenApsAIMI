package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.math.abs

/**
 * A meal prebolus in two doses without a declaration: the rise itself is the signal.
 *
 * ## Why
 *
 * The meal modes (and FCL) give a first prebolus in the first minutes of a declared meal and a second one
 * 15 to 24 minutes later. This does the same when no meal was declared and the glucose rises like a meal
 * rises. The signal is the one [RiseReferenceCap] uses to lift its bound: a 5-minute change of at least
 * [RiseReferenceCap.GATE_DELTA] and a 30-minute mean of at least [RiseReferenceCap.GATE_AVG30] mg/dL per
 * 5 minutes. On 40 rises (04. to 11.12.2026) it fired on 4 of 7 meals and on none of the 33 other rises;
 * a stricter gate (14 and 6) fired on 1 of 7 meals and was no safer. The slow meals (06.12.) are not seen.
 * The figures are in `tools/aimi/rise_analysis/` (`mealdose.py`, `split.py`, `best.py`).
 *
 * ## What it gives
 *
 * The **first dose** ([firstU]) when the gate is met. The **second dose** ([secondU]) at the first tick
 * from [SECOND_FROM_MIN] minutes after the first up to the set end (default [SECOND_TO_MIN]) that shows a real meal; 0 U turns it off.
 * With a minimum rise set, the glucose must be at least that far above the value of the first dose and still
 * rise by the minimum change in 5 minutes; with a minimum rise of 0 any rise is enough. Checked on the rises of
 * 17.11. to 17.12.2026 (25 mg/dL and 5 mg/dL: 24 of 40 large and 9 of 70 small rises) and on the older ones of
 * 01.09. to 16.11. (81 of 119, 13 of 136). The effect of the dose on the glucose was not computed. Both go out the way a meal-mode prebolus does (not through the Max SMB chain). A new series may
 * start only [REARM_MIN] minutes after the first dose. Never when a meal mode, FCL or sport is active,
 * the person is asleep (declared sleep or live sleep detection), glucose is under [minBg] ([MIN_BG] by default), a hypo recovery or post-hypo block is on,
 * the low-glucose protection (`SafetyLGS_T1`/`T2`) acted at most [LGS_BLOCK_MIN] minutes ago (settable, 0 = off; 18.12.2026: a drink after
 * a low at 08:16 read as a meal 9 and 24 minutes after the last protection tick, 1.0 U and 2.0 U; a real meal after a low came 25 minutes after it), or the dose would take IOB over MaxIOB.
 *
 * [Mode.OBSERVE] writes what it would have given and gives nothing.
 */
internal object AutoMealPrebolus {

    enum class Mode { OFF, OBSERVE, ACTIVE;

        companion object {
            /** Any unknown text reads as [OBSERVE]: it never gives insulin. */
            fun fromKey(value: String?): Mode = entries.firstOrNull { it.name == value } ?: OBSERVE
        }
    }

    enum class Phase { FIRST, SECOND }

    /** Default of the lowest glucose that gets an automatic prebolus (settable). */
    const val MIN_BG = 90.0

    /** Default change in 5 minutes the second dose needs when a minimum rise is set (settable). */
    const val SECOND_MIN_DELTA = 5.0

    /**
     * Minutes after the first dose in which the second may go out. The age counts whole minutes, so 9 lets the
     * tick 10 minutes later count even when it comes a fraction of a second early (17.12.2026).
     */
    const val SECOND_FROM_MIN = 9L

    /** Default end of the window of the second dose (settable). A slow meal of 17.12.2026 reached the rise after 25 minutes. */
    const val SECOND_TO_MIN = 30L

    /** Minutes after the first dose before a new series may start; also the observe log interval. */
    const val REARM_MIN = 90L

    /** Default of the minutes after the low-glucose protection acted in which no dose goes out (settable, 0 = off). */
    const val LGS_BLOCK_MIN = 20L

    data class Decision(
        val mode: Mode,
        val fires: Boolean,
        val phase: Phase?,
        val units: Double,
        val features: RiseReferenceCap.Features?,
        val reason: String,
    )

    /**
     * @param firstAgeMin minutes since the first dose of the running series, or null when there is none
     * @param secondGiven the second dose of the running series is already out
     */
    /** The glucose at [timeMs], from the sample nearest to it (at most 150 s away), or null. */
    fun bgAt(samples: List<TimestampedBgSample>, timeMs: Long): Double? =
        samples.minByOrNull { abs(it.timestampMs - timeMs) }
            ?.takeIf { abs(it.timestampMs - timeMs) <= 150_000L }
            ?.bgMgdl

    fun evaluate(
        mode: Mode,
        bg: Double,
        samples: List<TimestampedBgSample>,
        firstU: Double,
        secondU: Double,
        firstAgeMin: Long?,
        secondGiven: Boolean,
        iob: Double,
        maxIob: Double,
        mealModeDeclared: Boolean,
        blockedByHypo: Boolean,
        gate: RiseReferenceCap.Gate = RiseReferenceCap.Gate(),
        minBg: Double = MIN_BG,
        asleep: Boolean = false,
        firstBg: Double? = null,
        secondMinRise: Double = 0.0,
        secondMinDelta: Double = SECOND_MIN_DELTA,
        secondToMin: Long = SECOND_TO_MIN,
        lgsAgeMin: Long? = null,
        lgsBlockMin: Long = 0L,
    ): Decision {
        val feats = RiseReferenceCap.features(samples)
        fun none(why: String) = Decision(mode, false, null, 0.0, feats, why)
        if (mode == Mode.OFF) return none("off")
        if (mealModeDeclared) return none("meal_mode_active")
        if (blockedByHypo) return none("hypo_block")
        // A rise right after the low-glucose protection acted is a recovery from a low (a drink), not a meal. Both doses.
        if (lgsBlockMin > 0L && lgsAgeMin != null && lgsAgeMin <= lgsBlockMin) return none("lgs_recent")
        if (asleep) return none("asleep")
        if (!bg.isFinite() || bg < minBg) return none("bg_below_min")
        if (feats == null) return none("no_history")
        val running = firstAgeMin != null && firstAgeMin < REARM_MIN
        val phase: Phase
        val units: Double
        if (!running) {
            if (!gate.isFast(feats)) return none("not_a_fast_rise")
            phase = Phase.FIRST
            units = firstU
        } else {
            val age = firstAgeMin ?: return none("no_series")
            if (secondGiven) return none("second_given")
            if (age < SECOND_FROM_MIN) return none("waiting_for_second")
            if (age > secondToMin) return none("second_window_over")
            if (secondU <= 0.0) return none("second_off")
            if (feats.delta <= 0.0) return none("not_rising")
            if (secondMinRise > 0.0) {
                val first = firstBg ?: return none("no_first_bg")
                if (feats.delta < secondMinDelta) return none("delta_too_small")
                if (bg - first < secondMinRise) return none("rise_too_small")
            }
            phase = Phase.SECOND
            units = secondU
        }
        if (!units.isFinite() || units <= 0.0) return none("dose_not_set")
        if (iob + units > maxIob) return Decision(mode, false, phase, units, feats, "iob_over_max")
        return Decision(mode, true, phase, units, feats, if (phase == Phase.FIRST) "fast_rise" else "still_rising")
    }
}
