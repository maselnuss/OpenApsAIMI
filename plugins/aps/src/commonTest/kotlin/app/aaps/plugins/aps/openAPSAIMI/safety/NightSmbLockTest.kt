package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [NightSmbLock]. Measured night: 23.11.2026, five 0.8 U SMBs 22:14 to 22:34, nadir 45 mg/dL at 23:09. */
class NightSmbLockTest {

    private fun series(vararg newestFirst: Double) =
        newestFirst.mapIndexed { i, bg -> TimestampedBgSample(1_000_000_000L - i * 300_000L, bg) }

    // 108 now, flat for half an hour: no fast rise
    private val flat = series(108.0, 107.0, 106.0, 107.0, 105.0, 106.0, 107.0)

    // 120 now after 100: delta 10, acceleration 6
    private val fastRise = series(120.0, 110.0, 104.0, 100.0, 100.0, 99.0, 100.0)

    private fun eval(
        samples: List<TimestampedBgSample>,
        mode: NightSmbLock.Mode = NightSmbLock.Mode.ACTIVE,
        window: Boolean = true,
        asleep: Boolean = false,
        bg: Double = samples.first().bgMgdl,
        minPred: Double? = 100.0,
        eventual: Double? = 100.0,
        declared: Boolean = false,
        gate: RiseReferenceCap.Gate = RiseReferenceCap.Gate(delta = 7.0, avg30 = 0.0, accel = 3.0),
    ) = NightSmbLock.evaluate(
        mode, window, asleep, bg, samples, minPred, eventual, targetBg = 100.0, isf = 70.0, mealDeclared = declared,
        gate = gate,
    )

    private fun hm(h: Int, m: Int = 0) = h * 60 + m

    @Test
    fun `the window is 21 00 to 07 00 by default`() {
        fun inside(h: Int, m: Int = 0) = NightSmbLock.windowActive(hm(h, m), hm(21), hm(7))
        assertFalse(inside(20, 59))
        assertTrue(inside(21, 0))
        assertTrue(inside(23, 30))
        assertTrue(inside(0, 5))
        assertTrue(inside(6, 59))
        assertFalse(inside(7, 0))
        assertFalse(inside(12))
    }

    @Test
    fun `a window with minutes works`() {
        assertTrue(NightSmbLock.windowActive(hm(21, 30), hm(21, 30), hm(6, 45)))
        assertFalse(NightSmbLock.windowActive(hm(21, 29), hm(21, 30), hm(6, 45)))
        assertTrue(NightSmbLock.windowActive(hm(6, 44), hm(21, 30), hm(6, 45)))
        assertFalse(NightSmbLock.windowActive(hm(6, 45), hm(21, 30), hm(6, 45)))
    }

    @Test
    fun `a window that does not cross midnight works`() {
        assertTrue(NightSmbLock.windowActive(hm(13), hm(12), hm(15)))
        assertFalse(NightSmbLock.windowActive(hm(15), hm(12), hm(15)))
        assertFalse(NightSmbLock.windowActive(hm(11, 59), hm(12), hm(15)))
    }

    @Test
    fun `equal start and end is an empty window`() {
        assertFalse(NightSmbLock.windowActive(hm(3), hm(22), hm(22)))
    }

    @Test
    fun `times are read as hh mm`() {
        assertEquals(hm(21), NightSmbLock.parseMinutes("21:00", "07:00"))
        assertEquals(hm(6, 45), NightSmbLock.parseMinutes("6:45", "21:00"))
        assertEquals(hm(22, 30), NightSmbLock.parseMinutes(" 22.30 ", "21:00"))
        assertEquals(0, NightSmbLock.parseMinutes("00:00", "21:00"))
    }

    @Test
    fun `a wrong time falls back to the default`() {
        assertEquals(hm(21), NightSmbLock.parseMinutes("abc", "21:00"))
        assertEquals(hm(21), NightSmbLock.parseMinutes("25:00", "21:00"))
        assertEquals(hm(21), NightSmbLock.parseMinutes("21:60", "21:00"))
        assertEquals(hm(21), NightSmbLock.parseMinutes("", "21:00"))
        assertEquals(hm(21), NightSmbLock.parseMinutes(null, "21:00"))
        assertEquals(hm(21), NightSmbLock.parseMinutes("2100", "21:00"))
    }

    @Test
    fun `off and outside the window and awake gives nothing`() {
        assertNull(eval(flat, mode = NightSmbLock.Mode.OFF))
        assertNull(eval(flat, window = false, asleep = false))
    }

    @Test
    fun `at night under target plus offset a flat glucose is limited to the classic dose`() {
        val r = assertNotNull(eval(flat))
        assertTrue(r.applies)
        assertEquals(0.0, r.capU, 1e-9) // forecast 100 = target, floor 0
        assertEquals(0.0, r.limit(0.8), 1e-9)
    }

    @Test
    fun `a forecast above target still allows the classic dose`() {
        val r = assertNotNull(eval(flat, minPred = 135.0, eventual = 150.0))
        assertEquals(0.5, r.capU, 1e-9) // (135 - 100) / 70
        assertEquals(0.5, r.limit(0.8), 1e-9)
    }

    @Test
    fun `sleep alone starts the lock outside the window`() {
        assertTrue(assertNotNull(eval(flat, window = false, asleep = true)).applies)
    }

    @Test
    fun `from target plus 27 the lock is lifted`() {
        val r = assertNotNull(eval(series(130.0, 129.0, 128.0, 127.0, 128.0, 129.0, 128.0)))
        assertFalse(r.applies)
        assertEquals("bg_at_or_above_release", r.reason)
    }

    @Test
    fun `a fast rise lifts the lock`() {
        val r = assertNotNull(eval(fastRise))
        assertFalse(r.applies)
        assertEquals("fast_rise", r.reason)
    }

    @Test
    fun `a declared meal lifts the lock`() {
        assertFalse(assertNotNull(eval(flat, declared = true)).applies)
    }

    @Test
    fun `observe never changes a dose`() {
        val r = assertNotNull(eval(flat, mode = NightSmbLock.Mode.OBSERVE))
        assertTrue(r.applies)
        assertEquals(0.8, r.limit(0.8), 1e-9)
        assertEquals(0.8, r.withheldIfActive(0.8), 1e-9)
    }

    @Test
    fun `an unknown mode reads as observe`() {
        assertEquals(NightSmbLock.Mode.OBSERVE, NightSmbLock.Mode.fromKey("x"))
        assertEquals(NightSmbLock.Mode.OBSERVE, NightSmbLock.Mode.fromKey(null))
        assertEquals(NightSmbLock.Mode.ACTIVE, NightSmbLock.Mode.fromKey("ACTIVE"))
    }
}
