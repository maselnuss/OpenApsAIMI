package app.aaps.plugins.aps.openAPSAIMI.physio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [SleepWindowDetector]. The measured cases (phone log 04. to 12.12.2026): sitting still in the daytime read as "asleep"
 * in the single-tick detector, a resting rate of 31 made sleep impossible at night, the heart rate repeats from tick to
 * tick, and a detector that only needed a missing heart rate said "asleep" from 22:15 every evening. Window 23:00 to
 * 07:00, resting heart rate 63 (sleep cap 72.45, wake floor 78.75, awake above 88.2 at 140 percent), tick every 5 min.
 */
class SleepWindowDetectorTest {

    private val t0 = 1_800_000_000_000L
    private fun hm(h: Int, m: Int = 0) = h * 60 + m

    private fun inputs(
        nowMs: Long,
        minuteOfDay: Int,
        hr: Int,
        rhr: Int = 63,
        steps15: Int = 0,
        steps60: Int = 0,
        lieIn: Int = 180,
        start: Int = hm(23),
        wakeSteps: Int = SleepWindowDetector.WAKE_STEPS_STRONG_60M,
    ) = SleepWindowDetector.Inputs(
        nowMs = nowMs, minuteOfDay = minuteOfDay, sleepStartMin = start, nightEndMin = hm(7), lieInMin = lieIn,
        awakeHrPercent = 140, hrNowBpm = hr, hrMeasuredAtMs = if (hr > 0) nowMs - 1_000L else 0L,
        restingHrBpm = rhr, steps15 = steps15, steps60 = steps60, wakeStepsStrong60 = wakeSteps,
    )

    /**
     * Runs [ticks] ticks of 5 minutes from [startMinute]. [hrAt] gives the heart rate of tick n (0 = no value); by default
     * it varies by one bpm so that every tick is a new sample.
     */
    private fun run(
        ticks: Int,
        startMinute: Int,
        prev: SleepWindowDetector.State = SleepWindowDetector.State(),
        startMs: Long = t0,
        rhr: Int = 63,
        steps15: Int = 0,
        steps60: Int = 0,
        lieIn: Int = 180,
        hrAt: (Int) -> Int = { 60 + it % 2 },
    ): SleepWindowDetector.Result {
        var state = prev
        var last: SleepWindowDetector.Result? = null
        for (n in 0 until ticks) {
            last = SleepWindowDetector.evaluate(
                state,
                inputs(startMs + n * 300_000L, (startMinute + n * 5) % 1440, hrAt(n), rhr, steps15, steps60, lieIn)
            )
            state = last.state
        }
        return last!!
    }

    @Test
    fun `sitting still in the daytime is never asleep`() {
        assertFalse(run(ticks = 40, startMinute = hm(10), hrAt = { 70 + it % 2 }).asleep)
    }

    @Test
    fun `before the window is not asleep even with the heart rate missing`() {
        assertFalse(run(ticks = 36, startMinute = hm(20), hrAt = { 0 }).asleep) // up to 22:55, the window starts at 23:00
    }

    @Test
    fun `a low heart rate in the window is asleep after ten minutes and not before`() {
        assertFalse(run(ticks = 2, startMinute = hm(23, 30)).asleep)
        assertTrue(run(ticks = 3, startMinute = hm(23, 30)).asleep)
    }

    @Test
    fun `a high heart rate in the window stays awake`() {
        assertFalse(run(ticks = 40, startMinute = hm(23, 30), hrAt = { 90 + it % 2 }).asleep)
    }

    @Test
    fun `many steps in the window stay awake even with a low heart rate`() {
        assertFalse(run(ticks = 30, startMinute = hm(23, 30), steps15 = 120).asleep)
    }

    @Test
    fun `without heart rate values the clock decides after thirty minutes plus the hold`() {
        assertFalse(run(ticks = 8, startMinute = hm(23, 30), hrAt = { 0 }).asleep)
        assertTrue(run(ticks = 10, startMinute = hm(23, 30), hrAt = { 0 }).asleep)
    }

