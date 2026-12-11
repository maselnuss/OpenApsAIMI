package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [AutoMealPrebolus]. Measured rises: 11.12.2026 12:23 (not a meal), 08.12.2026 13:28 (a fast meal). */
class AutoMealPrebolusTest {

    private val now = 10_000_000_000L

    private fun series(vararg newestFirst: Double) =
        newestFirst.mapIndexed { i, v -> TimestampedBgSample(now - i * 300_000L, v) }

    // delta 12, avg30 4.0: the gate is met
    private val fastMeal = series(118.0, 106.0, 100.0, 94.0, 92.0, 92.0, 94.0)

    // the 11.12. spike: delta 13, avg30 3.3, no gate
    private val spike = series(109.0, 96.0, 90.0, 85.0, 81.0, 87.0, 89.0)

    // 12 minutes later the glucose still rises (delta 4) but the gate is no longer needed
    private val stillRising = series(150.0, 146.0, 140.0, 130.0, 118.0, 106.0, 100.0)

    private val falling = series(140.0, 142.0, 146.0, 150.0, 146.0, 140.0, 130.0)

    private fun eval(
        samples: List<TimestampedBgSample>,
        mode: AutoMealPrebolus.Mode = AutoMealPrebolus.Mode.ACTIVE,
        bg: Double = samples.first().bgMgdl,
        firstU: Double = 1.0,
        secondU: Double = 1.0,
        firstAgeMin: Long? = null,
        secondGiven: Boolean = false,
        iob: Double = 1.0,
        maxIob: Double = 9.0,
        declared: Boolean = false,
        hypo: Boolean = false,
        gate: RiseReferenceCap.Gate = RiseReferenceCap.Gate(),
        minBg: Double = AutoMealPrebolus.MIN_BG,
        asleep: Boolean = false,
        firstBg: Double? = null,
        minRise: Double = 0.0,
        toMin: Long = AutoMealPrebolus.SECOND_TO_MIN,
        lgsAge: Long? = null,
        lgsBlock: Long = 0L,
    ) = AutoMealPrebolus.evaluate(
        mode, bg, samples, firstU, secondU, firstAgeMin, secondGiven, iob, maxIob, declared, hypo,
        gate = gate, minBg = minBg, asleep = asleep, firstBg = firstBg, secondMinRise = minRise, secondToMin = toMin,
        lgsAgeMin = lgsAge, lgsBlockMin = lgsBlock,
    )

    @Test
    fun `a fast rise gives the first dose`() {
        val d = eval(fastMeal)
        assertTrue(d.fires)
        assertEquals(AutoMealPrebolus.Phase.FIRST, d.phase)
        assertEquals(1.0, d.units, 1e-9)
    }

    @Test
    fun `the 11_12 spike does not fire`() {
        val d = eval(spike)
        assertFalse(d.fires)
        assertNull(d.phase)
        assertEquals("not_a_fast_rise", d.reason)
    }

    @Test
    fun `the first dose is the value set for it`() {
        assertEquals(2.5, eval(fastMeal, firstU = 2.5).units, 1e-9)
    }

    @Test
    fun `the second dose goes out in its window while the glucose still rises`() {
        for (age in listOf(10L, 15L, 20L, 30L)) {
            val d = eval(stillRising, firstAgeMin = age)
            assertTrue(d.fires, "age $age")
            assertEquals(AutoMealPrebolus.Phase.SECOND, d.phase)
            assertEquals(1.0, d.units, 1e-9)
        }
    }

    @Test
    fun `the second dose does not need the gate`() {
        assertTrue(eval(stillRising, firstAgeMin = 12).fires)
    }

    @Test
    fun `the second dose waits before its window and is dropped after it`() {
        assertEquals("waiting_for_second", eval(stillRising, firstAgeMin = 8).reason)
        assertEquals("second_window_over", eval(stillRising, firstAgeMin = 31).reason)
    }

    @Test
    fun `the tick ten minutes later counts although its age reads nine`() {
        assertTrue(eval(stillRising, firstAgeMin = 9).fires)
    }

    @Test
    fun `with a minimum rise the second dose needs rise and change`() {
        // stillRising: 150 now, delta 4
        val flat = series(150.0, 142.0, 134.0, 126.0, 118.0, 106.0, 100.0) // delta 8
        assertTrue(eval(flat, firstAgeMin = 10, firstBg = 125.0, minRise = 25.0).fires)
        assertEquals("rise_too_small", eval(flat, firstAgeMin = 10, firstBg = 126.0, minRise = 25.0).reason)
        assertEquals("delta_too_small", eval(stillRising, firstAgeMin = 10, firstBg = 100.0, minRise = 25.0).reason)
        assertEquals("no_first_bg", eval(flat, firstAgeMin = 10, minRise = 25.0).reason)
    }

    @Test
    fun `the glucose of the first dose is read from the samples`() {
        assertEquals(106.0, AutoMealPrebolus.bgAt(fastMeal, now - 290_000L))
        assertNull(AutoMealPrebolus.bgAt(fastMeal, now - 3_600_000L))
    }

    @Test
    fun `the end of the window of the second dose is settable`() {
        assertTrue(eval(stillRising, firstAgeMin = 25, toMin = 25).fires)
        assertEquals("second_window_over", eval(stillRising, firstAgeMin = 25, toMin = 20).reason)
    }

    @Test
    fun `the second dose is given once`() {
        assertEquals("second_given", eval(stillRising, firstAgeMin = 15, secondGiven = true).reason)
    }

    @Test
    fun `the second dose needs a rising glucose`() {
        assertEquals("not_rising", eval(falling, firstAgeMin = 15).reason)
    }

