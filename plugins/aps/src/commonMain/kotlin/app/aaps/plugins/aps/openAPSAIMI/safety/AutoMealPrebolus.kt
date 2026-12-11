package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample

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
 * from [SECOND_FROM_MIN] to [SECOND_TO_MIN] minutes after the first, if the glucose is still rising; 0 turns
 * it off. Both go out the way a meal-mode prebolus does (not through the Max SMB chain). A new series may
 * start only [REARM_MIN] minutes after the first dose. Never when a meal mode, FCL or sport is active,
 * the person is asleep (declared sleep or live sleep detection), glucose is under [minBg] ([MIN_BG] by default), a hypo recovery or post-hypo block is on, or the dose would take IOB over MaxIOB.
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

    /** Minutes after the first dose in which the second may go out. */
    const val SECOND_FROM_MIN = 10L
    const val SECOND_TO_MIN = 20L

    /** Minutes after the first dose before a new series may start; also the observe log interval. */
    const val REARM_MIN = 90L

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
    ): Decision {
        val feats = RiseReferenceCap.features(samples)
        fun none(why: String) = Decision(mode, false, null, 0.0, feats, why)
        if (mode == Mode.OFF) return none("off")
        if (mealModeDeclared) return none("meal_mode_active")
        if (blockedByHypo) return none("hypo_block")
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
            if (age > SECOND_TO_MIN) return none("second_window_over")
            if (secondU <= 0.0) return none("second_off")
            if (feats.delta <= 0.0) return none("not_rising")
            phase = Phase.SECOND
            units = secondU
        }
        if (!units.isFinite() || units <= 0.0) return none("dose_not_set")
        if (iob + units > maxIob) return Decision(mode, false, phase, units, feats, "iob_over_max")
        return Decision(mode, true, phase, units, feats, if (phase == Phase.FIRST) "fast_rise" else "still_rising")
    }
}