    @Test
    fun `a repeated heart rate value is one sample so the feed is not reliable and the clock rule applies`() {
        // The log repeats the same value from tick to tick (1115 of 1920). Awake level 75 bpm: not above 88, not under 72.
        val r = run(ticks = 10, startMinute = hm(23, 30), hrAt = { 75 })
        assertEquals(1, r.state.samples.size)
        assertTrue(r.asleep)
    }

    @Test
    fun `a clearly raised heart rate blocks the clock rule`() {
        // Sitting up at 95 bpm with few samples: awake evidence, no sleep from the clock.
        val r = run(ticks = 40, startMinute = hm(23, 30), hrAt = { 95 })
        assertFalse(r.asleep)
    }

    @Test
    fun `a resting rate of 31 is unusable so the clock rule is used and the heart rate rules are off`() {
        val r = run(ticks = 12, startMinute = hm(23, 30), rhr = 31, hrAt = { 90 + it % 2 })
        assertTrue(r.asleep)
        assertTrue(r.log.contains("(unusable)"))
    }

    @Test
    fun `calls of the same tick do not count as several samples`() {
        var state = SleepWindowDetector.State()
        for (k in 0 until 5) {
            state = SleepWindowDetector.evaluate(state, inputs(t0 + k * 2_000L, hm(23, 30), hr = 60)).state
        }
        assertEquals(1, state.samples.size)
    }

    private fun asleepState() = run(ticks = 3, startMinute = hm(23, 30)).state

    @Test
    fun `sleep that is on at the night end is held in the lie in`() {
        val s = asleepState()
        val nowMs = s.enteredAtMs + 8 * 3_600_000L
        val r = SleepWindowDetector.evaluate(s, inputs(nowMs, hm(7, 30), hr = 60))
        assertTrue(r.asleep)
    }

    @Test
    fun `without a lie in the sleep ends at the night end`() {
        val s = asleepState()
        val nowMs = s.enteredAtMs + 8 * 3_600_000L
        val r = SleepWindowDetector.evaluate(s, inputs(nowMs, hm(7), hr = 60, lieIn = 0))
        assertFalse(r.asleep)
        assertEquals("wake_boundary", r.reason)
    }

    @Test
    fun `the lie in ends at its end`() {
        val s = asleepState()
        val nowMs = s.enteredAtMs + 9 * 3_600_000L
        assertFalse(SleepWindowDetector.evaluate(s, inputs(nowMs, hm(10), hr = 60)).asleep)
    }

    @Test
    fun `no new sleep starts in the lie in`() {
        assertFalse(run(ticks = 20, startMinute = hm(7, 30)).asleep)
    }

    @Test
    fun `two awake level samples in the lie in end the sleep after five minutes`() {
        var state = asleepState()
        val base = state.enteredAtMs + 8 * 3_600_000L
        var asleep = true
        val hrs = listOf(60, 92, 96, 94, 97)
        for ((n, hr) in hrs.withIndex()) {
            val r = SleepWindowDetector.evaluate(state, inputs(base + n * 300_000L, hm(7, 30) + n * 5, hr = hr))
            state = r.state
            asleep = r.asleep
        }
        assertFalse(asleep)
    }

    @Test
    fun `one awake level sample alone does not end the sleep`() {
        var state = asleepState()
        val base = state.enteredAtMs + 8 * 3_600_000L
        var asleep = true
        for ((n, hr) in listOf(60, 95, 61, 60, 62, 61).withIndex()) {
            val r = SleepWindowDetector.evaluate(state, inputs(base + n * 300_000L, hm(7, 30) + n * 5, hr = hr))
            state = r.state
            asleep = r.asleep
        }
        assertTrue(asleep)
    }

