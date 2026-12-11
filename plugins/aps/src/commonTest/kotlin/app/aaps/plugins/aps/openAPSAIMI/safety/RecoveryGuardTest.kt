package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [RecoveryGuard]: the first test is 15.12.2026 12:21 (fall to 92 at 11:56, a sip of cola, 113 now; glucose 98, 106, 113 at 5-minute steps). */
class RecoveryGuardTest {

    private val t0 = 1_800_000_000_000L
    private val minute = 60_000L

    /** Newest first: [values] oldest to newest, one sample every 5 minutes. */
    private fun samples(vararg values: Double): List<TimestampedBgSample> =
        values.toList().reversed().mapIndexed { i, v -> TimestampedBgSample(t0 - i * 5 * minute, v) }

    private val colaRise = samples(126.0, 124.0, 120.0, 114.0, 104.0, 97.0, 92.0, 94.0, 94.0, 98.0, 106.0, 113.0)

    private fun eval(
        mode: IobCorrectionCeiling.Mode = IobCorrectionCeiling.Mode.ACTIVE,
        bg: Double = 113.0,
        samples: List<TimestampedBgSample> = colaRise,
        meal: Boolean = false,
    ) = RecoveryGuard.evaluate(mode = mode, bg = bg, samples = samples, mealDeclared = meal)

    @Test
    fun theColaRiseAfterTheFallTo92GetsNoSmbAndProfileBasal() {
        val r = eval()
        assertTrue(r.applies)
        assertEquals("rise_after_near_low", r.reason)
        assertEquals(0.0, r.limitSmb(0.45))
        assertEquals(0.5, r.limitRate(1.0, 0.5), 1e-9)
        assertEquals(0.45, r.withheldSmb(0.45), 1e-9)
        assertEquals(0.5, r.withheldRate(1.0, 0.5), 1e-9)
    }

    @Test
    fun observeNeverChangesADose() {
        val r = eval(mode = IobCorrectionCeiling.Mode.OBSERVE)
        assertTrue(r.applies)
        assertEquals(0.45, r.limitSmb(0.45))
        assertEquals(1.0, r.limitRate(1.0, 0.5))
        assertTrue(r.withheldSmb(0.45) > 0.0)
    }

    @Test
    fun aRateUnderTheProfileIsNotRaised() {
        val r = eval()
        assertEquals(0.3, r.limitRate(0.3, 0.5))
        assertEquals(0.0, r.withheldRate(0.3, 0.5))
    }

    @Test
    fun withoutAnearLowInTheLastHourNothingHappens() {
        val calm = samples(110.0, 108.0, 106.0, 108.0, 110.0, 112.0, 114.0, 115.0, 116.0, 117.0, 118.0, 119.0)
        val r = eval(samples = calm, bg = 119.0)
        assertFalse(r.applies)
        assertEquals("no_recent_near_low", r.reason)
        assertEquals(0.45, r.limitSmb(0.45))
    }

    @Test
    fun aLowOlderThanAnHourDoesNotCount() {
        val old = samples(90.0, 92.0, 99.0, 104.0, 108.0, 110.0, 111.0, 112.0, 112.0, 113.0, 113.0, 113.0, 114.0, 114.0, 114.0)
        val r = eval(samples = old, bg = 114.0)
        assertFalse(r.applies)
        assertEquals("no_recent_near_low", r.reason)
    }

    @Test
    fun theGlucoseOfNowIsNotTheLow() {
        // glucose 92 now, nothing under 95 before: a flat value in the low range alone does not start it
        val flat = samples(100.0, 100.0, 99.0, 98.0, 97.0, 96.0, 96.0, 96.0, 96.0, 95.0, 95.0, 92.0)
        assertFalse(eval(samples = flat, bg = 92.0).applies)
    }

    @Test
    fun aFastRiseOrADeclaredMealLiftsIt() {
        val fastCola = samples(92.0, 90.0, 88.0, 86.0, 84.0, 83.0, 84.0, 86.0, 90.0, 96.0, 106.0, 118.0)
        val fast = eval(samples = fastCola, bg = 118.0)
        assertFalse(fast.applies)
        assertEquals("fast_rise", fast.reason)
        assertEquals(0.45, fast.limitSmb(0.45))
        val meal = eval(meal = true)
        assertFalse(meal.applies)
        assertEquals("meal_declared", meal.reason)
    }

    @Test
    fun aHighGlucoseAndOffDoNothing() {
        assertEquals("bg_at_or_above_release", eval(bg = 130.0).reason)
        val off = eval(mode = IobCorrectionCeiling.Mode.OFF)
        assertFalse(off.applies)
        assertEquals("off", off.reason)
    }
}
