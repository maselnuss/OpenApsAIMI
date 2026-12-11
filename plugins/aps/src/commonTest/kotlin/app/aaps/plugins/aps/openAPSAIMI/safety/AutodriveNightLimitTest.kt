package app.aaps.plugins.aps.openAPSAIMI.safety

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [AutodriveNightLimit]. Measured case: 15.12.2026 23:56 to 00:26, awake on the sofa, glucose 154 to 237, clock night. */
class AutodriveNightLimitTest {

    private val calm = RiseReferenceCap.Features(delta = 0.0, avg15 = 0.0, avg30 = 0.0)
    private val rise = RiseReferenceCap.Features(delta = 15.0, avg15 = 9.7, avg30 = 7.0)

    private fun decide(
        mode: AutodriveNightLimit.Mode,
        hour: Int,
        bg: Double = 120.0,
        asleep: Boolean = false,
        features: RiseReferenceCap.Features? = calm,
        release: Double = 140.0,
    ) = AutodriveNightLimit.decide(mode, hour, bg, release, features) { asleep }

    @Test
    fun `clock window is 23 to 06`() {
        assertTrue(AutodriveNightLimit.clockNight(23))
        assertTrue(AutodriveNightLimit.clockNight(0))
        assertTrue(AutodriveNightLimit.clockNight(5))
        assertFalse(AutodriveNightLimit.clockNight(6))
        assertFalse(AutodriveNightLimit.clockNight(22))
    }

    @Test
    fun `off and observe keep the clock rule whatever the sleep state is`() {
        for (mode in listOf(AutodriveNightLimit.Mode.OFF, AutodriveNightLimit.Mode.OBSERVE)) {
            assertTrue(decide(mode, 0, bg = 200.0, asleep = false, features = rise).active)
            assertFalse(decide(mode, 12, bg = 100.0, asleep = true).active)
        }
    }

    @Test
    fun `observe reports what active would do without changing the decision`() {
        val d = decide(AutodriveNightLimit.Mode.OBSERVE, 0, bg = 154.0, asleep = false, features = rise)
        assertTrue(d.active) // the clock
        assertEquals(false, d.wouldBeActive)
        assertEquals(false, d.asleep)
    }

    @Test
    fun `off does not run the sleep detection`() {
        var calls = 0
        AutodriveNightLimit.decide(AutodriveNightLimit.Mode.OFF, 0, 100.0, 140.0, calm) { calls++; true }
        assertEquals(0, calls)
        AutodriveNightLimit.decide(AutodriveNightLimit.Mode.OBSERVE, 0, 100.0, 140.0, calm) { calls++; true }
        AutodriveNightLimit.decide(AutodriveNightLimit.Mode.ACTIVE, 0, 100.0, 140.0, calm) { calls++; true }
        assertEquals(2, calls)
        assertNull(AutodriveNightLimit.decide(AutodriveNightLimit.Mode.OFF, 0, 100.0, 140.0, calm) { true }.asleep)
    }

    @Test
    fun `active awake at midnight is not night`() {
        assertFalse(decide(AutodriveNightLimit.Mode.ACTIVE, 0, bg = 154.0, asleep = false, features = rise).active)
    }

    @Test
    fun `active asleep with a calm glucose is night`() {
        assertTrue(decide(AutodriveNightLimit.Mode.ACTIVE, 2, bg = 120.0, asleep = true).active)
        assertTrue(decide(AutodriveNightLimit.Mode.ACTIVE, 2, bg = 250.0, asleep = true, features = calm).active)
    }

    @Test
    fun `active asleep but sitting on the sofa in a confirmed rise runs as a day tick`() {
        val d = decide(AutodriveNightLimit.Mode.ACTIVE, 0, bg = 154.0, asleep = true, features = rise)
        assertFalse(d.active)
        assertTrue(d.released)
    }

    @Test
    fun `a rise needs both the five minute change and the fifteen minute mean`() {
        val spike = RiseReferenceCap.Features(delta = 12.0, avg15 = 3.0, avg30 = 1.0)
        val slow = RiseReferenceCap.Features(delta = 4.0, avg15 = 9.0, avg30 = 6.0)
        assertFalse(AutodriveNightLimit.riseReleased(160.0, spike, 140.0))
        assertFalse(AutodriveNightLimit.riseReleased(160.0, slow, 140.0))
        assertTrue(AutodriveNightLimit.riseReleased(160.0, rise, 140.0))
        assertTrue(AutodriveNightLimit.riseReleased(160.0, RiseReferenceCap.Features(7.0, 7.0, 3.0), 140.0))
    }

    @Test
    fun `a rise below the release glucose does not lift the limit`() {
        assertFalse(AutodriveNightLimit.riseReleased(139.9, rise, 140.0))
        assertTrue(AutodriveNightLimit.riseReleased(140.0, rise, 140.0))
    }

    @Test
    fun `no history never releases`() {
        assertFalse(AutodriveNightLimit.riseReleased(200.0, null, 140.0))
        assertTrue(decide(AutodriveNightLimit.Mode.ACTIVE, 0, bg = 200.0, asleep = true, features = null).active)
    }

    @Test
    fun `a glucose that is not a number never releases`() {
        assertFalse(AutodriveNightLimit.riseReleased(Double.NaN, rise, 140.0))
    }

    @Test
    fun `an unknown mode text reads as observe`() {
        assertEquals(AutodriveNightLimit.Mode.OBSERVE, AutodriveNightLimit.Mode.fromKey("nonsense"))
        assertEquals(AutodriveNightLimit.Mode.OBSERVE, AutodriveNightLimit.Mode.fromKey(null))
        assertEquals(AutodriveNightLimit.Mode.ACTIVE, AutodriveNightLimit.Mode.fromKey("ACTIVE"))
    }
}
