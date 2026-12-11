package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [IobCorrectionCeiling]: the numbers in the first test are the ticks of 14.12.2026 07:46 to 08:01 (target 90, ISF 66). */
class IobCorrectionCeilingTest {

    private val t0 = 1_800_000_000_000L
    private val minute = 60_000L

    /** Newest first, one sample every 5 minutes, [bgNow] and then falling by [step] per sample back in time. */
    private fun samples(bgNow: Double, step: Double): List<TimestampedBgSample> =
        (0..7).map { TimestampedBgSample(t0 - it * 5 * minute, bgNow - it * step) }

    private val slow = samples(130.0, 2.0)
    private val fast = samples(130.0, 12.0)

    private fun eval(
        mode: IobCorrectionCeiling.Mode = IobCorrectionCeiling.Mode.ACTIVE,
        bg: Double = 130.0,
        iob: Double = 0.58,
        samples: List<TimestampedBgSample> = slow,
        meal: Boolean = false,
        releaseBg: Double = 160.0,
    ) = IobCorrectionCeiling.evaluate(
        mode = mode, bg = bg, iob = iob, samples = samples, targetBg = 90.0, isf = 66.0,
        mealDeclared = meal, releaseBg = releaseBg,
    )

    @Test
    fun theCoffeeMorningIsCutToWhatTheGlucoseAsksFor() {
        // 130 mg/dL: the glucose asks for 0.61 U in total, 0.58 U are on board, so 0.2 U (floor) at most.
        val r = eval(bg = 130.0, iob = 0.58)
        assertTrue(r.applies)
        assertEquals("not_a_fast_rise", r.reason)
        assertEquals(0.2, r.capU, 1e-9)
        assertEquals(0.2, r.limit(0.40), 1e-9)
        // 139 mg/dL with 1.75 U on board: nothing beyond the floor.
        val later = eval(bg = 139.0, iob = 1.75, samples = samples(139.0, 2.0))
        assertEquals(0.2, later.limit(0.35), 1e-9)
    }

    @Test
    fun roomLeftInTheNeedIsKept() {
        // 150 mg/dL asks for 0.91 U, 0.1 U on board: 0.81 U may still go out.
        val r = eval(bg = 150.0, iob = 0.1, samples = samples(150.0, 2.0))
        assertEquals(0.81, r.capU, 0.01)
        assertEquals(0.5, r.limit(0.5), 1e-9)
        assertEquals(0.0, r.withheldIfActive(0.5), 1e-9)
    }

    @Test
    fun aDoseUnderTheCapIsNeverRaised() {
        assertEquals(0.05, eval(bg = 150.0, iob = 0.1, samples = samples(150.0, 2.0)).limit(0.05), 1e-9)
    }

    @Test
    fun observeOnlyLogsAndNeverChangesTheDose() {
        val r = eval(mode = IobCorrectionCeiling.Mode.OBSERVE, iob = 1.75)
        assertTrue(r.applies)
        assertEquals(0.4, r.limit(0.4), 1e-9)
        assertEquals(0.2, r.withheldIfActive(0.4), 1e-9)
    }

    @Test
    fun aFastRiseLiftsTheBound() {
        val r = eval(samples = fast)
        assertFalse(r.applies)
        assertEquals("fast_rise", r.reason)
        assertEquals(0.4, r.limit(0.4), 1e-9)
    }

    @Test
    fun aDeclaredMealAndTheReleaseGlucoseLiftTheBound() {
        assertEquals("meal_declared", eval(meal = true).reason)
        assertEquals("bg_at_or_above_release", eval(bg = 160.0, samples = samples(160.0, 2.0)).reason)
        assertEquals("bg_at_or_above_release", eval(bg = 214.0, samples = samples(214.0, 2.0)).reason)
    }

    @Test
    fun offStaysOutOfTheWay() {
        val r = eval(mode = IobCorrectionCeiling.Mode.OFF, iob = 3.0)
        assertFalse(r.applies)
        assertEquals("off", r.reason)
        assertEquals(1.0, r.limit(1.0), 1e-9)
    }

    @Test
    fun missingHistoryStillBounds() {
        val r = eval(samples = emptyList())
        assertTrue(r.applies)
        assertEquals("no_history", r.reason)
    }

    @Test
    fun missingSensitivityOrIobBoundsNothing() {
        val noIsf = IobCorrectionCeiling.evaluate(
            mode = IobCorrectionCeiling.Mode.ACTIVE, bg = 130.0, iob = 1.0, samples = slow, targetBg = 90.0, isf = 0.0, mealDeclared = false,
        )
        assertFalse(noIsf.applies)
        val noIob = eval(iob = Double.NaN)
        assertFalse(noIob.applies)
        assertEquals("no_input", noIob.reason)
    }

    @Test
    fun negativeIobCountsAsZero() {
        // Net IOB below zero (basal cut) must not raise the room above what the glucose asks for.
        val r = eval(bg = 150.0, iob = -1.0, samples = samples(150.0, 2.0))
        assertEquals(0.91, r.capU, 0.01)
    }

    @Test
    fun unknownModeTextReadsAsObserve() {
        assertEquals(IobCorrectionCeiling.Mode.OBSERVE, IobCorrectionCeiling.Mode.fromKey("nonsense"))
        assertEquals(IobCorrectionCeiling.Mode.ACTIVE, IobCorrectionCeiling.Mode.fromKey("ACTIVE"))
    }
}
