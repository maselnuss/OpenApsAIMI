package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.math.max

/**
 * Upper bound for the insulin on board while the glucose rises without a meal.
 *
 * ## Why
 *
 * [RiseReferenceCap] limits one dose. It takes its reference from the same prediction the dose came from, so a
 * prediction that is too high (14.12.2026 morning, a coffee: eventual glucose 241, real peak 146) lets the doses
 * through, and it is lifted at 130 mg/dL, where most of that insulin went. Many small doses then add up: IOB 0.6 to
 * 2.2 U within 20 minutes at 129 to 146 mg/dL, glucose back down afterwards. This bound looks at the sum and not at
 * the prediction: the insulin on board may not exceed what the **current** glucose asks for,
 * `(glucose - target) / isf`.
 *
 * ## Rule
 *
 * Applies when the glucose is under [releaseBg], no meal is declared and the rise is **not** a fast one
 * ([RiseReferenceCap.Gate.isFast], the same gate as the other Boost functions). The dose is then at most
 * `max(floorU, (glucose - target) / isf - IOB)`, never negative IOB. A fast rise or a declared meal lifts it.
 *
 * ## How it was chosen
 *
 * Replay of 40 rises (04. to 11.12.2026, tools replay of the SMB list with an insulin-activity curve and a fixed
 * sensitivity of 70): release at 160 mg/dL with the gate delta 7 and acceleration 3 took lows under 70 mg/dL from 4 to 0
 * and under 80 mg/dL from 10 to 2, the median meal peak rose by 8 mg/dL (worst +128). Release at 130 gave 4 to 2 and
 * 10 to 4. With acceleration 1.5 the meal cost is lower (160: median +5, worst +106) and the lows 4 to 1 and 10 to 3.
 * Small data (7 meals), the glucose effect is a model and the replay counts only SMB insulin and ran with the
 * aggressive rise floor on, so it is a direction, not proof; the first use is [Mode.OBSERVE].
 */
internal object IobCorrectionCeiling {

    enum class Mode { OFF, OBSERVE, ACTIVE;

        companion object {
            /** Any unknown text reads as [OBSERVE]: it never changes a dose. */
            fun fromKey(value: String?): Mode = entries.firstOrNull { it.name == value } ?: OBSERVE
        }
    }

    const val DEFAULT_RELEASE_BG = 160.0
    const val DEFAULT_FLOOR_U = 0.2

    data class Result(
        val mode: Mode,
        /** The bound is in force this tick (glucose low enough, no declared meal, gate not met). */
        val applies: Boolean,
        /** The largest dose the bound allows this tick. */
        val capU: Double,
        /** `(glucose - target) / isf`: the insulin the current glucose asks for in total. */
        val needU: Double,
        val iobU: Double,
        val features: RiseReferenceCap.Features?,
        val reason: String,
    ) {
        /** The dose after the bound; only [Mode.ACTIVE] changes it. */
        fun limit(units: Double): Double = if (mode == Mode.ACTIVE && applies) kotlin.math.min(units, capU) else units

        /** The dose [limit] would remove from [units], for the log in [Mode.OBSERVE]. */
        fun withheldIfActive(units: Double): Double = if (applies) (units - capU).coerceAtLeast(0.0) else 0.0
    }

    fun evaluate(
        mode: Mode,
        bg: Double,
        iob: Double,
        samples: List<TimestampedBgSample>,
        targetBg: Double,
        isf: Double,
        mealDeclared: Boolean,
        floorU: Double = DEFAULT_FLOOR_U,
        releaseBg: Double = DEFAULT_RELEASE_BG,
        gate: RiseReferenceCap.Gate = RiseReferenceCap.Gate(),
    ): Result {
        val feats = RiseReferenceCap.features(samples)
        val usableIsf = isf.isFinite() && isf > 1.0
        val need = if (bg.isFinite() && usableIsf) max(0.0, (bg - targetBg) / isf) else 0.0
        val onBoard = if (iob.isFinite()) max(0.0, iob) else 0.0
        val cap = max(floorU, need - onBoard)
        fun result(applies: Boolean, why: String) = Result(mode, applies, cap, need, onBoard, feats, why)
        return when {
            mode == Mode.OFF -> result(false, "off")
            !bg.isFinite() || bg >= releaseBg -> result(false, "bg_at_or_above_release")
            mealDeclared -> result(false, "meal_declared")
            !usableIsf || !iob.isFinite() -> result(false, "no_input")
            feats == null -> result(true, "no_history")
            gate.isFast(feats) -> result(false, "fast_rise")
            else -> result(true, "not_a_fast_rise")
        }
    }
}
