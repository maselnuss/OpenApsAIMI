package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [RiseReferenceCap]. The measured cases: the 11.12.2026 rise (96, 109 at 12:23), a fast meal and a gap. */
class RiseReferenceCapTest {

    private val now = 10_000_000_000L

    /** [newestFirst] values 5 minutes apart. */
    private fun series(vararg newestFirst: Double) =
        newestFirst.mapIndexed { i, v -> TimestampedBgSample(now - i * 300_000L, v) }

    private fun eval(
        samples: List<TimestampedBgSample>,
        bg: Double = samples.first().bgMgdl,
        mode: RiseReferenceCap.Mode = RiseReferenceCap.Mode.ACTIVE,
        minPred: Double? = 100.0,
        eventual: Double? = 100.0,
        declared: Boolean = false,
        releaseBg: Double = RiseReferenceCap.DEFAULT_RELEASE_BG,
        gate: RiseReferenceCap.Gate = RiseReferenceCap.Gate(),
    ) = RiseReferenceCap.evaluate(
        mode, bg, samples, minPred, eventual, targetBg = 100.0, isf = 70.0, mealDeclared = declared,
        releaseBg = releaseBg, gate = gate,
    )

    // 109 now, 96, 90, 85, 81, 87, 89: delta 13, avg15 8, avg30 3.3
    private val shortSpike = series(109.0, 96.0, 90.0, 85.0, 81.0, 87.0, 89.0)

    // 118 now: delta 12, avg15 8, avg30 4.8
    private val fastMeal = series(118.0, 106.0, 100.0, 94.0, 92.0, 92.0, 94.0)

    @Test
    fun `features are the rise over five fifteen and thirty minutes`() {
        val f = assertNotNull(RiseReferenceCap.features(shortSpike))
        assertEquals(13.0, f.delta, 1e-9)
        assertEquals(8.0, f.avg15, 1e-9)
        assertEquals(20.0 / 6.0, f.avg30, 1e-9)
    }

    @Test
    fun `a gap in the history gives no features`() {
        val gap = series(109.0, 96.0, 90.0).take(3)
        assertNull(RiseReferenceCap.features(gap))
    }

    @Test
    fun `a short spike without a meal is bounded to the reference but not below the floor`() {
        val r = eval(shortSpike, minPred = 100.0, eventual = 112.0)
        assertTrue(r.applies)
        assertEquals(0.2, r.capU, 1e-9)
        assertEquals(0.2, r.limit(1.21), 1e-9)
    }

    @Test
    fun `a high prediction raises the bound to the classic dose`() {
        val r = eval(shortSpike, minPred = 170.0, eventual = 170.0)
        assertEquals(1.0, r.capU, 1e-9)
        assertEquals(0.4, r.limit(0.4), 1e-9)
    }

    @Test
    fun `the lower of minPred and eventual sets the reference`() {
        val r = eval(shortSpike, minPred = 135.0, eventual = 240.0)
        assertEquals(0.5, r.referenceU, 1e-9)
    }

    @Test
    fun `a fast rise releases the bound`() {
        val r = eval(fastMeal)
        assertFalse(r.applies)
        assertEquals(5.0, r.limit(5.0), 1e-9)
    }

    @Test
    fun `a declared meal releases the bound`() {
        assertFalse(eval(shortSpike, declared = true).applies)
    }

    @Test
    fun `at or above the release glucose nothing is bounded`() {
        assertFalse(eval(shortSpike, bg = 130.0).applies)
        assertFalse(eval(shortSpike, bg = 180.0).applies)
    }

    @Test
    fun `observe mode records the bound but leaves the dose alone`() {
        val r = eval(shortSpike, mode = RiseReferenceCap.Mode.OBSERVE)
        assertTrue(r.applies)
        assertEquals(1.21, r.limit(1.21), 1e-9)
        assertEquals(1.01, r.withheldIfActive(1.21), 1e-9)
    }

    @Test
    fun `off mode does nothing`() {
        val r = eval(shortSpike, mode = RiseReferenceCap.Mode.OFF)
        assertFalse(r.applies)
        assertEquals(1.21, r.limit(1.21), 1e-9)
    }

    @Test
    fun `without a prediction the bound is not applied`() {
        assertFalse(eval(shortSpike, minPred = null, eventual = null).applies)
    }

    @Test
    fun `without history the bound applies`() {
        assertTrue(eval(series(109.0, 96.0)).applies)
    }

    @Test
    fun `an unknown or missing mode text reads as observe`() {
        assertEquals(RiseReferenceCap.Mode.OBSERVE, RiseReferenceCap.Mode.fromKey("x"))
        assertEquals(RiseReferenceCap.Mode.OBSERVE, RiseReferenceCap.Mode.fromKey(null))
        assertEquals(RiseReferenceCap.Mode.ACTIVE, RiseReferenceCap.Mode.fromKey("ACTIVE"))
    }

