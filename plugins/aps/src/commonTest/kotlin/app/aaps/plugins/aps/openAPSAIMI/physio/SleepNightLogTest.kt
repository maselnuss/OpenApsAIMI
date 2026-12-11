package app.aaps.plugins.aps.openAPSAIMI.physio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SleepNightLogTest {

    private val t0 = 1_800_000_000_000L
    private val minute = 60_000L

    /** An asleep tick every 5 minutes from [fromMin] to [toMin] after [t0]. */
    private fun ticks(fromMin: Int, toMin: Int, stored: String = ""): String =
        (fromMin..toMin step 5).fold(stored) { s, m -> SleepNightLog.record(s, t0 + m * minute) }

    @Test
    fun ticksOfOneNightMakeOneSpan() {
        val stored = ticks(0, 400)
        assertEquals(1, SleepNightLog.decode(stored).size)
        assertEquals(400.0 / 60.0, SleepNightLog.detectorHours(stored, t0 + 500 * minute)!!, 1e-9)
    }

    @Test
    fun aShortWakingStaysInsideTheNight() {
        val stored = ticks(150, 400, ticks(0, 120))
        assertEquals(400.0 / 60.0, SleepNightLog.detectorHours(stored, t0 + 500 * minute)!!, 1e-9)
    }

    @Test
    fun aNapOrAnOldNightIsNoNight() {
        assertNull(SleepNightLog.detectorHours(ticks(0, 90), t0 + 100 * minute))
        assertNull(SleepNightLog.detectorHours(ticks(0, 400), t0 + (400 + 25 * 60) * minute))
        assertNull(SleepNightLog.detectorHours("", t0))
        assertNull(SleepNightLog.detectorHours("junk;1-;-2", t0))
    }

    @Test
    fun onlyActiveModeUsesTheLongerDetectorNight() {
        val observe = SleepNightLog.resolve(SleepNightLog.Mode.OBSERVE, 4.9, 6.6, 5.5)
        assertEquals(4.9, observe.usedHours)
        assertTrue(observe.log.startsWith("SLEEP_NIGHT: mode=OBSERVE"))
        assertEquals(6.6, SleepNightLog.resolve(SleepNightLog.Mode.ACTIVE, 4.9, 6.6, 5.5).usedHours)
    }

    @Test
    fun theDetectorNeverShortensOrCreatesANight() {
        assertEquals(7.0, SleepNightLog.resolve(SleepNightLog.Mode.ACTIVE, 7.0, 6.0, 5.5).usedHours)
        assertEquals(4.9, SleepNightLog.resolve(SleepNightLog.Mode.ACTIVE, 4.9, null, 5.5).usedHours)
        assertEquals(0.0, SleepNightLog.resolve(SleepNightLog.Mode.ACTIVE, 0.0, 6.6, 5.5).usedHours)
        assertEquals("", SleepNightLog.resolve(SleepNightLog.Mode.OFF, 4.9, 6.6, 5.5).log)
    }
}
