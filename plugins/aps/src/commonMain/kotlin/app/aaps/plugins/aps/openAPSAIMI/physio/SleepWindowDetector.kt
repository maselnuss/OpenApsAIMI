package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.plugins.aps.openAPSAIMI.safety.NightSmbLock

/**
 * "Asleep now" with a sleep window, hysteresis and a fallback when the heart rate is missing. Based on the sleep detector
 * of the Boost fork (`SleepStateDetector`, 6.4.x), adapted to the inputs AIMI has and to what the phone log shows.
 *
 * ## Why not [SleepLiveDetector]
 *
 * [SleepLiveDetector] judges every tick alone. Measured on the phone log of 04. to 12.12.2026 (2272 ticks): steps 0 and a
 * heart rate within the resting rate + 12 give 0.45 + 0.12 = 0.57, over the 0.55 threshold, with no clock involved, so
 * sitting still at a desk was "asleep" at 10 to 15:40 on 5 of 8 days. At night it was almost never asleep (0 to 25 of
 * about 600 minutes): the resting rate in the log was 31 on 07. to 11.12. (a bad value, 1089 ticks), the heart rate is
 * missing in many ticks and has no hysteresis (about 8 flips a night).
 *
 * ## What the log says about the inputs (and what this detector does about it)
 *
 * - `hrAvg15m` of the snapshot is the current heart rate, not an average (equal in 1921 of 1921 ticks). The detector
 *   builds its own mean from the distinct samples it has seen.
 * - The heart rate repeats from tick to tick (1115 of 1920 consecutive ticks have the same value): a watch sample is not a
 *   new one each tick. A sample counts only when the value changes. Fewer than [HR_RELIABLE_MIN_SAMPLES] of them in 15
 *   minutes is an unreliable feed, which is what the clock rule needs.
 * - Steps are rarely counted (steps over 60 minutes were 0 to 52 on mornings at home), so the Boost wake rules on steps
 *   alone never fired and a replay on the log said "asleep" every night from 22:15 to 10:00. Two additions:
 *   a **veto** (a heart rate above the resting rate x [DEFAULT_AWAKE_HR_PERCENT] percent seen in the last
 *   [AWAKE_EVIDENCE_MIN] minutes blocks the clock rule: awake on the sofa) and a **heart rate wake** (two such samples near the night end).
 *   Heart rate while asleep in the log: median 78 bpm on weekday nights (p90 87), awake and sitting: median 84; the
 *   veto sits at 88 bpm (63 x 1.4).
 * - Replay of this version on the log: onset 00:23 to 02:53 on weekday nights (the person is up until about midnight with
 *   steps and a heart rate of 90 to 128), wake 06:58 to 09:03. There is no ground truth; the person says: bed 23:00 to
 *   02:00, up 07:10 to 07:40.
 *
 * ## Rules
 *
 * - **Sleep can start only inside the window** `[sleepStart, nightEnd)`, when a qualifier holds for [SLEEP_HOLD_MIN]
 *   minutes: (a) the mean of the samples of the last 10 minutes is at most the resting rate x [SLEEP_HR_FACTOR] and the
 *   steps of the last 15 minutes are under [STEPS_QUIET_MAX_15M]; or (b) the heart rate feed is unreliable (or the resting
 *   rate is under [RESTING_HR_MIN_USABLE]) for [DROUGHT_MIN] minutes, the steps are quiet and there is no awake evidence:
 *   then the clock and the steps decide.
 * - **Sleep ends** when the hold window is over (`nightEnd + lieIn`), by steps (at least [WAKE_STEPS_STRONG_60M] in 60
 *   minutes when the heart rate cannot corroborate, or in the lie-in, or [WAKE_STEPS_15M] in 15 minutes within
 *   [NEAR_WAKE_MIN] minutes before the night end), by the heart rate over the resting rate x [WAKE_HR_FACTOR] with at least
 *   [WAKE_STEPS_60M] steps near the night end or in the lie-in, or by two awake-level samples near the night end or in the
 *   lie-in. A wake must hold for [WAKE_HOLD_MIN] minutes. In the core night steps alone do not end sleep while the heart
 *   rate is live.
 * - **Lie-in:** a sleep that is still on at the night end is held for up to `lieIn` more minutes until one of these ends
 *   it. A new sleep never starts in the lie-in.
 *
 * Not ported from Boost: the pre-sleep state, the step series of watch and phone, the meal-likelihood gate, the wake
 * learner and the early start 90 minutes before the night. The state lives in memory only; after an app restart the
 * detector starts awake and needs [SLEEP_HOLD_MIN] minutes (heart rate) or [DROUGHT_MIN] plus [SLEEP_HOLD_MIN] minutes
 * (clock) to be asleep again.
 */