    @Test
    fun `acceleration is the change of the five minute rise against the one before`() {
        assertEquals(7.0, assertNotNull(RiseReferenceCap.features(shortSpike)).accel!!, 1e-9)
        assertEquals(6.0, assertNotNull(RiseReferenceCap.features(fastMeal)).accel!!, 1e-9)
    }

    @Test
    fun `the default gate is delta 10 and mean30 4 only`() {
        val g = RiseReferenceCap.Gate()
        assertEquals(10.0, g.delta)
        assertEquals(4.0, g.avg30)
        assertEquals(0.0, g.accel)
        assertTrue(g.isFast(assertNotNull(RiseReferenceCap.features(fastMeal))))
        assertFalse(g.isFast(assertNotNull(RiseReferenceCap.features(shortSpike))))
    }

    @Test
    fun `mean30 and acceleration apply only when above zero`() {
        val f = assertNotNull(RiseReferenceCap.features(fastMeal)) // delta 12, avg30 4.8, accel 6
        assertTrue(RiseReferenceCap.Gate(avg30 = 0.0).isFast(f))
        assertFalse(RiseReferenceCap.Gate(avg30 = 5.0).isFast(f))
        assertTrue(RiseReferenceCap.Gate(accel = 6.0).isFast(f))
        assertFalse(RiseReferenceCap.Gate(accel = 6.5).isFast(f))
    }

    @Test
    fun `the second rule lets a steep rise through that the first rule misses on acceleration`() {
        // 15.12.2026 18:11: delta 16.4, acceleration 1.4 against a first rule of delta 7 and acceleration 1.5
        val f = RiseReferenceCap.Features(delta = 16.4, avg15 = 14.4, avg30 = 10.5, accel = 1.4)
        assertFalse(RiseReferenceCap.Gate(delta = 7.0, accel = 1.5).isFast(f))
        assertTrue(RiseReferenceCap.Gate(delta = 7.0, accel = 1.5, altDelta = 10.0, altAccel = 1.0).isFast(f))
    }

    @Test
    fun `the second rule needs its own delta and acceleration and is off at delta 0`() {
        val slow = RiseReferenceCap.Features(delta = 8.0, avg15 = 6.0, avg30 = 4.0, accel = 1.3) // a sip of cola
        val g = RiseReferenceCap.Gate(delta = 7.0, accel = 1.5, altDelta = 10.0, altAccel = 1.0)
        assertFalse(g.isFast(slow))
        assertFalse(g.isFast(slow.copy(delta = 12.0, accel = 0.9)))
        assertFalse(g.isFast(slow.copy(delta = 12.0, accel = null)))
        assertTrue(g.isFast(slow.copy(delta = 12.0, accel = 1.0)))
        assertFalse(g.copy(altDelta = 0.0).isFast(slow.copy(delta = 12.0, accel = 1.0)))
        assertTrue(g.copy(altAccel = 0.0).isFast(slow.copy(delta = 12.0, accel = null)))
    }

    @Test
    fun `the mean30 rule applies to the second rule too`() {
        val f = RiseReferenceCap.Features(delta = 12.0, avg15 = 8.0, avg30 = 2.0, accel = 1.2)
        assertTrue(RiseReferenceCap.Gate(delta = 7.0, accel = 1.5, altDelta = 10.0, altAccel = 1.0).isFast(f))
        assertFalse(RiseReferenceCap.Gate(delta = 7.0, avg30 = 4.0, accel = 1.5, altDelta = 10.0, altAccel = 1.0).isFast(f))
    }

    @Test
    fun `a needed acceleration that is missing fails the gate`() {
        val f = RiseReferenceCap.Features(delta = 12.0, avg15 = 8.0, avg30 = 5.0, accel = null)
        assertTrue(RiseReferenceCap.Gate().isFast(f))
        assertFalse(RiseReferenceCap.Gate(accel = 3.0).isFast(f))
    }

    @Test
    fun `a looser gate releases the bound on a rise the default gate holds`() {
        // shortSpike: delta 13, avg30 3.3 -> held by the default gate (avg30 under 4)
        assertTrue(eval(shortSpike).applies)
        val r = eval(shortSpike, gate = RiseReferenceCap.Gate(avg30 = 3.0))
        assertFalse(r.applies)
        assertEquals("fast_rise", r.reason)
    }

    @Test
    fun `the release glucose is settable`() {
        assertTrue(eval(shortSpike, bg = 120.0, releaseBg = 130.0).applies)
        assertFalse(eval(shortSpike, bg = 120.0, releaseBg = 110.0).applies)
    }

    @Test
    fun `mean30 off at zero does not fail on a negative mean`() {
        // fell for 25 minutes, then a fast rise: mean30 is negative
        val f = RiseReferenceCap.Features(delta = 9.0, avg15 = 1.0, avg30 = -2.0, accel = 4.0)
        assertTrue(RiseReferenceCap.Gate(delta = 7.0, avg30 = 0.0, accel = 3.0).isFast(f))
        assertFalse(RiseReferenceCap.Gate(delta = 7.0, avg30 = 1.0, accel = 3.0).isFast(f))
    }
}
