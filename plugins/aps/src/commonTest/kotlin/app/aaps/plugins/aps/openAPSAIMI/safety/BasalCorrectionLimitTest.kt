package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [BasalCorrectionLimit]: the numbers of the first test are the tick of 14.12.2026 11:21 (glucose 106, target 100, ISF 70, profile 0.55). */
class BasalCorrectionLimitTest {

    private val t0 = 1_800_000_000_000L
    private val minute = 60_000L

    /** Newest first, one sample every 5 minutes, [bgNow] and then falling by [step] per sample back in time. */
    private fun samples(bgNow: Double, step: Double): List<TimestampedBgSample> =
        (0..7).map { TimestampedBgSample(t0 - it * 5 * minute, bgNow - it * step) }

    private fun ceiling(bg: Double, iob: Double, meal: Boolean = false, step: Double = 1.0) =
        IobCorrectionCeiling.evaluate(
            mode = IobCorrectionCeiling.Mode.OBSERVE, bg = bg, iob = iob, samples = samples(bg, step),
            targetBg = 100.0, isf = 70.0, mealDeclared = meal,
        )

    private fun limit(mode: IobCorrectionCeiling.Mode, rate: Double, c: IobCorrectionCeiling.Result, profile: Double = 0.55) =
        BasalCorrectionLimit.evaluate(mode, rate, profile, c)

    @Test
    fun theMiddayOfThe14thIsCutToProfilePlusTheSmallBudget() {
        val r = limit(IobCorrectionCeiling.Mode.ACTIVE, 1.85, ceiling(bg = 106.0, iob = 0.0))
        assertTrue(r.applies)
        // budget max(0.2, 6/70) = 0.2 U over 0.5 h -> 0.4 U/h over the profile
        assertEquals(0.95, r.capUph, 1e-9)
        assertEquals(0.95, r.limit(1.85), 1e-9)
        assertEquals(0.9, r.withheldIfActive(1.85), 1e-9)
    }

    @Test
    fun observeNeverChangesTheRate() {
        val r = limit(IobCorrectionCeiling.Mode.OBSERVE, 1.85, ceiling(bg = 106.0, iob = 0.0))
        assertTrue(r.applies)
        assertEquals(1.85, r.limit(1.85))
        assertTrue(r.withheldIfActive(1.85) > 0.0)
    }

    @Test
    fun aRateUnderTheCapOrUnderTheProfileIsLeftAlone() {
        val c = ceiling(bg = 106.0, iob = 0.0)
        assertEquals(0.8, limit(IobCorrectionCeiling.Mode.ACTIVE, 0.8, c).limit(0.8))
        val low = limit(IobCorrectionCeiling.Mode.ACTIVE, 0.3, c)
        assertFalse(low.applies)
        assertEquals("not_above_profile", low.reason)
        assertEquals(0.3, low.limit(0.3))
    }

    @Test
    fun aBiggerBudgetAllowsMoreBasalAndTheIobTakesItAway() {
        // glucose 150, IOB 0: the glucose asks for 50/70 U, that is 1.43 U/h over the profile.
        val free = limit(IobCorrectionCeiling.Mode.ACTIVE, 2.5, ceiling(bg = 150.0, iob = 0.0))
        assertEquals(0.55 + (50.0 / 70.0) / 0.5, free.capUph, 1e-6)
        val covered = limit(IobCorrectionCeiling.Mode.ACTIVE, 2.5, ceiling(bg = 150.0, iob = 1.0))
        assertEquals(0.95, covered.capUph, 1e-9)
    }

    @Test
    fun theBoundIsLiftedWhereTheCeilingIsLifted() {
        val high = limit(IobCorrectionCeiling.Mode.ACTIVE, 2.5, ceiling(bg = 170.0, iob = 0.0))
        assertFalse(high.applies)
        assertEquals("bg_at_or_above_release", high.reason)
        val meal = limit(IobCorrectionCeiling.Mode.ACTIVE, 2.5, ceiling(bg = 106.0, iob = 0.0, meal = true))
        assertFalse(meal.applies)
        assertEquals("meal_declared", meal.reason)
        val fast = limit(IobCorrectionCeiling.Mode.ACTIVE, 2.5, ceiling(bg = 130.0, iob = 0.0, step = 12.0))
        assertFalse(fast.applies)
        assertEquals("fast_rise", fast.reason)
        assertEquals(2.5, fast.limit(2.5))
    }

    @Test
    fun offAndAnUnusableProfileDoNothing() {
        val c = ceiling(bg = 106.0, iob = 0.0)
        assertFalse(limit(IobCorrectionCeiling.Mode.OFF, 1.85, c).applies)
        val none = limit(IobCorrectionCeiling.Mode.ACTIVE, 1.85, c, profile = 0.0)
        assertFalse(none.applies)
        assertEquals(1.85, none.limit(1.85))
    }
}
