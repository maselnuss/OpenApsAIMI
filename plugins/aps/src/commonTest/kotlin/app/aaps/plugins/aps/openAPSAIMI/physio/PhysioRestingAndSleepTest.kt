package app.aaps.plugins.aps.openAPSAIMI.physio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * [MorningRestingHeartRate] and [PhysioSleepNeed]. The cases that matter are the measured ones: a week
 * of 61 to 66 bpm with one day at 31, a window where only invalid or low values remain, and a night of
 * 5.4 hours.
 */
class PhysioRestingAndSleepTest {

    private fun rhr(vararg bpm: Int) = bpm.mapIndexed { i, b -> RHRDataMTR(timestamp = i.toLong(), bpm = b) }

    @Test
    fun `one invalid outlier day is dropped and the median of the rest stands`() {
        // 31 is under 35 bpm and so not valid; the six valid values have the median (63 + 64) / 2.
        assertEquals(64, MorningRestingHeartRate.of(rhr(31, 61, 62, 63, 64, 65, 66)))
    }

    @Test
    fun `two valid low outlier days do not pull the median down`() {
        // 41 and 45 are valid readings; the median of the seven is the fourth value.
        assertEquals(63, MorningRestingHeartRate.of(rhr(41, 45, 61, 63, 64, 65, 66)))
    }

    @Test
    fun `a valid outlier among six readings moves the median only a little`() {
        assertEquals(64, MorningRestingHeartRate.of(rhr(41, 61, 63, 64, 65, 66)))
    }

    @Test
    fun `an even number of readings is averaged and rounded up`() {
        assertEquals(62, MorningRestingHeartRate.of(rhr(60, 64)))
        assertEquals(62, MorningRestingHeartRate.of(rhr(60, 63)))
    }

    @Test
    fun `readings under 35 bpm are not valid and are dropped`() {
        assertEquals(63, MorningRestingHeartRate.of(rhr(31, 32, 33, 63)))
    }

    @Test
    fun `without a valid reading there is no answer`() {
        assertNull(MorningRestingHeartRate.of(emptyList()))
        assertNull(MorningRestingHeartRate.of(rhr(31, 32, 33)))
    }

    @Test
    fun `the result is never below the floor`() {
        assertEquals(50, MorningRestingHeartRate.of(rhr(41)))
        assertEquals(50, MorningRestingHeartRate.of(rhr(45, 46, 47)))
        assertEquals(50, MorningRestingHeartRate.of(rhr(50)))
    }

    @Test
    fun `a median above the floor is kept`() {
        assertEquals(58, MorningRestingHeartRate.of(rhr(58)))
    }

    @Test
    fun `a night of at least the need is no debt`() {
        assertEquals(0, PhysioSleepNeed.debtMinutes(5.5))
        assertEquals(0, PhysioSleepNeed.debtMinutes(6.2))
        assertEquals(0, PhysioSleepNeed.debtMinutes(8.0))
    }

    @Test
    fun `a short night is a debt against 5_5 hours`() {
        assertEquals(7, PhysioSleepNeed.debtMinutes(5.38))
        assertEquals(30, PhysioSleepNeed.debtMinutes(5.0))
        assertEquals(60, PhysioSleepNeed.debtMinutes(4.5))
        assertEquals(42, PhysioSleepNeed.debtMinutes(4.8))
    }
}