internal object SleepWindowDetector {

    const val DEFAULT_START = "23:00"
    const val DEFAULT_LIE_IN_MIN = 180
    const val MAX_LIE_IN_MIN = 360
    const val DEFAULT_AWAKE_HR_PERCENT = 140

    const val SLEEP_HR_FACTOR = 1.15
    const val WAKE_HR_FACTOR = 1.25
    const val STEPS_QUIET_MAX_15M = 50
    const val SLEEP_HOLD_MIN = 10
    const val WAKE_HOLD_MIN = 5
    const val DROUGHT_MIN = 30
    const val HR_FRESH_MAX_AGE_MIN = 10
    const val HR_RELIABLE_MIN_SAMPLES = 3
    const val SAMPLE_WINDOW_MIN = 15
    const val HR_MEAN_WINDOW_MIN = 10
    const val AWAKE_EVIDENCE_MIN = 30
    const val HR_KEEP_MIN = 60
    const val AWAKE_WAKE_MIN_SAMPLES = 2
    const val RESTING_HR_MIN_USABLE = 40
    const val WAKE_STEPS_15M = 100
    const val WAKE_STEPS_60M = 100
    const val WAKE_STEPS_STRONG_60M = 250
    const val NEAR_WAKE_MIN = 90

    /** A sleep older than this is not trusted (the app was not running through the day, then the state is stale). */
    const val MAX_SLEEP_HOURS = 16

    enum class SleepState { AWAKE, SLEEPING }

    /** A heart rate sample: the tick at which a new value was first seen. */
    data class HrSample(val tMs: Long, val bpm: Int)

    /** Kept between ticks by the caller. A time of 0 means "not set". */
    data class State(
        val sleep: SleepState = SleepState.AWAKE,
        val enteredAtMs: Long = 0L,
        val firstSeenMs: Long = 0L,
        val sleepCandidateSinceMs: Long = 0L,
        val wakeCandidateSinceMs: Long = 0L,
        val lastReliableHrMs: Long = 0L,
        val lastAwakeHrMs: Long = 0L,
        val samples: List<HrSample> = emptyList(),
    )

    /**
     * @param sleepStartMin start of the window, minutes after local midnight
     * @param nightEndMin end of the window, minutes after local midnight
     * @param lieInMin minutes a sleep that is still on at [nightEndMin] is held; 0 ends it at the night end
     * @param awakeHrPercent a heart rate above this percent of the resting rate counts as awake evidence
     * @param wakeStepsStrong60 steps in 60 minutes that end sleep without the heart rate (default [WAKE_STEPS_STRONG_60M])
     * @param hrMeasuredAtMs when [hrNowBpm] was measured, 0 when there is none
     * @param steps15 steps in the last 15 minutes, [steps60] in the last 60 minutes
     */
    data class Inputs(
        val nowMs: Long,
        val minuteOfDay: Int,
        val sleepStartMin: Int,
        val nightEndMin: Int,
        val lieInMin: Int,
        val awakeHrPercent: Int,
        val hrNowBpm: Int,
        val hrMeasuredAtMs: Long,
        val restingHrBpm: Int,
        val steps15: Int,
        val steps60: Int,
        val wakeStepsStrong60: Int = WAKE_STEPS_STRONG_60M,
    )

    data class Result(
        val state: State,
        val asleep: Boolean,
        val transitioned: Boolean,
        val reason: String,
        val log: String,
    )