    @Test
    fun `steps in the lie in with a raised heart rate end the sleep`() {
        var state = asleepState()
        val base = state.enteredAtMs + 8 * 3_600_000L
        var asleep = true
        for (n in 0 until 3) {
            val r = SleepWindowDetector.evaluate(
                state, inputs(base + n * 300_000L, hm(7, 40) + n * 5, hr = 80 + n, steps15 = 150, steps60 = 300)
            )
            state = r.state
            asleep = r.asleep
        }
        assertFalse(asleep)
    }

    @Test
    fun `steps alone do not wake in the core night while the heart rate is live`() {
        var state = asleepState()
        val base = state.enteredAtMs
        var asleep = true
        for (n in 1..6) {
            val r = SleepWindowDetector.evaluate(
                state, inputs(base + n * 300_000L, hm(23, 40) + n * 5, hr = 60 + n % 2, steps15 = 30, steps60 = 300)
            )
            state = r.state
            asleep = r.asleep
        }
        assertTrue(asleep)
    }

    @Test
    fun `walking about with a raised heart rate wakes in the core night`() {
        // 15.12.2026 23:31: 370 steps in 15 minutes at 118 bpm, the sleep held on for 30 more minutes.
        var state = asleepState()
        val base = state.enteredAtMs
        var asleep = true
        for (n in 1..3) {
            val r = SleepWindowDetector.evaluate(
                state, inputs(base + n * 300_000L, hm(23, 40) + n * 5, hr = 118 - n, steps15 = 370, steps60 = 470)
            )
            state = r.state
            asleep = r.asleep
        }
        assertFalse(asleep)
    }

    @Test
    fun `walking about with a calm heart rate does not wake in the core night`() {
        var state = asleepState()
        val base = state.enteredAtMs
        var asleep = true
        for (n in 1..6) {
            val r = SleepWindowDetector.evaluate(
                state, inputs(base + n * 300_000L, hm(23, 40) + n * 5, hr = 60 + n % 2, steps15 = 150, steps60 = 200)
            )
            state = r.state
            asleep = r.asleep
        }
        assertTrue(asleep)
    }

    @Test
    fun `a raised heart rate without steps does not wake in the core night`() {
        var state = asleepState()
        val base = state.enteredAtMs
        var asleep = true
        for (n in 1..6) {
            val r = SleepWindowDetector.evaluate(
                state, inputs(base + n * 300_000L, hm(23, 40) + n * 5, hr = 100 + n % 2, steps15 = 10, steps60 = 20)
            )
            state = r.state
            asleep = r.asleep
        }
        assertTrue(asleep)
    }

    @Test
    fun `an empty window is never asleep`() {
        val r = SleepWindowDetector.evaluate(
            SleepWindowDetector.State(),
            inputs(t0, hm(23), hr = 60).copy(sleepStartMin = hm(7))
        )
        assertFalse(r.asleep)
    }

    @Test
    fun `a sleep from the day before is not trusted`() {
        val s = asleepState()
        val nowMs = s.enteredAtMs + 24 * 3_600_000L
        val r = SleepWindowDetector.evaluate(s, inputs(nowMs, hm(23, 30), hr = 60))
        assertFalse(r.asleep)
        assertEquals("wake_stale", r.reason)
    }

    @Test
    fun `the wake steps setting ends the sleep in the lie in at the chosen step count`() {
        fun asleepAfter(wakeSteps: Int): Boolean {
            var state = asleepState()
            val base = state.enteredAtMs + 8 * 3_600_000L
            var asleep = true
            for (n in 0 until 4) {
                val r = SleepWindowDetector.evaluate(
                    state, inputs(base + n * 300_000L, hm(7, 30) + n * 5, hr = 60, steps15 = 20, steps60 = 120, wakeSteps = wakeSteps)
                )
                state = r.state
                asleep = r.asleep
            }
            return asleep
        }
        assertFalse(asleepAfter(100))
        assertTrue(asleepAfter(250))
    }
}