    @Test
    fun `a second dose of zero is off`() {
        assertEquals("second_off", eval(stillRising, firstAgeMin = 15, secondU = 0.0).reason)
    }

    @Test
    fun `a new series starts only after the re-arm time`() {
        assertEquals("second_window_over", eval(fastMeal, firstAgeMin = 60).reason)
        val d = eval(fastMeal, firstAgeMin = AutoMealPrebolus.REARM_MIN)
        assertTrue(d.fires)
        assertEquals(AutoMealPrebolus.Phase.FIRST, d.phase)
    }

    @Test
    fun `observe mode still decides but the caller gives nothing`() {
        val d = eval(fastMeal, mode = AutoMealPrebolus.Mode.OBSERVE)
        assertTrue(d.fires)
        assertEquals(AutoMealPrebolus.Mode.OBSERVE, d.mode)
    }

    @Test
    fun `off mode never fires`() {
        assertFalse(eval(fastMeal, mode = AutoMealPrebolus.Mode.OFF).fires)
    }

    @Test
    fun `an active meal mode blocks it`() {
        assertEquals("meal_mode_active", eval(fastMeal, declared = true).reason)
    }

    @Test
    fun `a hypo block blocks it`() {
        assertEquals("hypo_block", eval(fastMeal, hypo = true).reason)
    }

    @Test
    fun `glucose under the minimum blocks it`() {
        assertEquals("bg_below_min", eval(fastMeal, bg = 85.0).reason)
    }

    @Test
    fun `a dose that would take IOB over the maximum is not given`() {
        val d = eval(fastMeal, iob = 8.5, maxIob = 9.0)
        assertFalse(d.fires)
        assertEquals("iob_over_max", d.reason)
        assertEquals(AutoMealPrebolus.Phase.FIRST, d.phase)
    }

    @Test
    fun `missing history never fires`() {
        val d = eval(series(118.0, 106.0))
        assertFalse(d.fires)
        assertEquals("no_history", d.reason)
    }

    @Test
    fun `an unset first dose is not given`() {
        assertEquals("dose_not_set", eval(fastMeal, firstU = 0.0).reason)
    }

    @Test
    fun `an unknown mode text reads as observe`() {
        assertEquals(AutoMealPrebolus.Mode.OBSERVE, AutoMealPrebolus.Mode.fromKey("x"))
        assertEquals(AutoMealPrebolus.Mode.OBSERVE, AutoMealPrebolus.Mode.fromKey(null))
        assertEquals(AutoMealPrebolus.Mode.ACTIVE, AutoMealPrebolus.Mode.fromKey("ACTIVE"))
    }

    @Test
    fun `a stricter gate holds a rise the default gate fires on`() {
        assertTrue(eval(fastMeal).fires)
        val d = eval(fastMeal, gate = RiseReferenceCap.Gate(delta = 13.0))
        assertFalse(d.fires)
        assertEquals("not_a_fast_rise", d.reason)
    }

    @Test
    fun `an acceleration condition is applied`() {
        // fastMeal: delta 12, acceleration 6
        assertTrue(eval(fastMeal, gate = RiseReferenceCap.Gate(accel = 6.0)).fires)
        assertFalse(eval(fastMeal, gate = RiseReferenceCap.Gate(accel = 7.0)).fires)
    }

    @Test
    fun `the lowest glucose is settable`() {
        assertTrue(eval(fastMeal, bg = 100.0, minBg = 90.0).fires)
        val d = eval(fastMeal, bg = 100.0, minBg = 110.0)
        assertFalse(d.fires)
        assertEquals("bg_below_min", d.reason)
    }

    @Test
    fun `nothing fires while the person is asleep`() {
        val d = eval(fastMeal, asleep = true)
        assertFalse(d.fires)
        assertEquals("asleep", d.reason)
    }

    @Test
    fun `asleep also stops the second dose`() {
        assertFalse(eval(fastMeal, asleep = true, firstAgeMin = 12L).fires)
    }

    @Test
    fun `a rise right after the low-glucose protection acted gives no first dose`() {
        // 18.12.2026: the drink after a low read as a meal 9 minutes after the last protection tick
        for (age in listOf(0L, 9L, 20L)) {
            val d = eval(fastMeal, lgsAge = age, lgsBlock = 20L)
            assertFalse(d.fires, "age $age")
            assertEquals("lgs_recent", d.reason)
        }
    }

    @Test
    fun `a rise after the protection window gives the dose`() {
        // 15.12.2026: a real meal came 25 minutes after the last protection tick
        assertTrue(eval(fastMeal, lgsAge = 21L, lgsBlock = 20L).fires)
        assertTrue(eval(fastMeal, lgsAge = 25L, lgsBlock = 20L).fires)
    }

    @Test
    fun `the protection window stops the second dose too`() {
        assertEquals("lgs_recent", eval(stillRising, firstAgeMin = 15, lgsAge = 5L, lgsBlock = 20L).reason)
        assertTrue(eval(stillRising, firstAgeMin = 15, lgsAge = 25L, lgsBlock = 20L).fires)
    }

    @Test
    fun `zero minutes or no protection tick leaves the doses as they were`() {
        assertTrue(eval(fastMeal, lgsAge = 3L, lgsBlock = 0L).fires)
        assertTrue(eval(fastMeal, lgsAge = null, lgsBlock = 20L).fires)
        assertTrue(eval(stillRising, firstAgeMin = 15, lgsAge = 3L, lgsBlock = 0L).fires)
    }

    @Test
    fun `the protection window also holds in observe mode`() {
        val d = eval(fastMeal, mode = AutoMealPrebolus.Mode.OBSERVE, lgsAge = 9L, lgsBlock = 20L)
        assertFalse(d.fires)
        assertEquals("lgs_recent", d.reason)
    }
}