    fun evaluate(prev: State, i: Inputs): Result {
        val restUsable = i.restingHrBpm >= RESTING_HR_MIN_USABLE
        val sleepCap = i.restingHrBpm * SLEEP_HR_FACTOR
        val wakeFloor = i.restingHrBpm * WAKE_HR_FACTOR
        val awakeHr = i.restingHrBpm * (i.awakeHrPercent.coerceIn(100, 300) / 100.0)
        val lieIn = i.lieInMin.coerceIn(0, MAX_LIE_IN_MIN)
        val inWindow = NightSmbLock.windowActive(i.minuteOfDay, i.sleepStartMin, i.nightEndMin)
        val inLieIn = lieIn > 0 &&
            NightSmbLock.windowActive(i.minuteOfDay, i.nightEndMin, (i.nightEndMin + lieIn) % 1440)
        val inHold = inWindow || inLieIn
        val nearWake = NightSmbLock.windowActive(i.minuteOfDay, (i.nightEndMin - NEAR_WAKE_MIN + 1440) % 1440, i.nightEndMin)

        val firstSeen = if (prev.firstSeenMs > 0L) prev.firstSeenMs else i.nowMs
        val hrAgeMs = i.nowMs - i.hrMeasuredAtMs
        val hrFresh = i.hrNowBpm > 0 && i.hrMeasuredAtMs > 0L && hrAgeMs in 0L..(HR_FRESH_MAX_AGE_MIN * 60_000L)
        val keepCutoff = i.nowMs - HR_KEEP_MIN * 60_000L
        var samples = prev.samples.filter { it.tMs > keepCutoff }
        if (hrFresh && (samples.isEmpty() || samples.last().bpm != i.hrNowBpm)) samples = samples + HrSample(i.nowMs, i.hrNowBpm)
        val samples15 = samples.count { it.tMs > i.nowMs - SAMPLE_WINDOW_MIN * 60_000L }
        val reliable = samples15 >= HR_RELIABLE_MIN_SAMPLES
        val hrUsable = reliable && restUsable
        val lastReliable = if (hrUsable) i.nowMs else prev.lastReliableHrMs
        val droughtMin = ((i.nowMs - maxOf(lastReliable, firstSeen)) / 60_000L).toInt()
        val droughtEstablished = droughtMin >= DROUGHT_MIN

        val meanSamples = samples.filter { it.tMs > i.nowMs - HR_MEAN_WINDOW_MIN * 60_000L }
        val avgHr: Double? = if (meanSamples.isEmpty()) null else meanSamples.sumOf { it.bpm }.toDouble() / meanSamples.size
        val awakeSamples = if (restUsable) {
            samples.count { it.tMs > i.nowMs - AWAKE_EVIDENCE_MIN * 60_000L && it.bpm > awakeHr }
        } else {
            0
        }
        // The heart rate shown now counts even when it is a repeated value: the snapshot repeats the last sample until the
        // next one arrives (and drops it after 15 minutes), so a raised value that is still shown is the latest news.
        val awakeNow = restUsable && hrFresh && i.hrNowBpm > awakeHr
        val lastAwake = if (awakeNow) i.nowMs else prev.lastAwakeHrMs
        val awakeEvidence = lastAwake > 0L && i.nowMs - lastAwake <= AWAKE_EVIDENCE_MIN * 60_000L
        val quiet = i.steps15 < STEPS_QUIET_MAX_15M
        val hrQualifies = restUsable && avgHr != null && avgHr <= sleepCap && quiet
        val clockQualifies = !hrUsable && droughtEstablished && quiet && !awakeEvidence
        val qualifies = hrQualifies || clockQualifies

        var st = prev.copy(firstSeenMs = firstSeen, lastReliableHrMs = lastReliable, lastAwakeHrMs = lastAwake, samples = samples)
        var transitioned = false
        var why = prev.sleep.name.lowercase()

        when (prev.sleep) {
            SleepState.AWAKE -> {
                if (inWindow && qualifies) {
                    if (st.sleepCandidateSinceMs == 0L) {
                        st = st.copy(sleepCandidateSinceMs = i.nowMs)
                        why = "candidate_started"
                    } else {
                        val heldMin = ((i.nowMs - st.sleepCandidateSinceMs) / 60_000L).toInt()
                        if (heldMin >= SLEEP_HOLD_MIN) {
                            st = st.copy(
                                sleep = SleepState.SLEEPING,
                                enteredAtMs = i.nowMs,
                                sleepCandidateSinceMs = 0L,
                                wakeCandidateSinceMs = 0L,
                            )
                            transitioned = true
                            why = if (hrQualifies) "sleep_hr" else "sleep_clock"
                        } else {
                            why = "candidate_held_${heldMin}m"
                        }
                    }
                } else {
                    if (st.sleepCandidateSinceMs != 0L) why = "candidate_reset"
                    st = st.copy(sleepCandidateSinceMs = 0L)
                }
            }

            SleepState.SLEEPING -> {
                val stale = i.nowMs - st.enteredAtMs > MAX_SLEEP_HOURS * 3_600_000L
                if (!inHold || stale) {
                    st = st.copy(sleep = SleepState.AWAKE, enteredAtMs = i.nowMs, wakeCandidateSinceMs = 0L)
                    transitioned = true
                    why = if (stale && inHold) "wake_stale" else "wake_boundary"
                } else {
                    val stepsAny = i.steps15 >= WAKE_STEPS_15M || i.steps60 >= WAKE_STEPS_60M
                    val hrAbove = restUsable && avgHr != null && avgHr > wakeFloor
                    val gentle = stepsAny && hrAbove && (nearWake || inLieIn)
                    val strong = i.steps60 >= i.wakeStepsStrong60 &&
                        (droughtEstablished || inLieIn || (nearWake && i.steps15 >= WAKE_STEPS_15M))
                    val hrWake = awakeSamples >= AWAKE_WAKE_MIN_SAMPLES && (nearWake || inLieIn)
                    // Walking about with a raised heart rate is awake at any hour of the window. 15.12.2026: 370 steps in 15 minutes
                    // at 118 bpm (23:31 local) still read "asleep" for 30 more minutes, because every other rule waits for the
                    // night end, the lie-in or a heart rate feed that has been missing for 30 minutes.
                    val activeWake = i.steps15 >= WAKE_STEPS_15M && (awakeNow || hrAbove)
                    if (gentle || strong || hrWake || activeWake) {
                        if (st.wakeCandidateSinceMs == 0L) {
                            st = st.copy(wakeCandidateSinceMs = i.nowMs)
                            why = "wake_candidate_started"
                        } else {
                            val heldMin = ((i.nowMs - st.wakeCandidateSinceMs) / 60_000L).toInt()
                            if (heldMin >= WAKE_HOLD_MIN) {
                                st = st.copy(sleep = SleepState.AWAKE, enteredAtMs = i.nowMs, wakeCandidateSinceMs = 0L)
                                transitioned = true
                                why = when {
                                    gentle -> "wake_hr_steps"
                                    strong -> "wake_steps"
                                    activeWake -> "wake_active"
                                    else -> "wake_hr"
                                }
                            } else {
                                why = "wake_candidate_held_${heldMin}m"
                            }
                        }
                    } else {
                        if (st.wakeCandidateSinceMs != 0L) why = "wake_candidate_reset"
                        st = st.copy(wakeCandidateSinceMs = 0L)
                    }
                }
            }
        }

        val asleep = st.sleep == SleepState.SLEEPING
        val log = "SLEEP_WINDOW: asleep=$asleep why=$why window=$inWindow lieIn=$inLieIn " +
            "hr=${i.hrNowBpm} mean10=${avgHr?.let { it.toInt().toString() } ?: "n/a"} " +
            "rhr=${i.restingHrBpm}${if (restUsable) "" else "(unusable)"} awakeAbove=${if (restUsable) awakeHr.toInt() else 0} " +
            "samples15=$samples15 awakeEvidence=$awakeEvidence awakeSamples=$awakeSamples drought=${droughtMin}m steps15=${i.steps15} steps60=${i.steps60}"
        return Result(st, asleep, transitioned, why, log)
    }
}
