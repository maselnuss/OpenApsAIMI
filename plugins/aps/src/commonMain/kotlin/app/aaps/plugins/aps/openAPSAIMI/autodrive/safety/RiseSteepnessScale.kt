package app.aaps.plugins.aps.openAPSAIMI.autodrive.safety

import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.safety.RiseReferenceCap

/**
 * Scales the SMB of Autodrive V3 by how steeply the glucose is rising, for a rise nobody declared.
 *
 * A rise that is not a meal (a dawn rise, stress, a rebound, a sip of cola after a low) looks like a meal
 * in its first minutes, but it flattens out soon after. Autodrive prices a rise as if it went on for
 * three hours, so the SMBs of the slow ticks (the 5-minute change under about 10 mg/dL) add up to an
 * undershoot. A real meal keeps rising fast, and its steep ticks keep their full dose.
 *
 * The factor goes from [minFactor] at a 5-minute change of [lowDelta] or less to 1.0 at [highDelta] or
 * more, in a straight line. Replay of 16 days of decision records (516 Autodrive SMBs under 180 mg/dL,
 * no declared meal; 122 of them before a rise of 40 mg/dL or more, 319 before a rise under 20):
 * with 4, 10 and 0.4 the doses of the real rises fall by 7.7 U (18 %) and those of the other rises by
 * 34.8 U (41 %). Meal state is not known to the loop, so "real" is only read off the glucose that followed.
 *
 * Glucose lifts the scale on a ramp: from [rampStartBg] the factor moves in a straight line towards 1.0, and from
 * [endBg] it is off. So a slow rise that has gone on to 160 gets most of its bolus back, instead of waiting for the
 * hard line at 180 (16.12.2026: 106 to 141 at +5 per 5 minutes kept a factor of 0.4 to 0.55 the whole way).
 * [rampStartBg] 0 turns the ramp off and leaves only the hard line at [endBg].
 *
 * It only lowers the SMB. The temp basal, the declared meals, glucose from [endBg]
 * and a missing glucose history are left alone. The scale is applied once, where the model SMB is capped
 * ([UndeclaredEvidenceCap.scaleSmb]); a lift by the hyper trajectory release is not scaled again.
 */
internal object RiseSteepnessScale {

    const val DEFAULT_LOW_DELTA = 4.0
    const val DEFAULT_HIGH_DELTA = 10.0
    const val DEFAULT_MIN_FACTOR = 0.4

    /** Glucose at which the scale starts to lift (settings default; 0 = no ramp). */
    const val DEFAULT_RAMP_START_BG = 140.0

    /** Glucose from which the scale is off (settings default). */
    const val DEFAULT_END_BG = UndeclaredEvidenceCap.HIGH_BG_EXEMPT_MGDL

    enum class Mode {
        OFF, OBSERVE, ACTIVE;

        companion object {
            /** An unknown or missing value reads as OBSERVE, the safe default: it logs and changes nothing. */
            fun fromKey(key: String?): Mode = entries.firstOrNull { it.name == key } ?: OBSERVE
        }
    }

    data class Decision(
        val mode: Mode,
        /** The rule looked at this tick: not off, undeclared, under the exempt glucose, with a glucose history. */
        val applies: Boolean,
        /** What the rule says, whatever the mode. 1.0 when it does not apply. */
        val factor: Double,
        val delta: Double?,
        val why: String,
    ) {
        /** What reaches the dose: the factor only in the mode ACTIVE. */
        val appliedFactor: Double get() = if (mode == Mode.ACTIVE && applies) factor else 1.0

        fun logLine(bg: Double): String =
            "RISE_SCALE: mode=$mode applies=$applies why=$why factor=${aimiFmt2(factor)} " +
                "delta=${delta?.let { aimiFmt2(it) }} bg=${aimiFmt0(bg)}"
    }

    /** Straight line from [minFactor] at [lowDelta] to 1.0 at [highDelta]; a rise at or under [lowDelta] gets [minFactor]. */
    fun factorFor(delta: Double, lowDelta: Double, highDelta: Double, minFactor: Double): Double {
        val floor = minFactor.coerceIn(0.0, 1.0)
        if (!delta.isFinite()) return 1.0
        if (highDelta <= lowDelta) return if (delta >= highDelta) 1.0 else floor
        val t = ((delta - lowDelta) / (highDelta - lowDelta)).coerceIn(0.0, 1.0)
        return floor + (1.0 - floor) * t
    }

    /**
     * [factor] lifted towards 1.0 between [rampStartBg] and [endBg]: unchanged at or under [rampStartBg], 1.0 at [endBg].
     * No ramp when [rampStartBg] is 0 or negative, or not under [endBg].
     */
    fun rampedFactor(factor: Double, bgMgdl: Double, rampStartBg: Double, endBg: Double): Double {
        if (!(rampStartBg > 0.0) || !(rampStartBg < endBg) || !bgMgdl.isFinite() || bgMgdl <= rampStartBg) return factor
        val t = ((bgMgdl - rampStartBg) / (endBg - rampStartBg)).coerceIn(0.0, 1.0)
        return factor + (1.0 - factor) * t
    }

    fun evaluate(
        mode: Mode,
        undeclared: Boolean,
        bgMgdl: Double,
        features: RiseReferenceCap.Features?,
        lowDelta: Double = DEFAULT_LOW_DELTA,
        highDelta: Double = DEFAULT_HIGH_DELTA,
        minFactor: Double = DEFAULT_MIN_FACTOR,
        rampStartBg: Double = 0.0,
        endBg: Double = DEFAULT_END_BG,
    ): Decision {
        fun none(why: String) = Decision(mode, false, 1.0, features?.delta, why)
        if (mode == Mode.OFF) return none("off")
        if (!undeclared) return none("meal_declared")
        if (!bgMgdl.isFinite() || bgMgdl >= endBg) return none("bg_at_or_above_exempt")
        val f = features ?: return none("no_history")
        val base = factorFor(f.delta, lowDelta, highDelta, minFactor)
        val factor = rampedFactor(base, bgMgdl, rampStartBg, endBg)
        val why = when {
            base >= 1.0 -> "steep_rise"
            factor > base -> "slow_rise_ramp"
            else -> "slow_rise"
        }
        return Decision(mode, true, factor, f.delta, why)
    }
}
