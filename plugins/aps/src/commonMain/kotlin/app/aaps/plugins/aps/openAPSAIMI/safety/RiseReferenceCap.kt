package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Upper bound for an SMB while the glucose is low and the rise does not look like a meal.
 *
 * ## Why
 *
 * On a short rise to about 115 mg/dL without food, the MPC feed-forward read the steep step as the start of a
 * large excursion (scenario 211 mg/dL) and the dose chain delivered 1.9 U in 20 minutes; the glucose then fell
 * to 43 to 66 mg/dL. The classic dose `(min(minPredBG, eventualBG) - target) / ISF` was 0.00 U on every one of
 * those ticks. A replay of 40 rises (04. to 11.12.2026, `tools/aimi/rise_analysis/`) shows what the bound does:
 * lows under 70 mg/dL 4 to 1, lows under 80 mg/dL 10 to 4, median meal peak +3 mg/dL, worst meal +49 mg/dL.
 *
 * ## Rule
 *
 * The bound applies when the glucose is under [releaseBg], no meal is declared and the rise is **not** a fast
 * one: [Gate.isFast] (delta >= [GATE_DELTA] and mean30 >= [GATE_AVG30] by default, both settable) releases it. The bound is
 * `max(floorU, (min(minPredBG, eventualBG) - target) / isf)`.
 *
 * Slow meals (delta 3 to 6 for an hour) do not pass the gate and are held back until the glucose reaches
 * [releaseBg]; a declared meal releases the bound at once.
 */
internal object RiseReferenceCap {

    enum class Mode { OFF, OBSERVE, ACTIVE;

        companion object {
            /** Any unknown text reads as [OBSERVE]: it never changes a dose. */
            fun fromKey(value: String?): Mode = entries.firstOrNull { it.name == value } ?: OBSERVE
        }
    }

    /** mg/dL per 5 minutes. */
    const val GATE_DELTA = 10.0

    /** Mean rise per 5 minutes over the last 30 minutes. */
    const val GATE_AVG30 = 4.0

    const val DEFAULT_FLOOR_U = 0.2
    const val DEFAULT_RELEASE_BG = 130.0

    /**
     * Rise over the last 5, 15 and 30 minutes, each in mg/dL per 5 minutes. [accel] is the change of the 5-minute
     * rise against the one before it; null when the glucose 10 minutes ago is missing.
     */
    data class Features(val delta: Double, val avg15: Double, val avg30: Double, val accel: Double? = null)

    /**
     * What counts as a fast rise. [delta] always applies; [avg30] and [accel] only when above 0. The class
     * defaults are the first gate (10 and 4); the settings default to the best rule of the replay on 40 rises (delta 7 and
     * acceleration 3, mean30 off: 7 of 7 meals, 7 of 33 other rises; a mean15 or mean30 condition only lost meals). A feature that is needed but missing fails the gate.
     */
    data class Gate(
        val delta: Double = GATE_DELTA,
        val avg30: Double = GATE_AVG30,
        val accel: Double = 0.0,
        /**
         * A second way into the gate for a rise that is steep but not speeding up any more (meal, 15.12.2026: delta 12 to 16
         * with acceleration 1.3 to 1.4 stayed under the acceleration of the first rule). Fast when the first rule or this one
         * holds: [altDelta] and [altAccel] (0 = no acceleration needed); [altDelta] 0 switches it off. The mean30 rule applies to both.
         */
        val altDelta: Double = 0.0,
        val altAccel: Double = 0.0,
    ) {
        private fun first(f: Features): Boolean =
            f.delta >= delta &&
                (avg30 <= 0.0 || f.avg30 >= avg30) &&
                (accel <= 0.0 || (f.accel != null && f.accel >= accel))

        private fun second(f: Features): Boolean =
            altDelta > 0.0 &&
                f.delta >= altDelta &&
                (avg30 <= 0.0 || f.avg30 >= avg30) &&
                (altAccel <= 0.0 || (f.accel != null && f.accel >= altAccel))

        fun isFast(f: Features): Boolean = first(f) || second(f)
    }

    /**
     * The gate as the app uses it: the two rules of the settings, the mean30 condition off (a replay on 40 rises showed it only
     * lost meals, so it has no setting any more; the class default of the first gate still has it).
     */
    fun gateFromSettings(delta: Double, accel: Double, altDelta: Double, altAccel: Double) =
        Gate(delta = delta, avg30 = 0.0, accel = accel, altDelta = altDelta, altAccel = altAccel)

    data class Result(
        val mode: Mode,
        /** The bound is in force this tick (glucose low, no declared meal, gate not met). */
        val applies: Boolean,
        val capU: Double,
        val referenceU: Double,
        val features: Features?,
        val reason: String,
    ) {
        /** The dose after the bound; only [Mode.ACTIVE] changes it. */
        fun limit(units: Double): Double = if (mode == Mode.ACTIVE && applies) min(units, capU) else units

        /** The dose [limit] would remove from [units], for the log in [Mode.OBSERVE]. */
        fun withheldIfActive(units: Double): Double = if (applies) (units - capU).coerceAtLeast(0.0) else 0.0
    }

    /**
     * Rise over 5, 15 and 30 minutes from [samples] (newest first, 5-minute buckets). A value is taken from the
     * sample nearest to the wanted age and within [TOLERANCE_MS]; any missing one gives null, so a gap in the data
     * never reads as a calm glucose.
     */
    fun features(samples: List<TimestampedBgSample>): Features? {
        val now = samples.firstOrNull() ?: return null
        fun at(minutes: Int): Double? {
            val wanted = now.timestampMs - minutes * 60_000L
            val s = samples.minByOrNull { abs(it.timestampMs - wanted) } ?: return null
            return s.bgMgdl.takeIf { abs(s.timestampMs - wanted) <= TOLERANCE_MS }
        }
        val b5 = at(5) ?: return null
        val b15 = at(15) ?: return null
        val b30 = at(30) ?: return null
        val b10 = at(10)
        return Features(
            delta = now.bgMgdl - b5,
            avg15 = (now.bgMgdl - b15) / 3.0,
            avg30 = (now.bgMgdl - b30) / 6.0,
            accel = b10?.let { (now.bgMgdl - b5) - (b5 - it) },
        )
    }

    fun evaluate(
        mode: Mode,
        bg: Double,
        samples: List<TimestampedBgSample>,
        minPredBg: Double?,
        eventualBg: Double?,
        targetBg: Double,
        isf: Double,
        mealDeclared: Boolean,
        floorU: Double = DEFAULT_FLOOR_U,
        releaseBg: Double = DEFAULT_RELEASE_BG,
        gate: Gate = Gate(),
    ): Result {
        val feats = features(samples)
        val predicted = listOfNotNull(minPredBg, eventualBg).filter { it.isFinite() && it > 1.0 }.minOrNull()
        val reference = if (predicted != null && isf > 1.0) max(0.0, (predicted - targetBg) / isf) else 0.0
        val cap = max(floorU, reference)
        fun result(applies: Boolean, why: String) = Result(mode, applies, cap, reference, feats, why)
        return when {
            mode == Mode.OFF -> result(false, "off")
            !bg.isFinite() || bg >= releaseBg -> result(false, "bg_at_or_above_release")
            mealDeclared -> result(false, "meal_declared")
            predicted == null || isf <= 1.0 -> result(false, "no_prediction")
            feats == null -> result(true, "no_history")
            gate.isFast(feats) -> result(false, "fast_rise")
            else -> result(true, "not_a_fast_rise")
        }
    }

    private const val TOLERANCE_MS = 150_000L
}
