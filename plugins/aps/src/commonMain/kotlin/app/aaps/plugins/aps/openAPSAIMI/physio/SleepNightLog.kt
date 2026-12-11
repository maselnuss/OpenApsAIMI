package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2

/**
 * How long last night was according to [SleepWindowDetector], as a second source beside the health store.
 *
 * The health store can hold only a part of a night (watch on the charger, late sync), and a short night turns on
 * the sleep-debt and poor-sleep protection. The detector's asleep ticks are kept as spans in one preference string,
 * so an app restart does not lose the night, and are read with the same night rule as the health data ([SleepNights]).
 *
 * The detector can also count too long (sofa, watch off in the morning), which switches that protection off after a
 * night that was short. Hence the modes, and OBSERVE as the default. The detector only ever lengthens a night the
 * health store already has; it never creates or shortens one.
 */
internal object SleepNightLog {

    /** Asleep ticks further apart than this start a new span; [SleepNights] joins spans under an hour apart. */
    const val TICK_GAP_MS = 15L * 60L * 1000L

    /** Spans older than this are dropped. */
    const val KEEP_MS = 48L * 60L * 60L * 1000L

    /** A night that ended longer ago than this is not last night any more. */
    const val MAX_AGE_MS = 24L * 60L * 60L * 1000L

    enum class Mode {
        OFF, OBSERVE, ACTIVE;

        companion object {
            /** An unknown or missing value reads as OBSERVE, the safe default: it logs and changes nothing. */
            fun fromKey(key: String?): Mode = entries.firstOrNull { it.name == key } ?: OBSERVE
        }
    }

    data class Decision(val usedHours: Double, val log: String)

    fun decode(stored: String): List<SleepNights.Span> = stored.split(';').mapNotNull { part ->
        val start = part.substringBefore('-').toLongOrNull()
        val end = part.substringAfter('-', "").toLongOrNull()
        if (start == null || end == null || end < start) null else SleepNights.Span(start, end)
    }

    /** [stored] with one more asleep tick at [nowMs]. */
    fun record(stored: String, nowMs: Long): String {
        val spans = decode(stored).filter { it.endMs >= nowMs - KEEP_MS && it.endMs <= nowMs }.toMutableList()
        val last = spans.lastOrNull()
        if (last != null && nowMs - last.endMs <= TICK_GAP_MS) spans[spans.lastIndex] = last.copy(endMs = nowMs)
        else spans.add(SleepNights.Span(nowMs, nowMs))
        return spans.joinToString(";") { "${it.startMs}-${it.endMs}" }
    }

    /** Hours of last night as the detector saw it, or null without a finished enough night. */
    fun detectorHours(stored: String, nowMs: Long): Double? =
        SleepNights.lastNight(decode(stored), nowMs)
            ?.takeIf { it.asleepMs >= SleepNights.MIN_NIGHT_MS && nowMs - it.endMs <= MAX_AGE_MS }
            ?.durationHours

    /** The night length the sleep rules use. [measuredHours] 0 means the health store has no night. */
    fun resolve(mode: Mode, measuredHours: Double, detectorHours: Double?, needHours: Double): Decision {
        if (mode == Mode.OFF || measuredHours <= 0.0) return Decision(measuredHours, "")
        val used = if (mode == Mode.ACTIVE) maxOf(measuredHours, detectorHours ?: measuredHours) else measuredHours
        return Decision(
            used,
            "SLEEP_NIGHT: mode=$mode health=${aimiFmt2(measuredHours)}h " +
                "detector=${detectorHours?.let { aimiFmt2(it) + "h" } ?: "none"} " +
                "need=${aimiFmt2(needHours)}h used=${aimiFmt2(used)}h",
        )
    }
}
