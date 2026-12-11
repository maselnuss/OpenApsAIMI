package app.aaps.plugins.aps.openAPSAIMI.physio

/**
 * The resting heart rate the dose path compares a live heart rate with.
 *
 * `HealthContextRepository` used to take the **lowest** of the morning readings of the last days. One
 * bad day was enough: on a real device that lowest value read 32, 33, 61, 41 and 31 bpm on
 * consecutive days, while every other day in the window was 61 bpm or more (the seven-day minimum
 * stood at 61 for days when no outlier was in the window). Readings under 35 bpm are not even valid by
 * [RHRDataMTR.hasValidData], and the feature extractor already drops them, but the lowest-value rule
 * ran on the unfiltered list.
 *
 * Every consumer that reads "heart rate above resting" then saw a normal heart rate as a large
 * elevation (the morning stress classifier fires above resting + 12 bpm), and the wearable sleep
 * detector, which needs a heart rate within resting + 12 bpm, could never fire.
 *
 * The median of the valid readings does not follow one outlier day, and the result is never below
 * [FLOOR_BPM].
 */
internal object MorningRestingHeartRate {

    /** Lowest resting heart rate this ever returns. */
    const val FLOOR_BPM = 50

    /** Median of the valid readings, not below [FLOOR_BPM], or null when there is no valid reading. */
    fun of(readings: List<RHRDataMTR>): Int? {
        val sorted = readings.filter { it.hasValidData() }.map { it.bpm }.sorted()
        if (sorted.isEmpty()) return null
        val mid = sorted.size / 2
        val median = if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid] + 1) / 2
        return median.coerceAtLeast(FLOOR_BPM)
    }
}

/**
 * How much sleep counts as enough when the sleep debt is worked out.
 *
 * The debt was `7.5 h - last night`, so any night under 6.5 h made a debt of an hour or more, which
 * turns on the sleep-debt pattern. For a person who often sleeps five to six hours that was the usual
 * state, not an exception. The need is 5.5 h, the same figure the poor-sleep rule has always used
 * (`AIMIPhysioContextEngineMTR`), so a night of 5.5 h or more is no debt, and the debt reaches the 60
 * minutes the sleep-debt pattern asks for only under 4.5 h.
 *
 * This does not switch the pattern off for every short night: it also fires on `poorSleepDetected`,
 * which is a night under 5.5 h, a low efficiency or quality score, high fragmentation or a low sleep
 * z-score. Those inputs are unchanged here.
 *
 * The need is a setting (default [HOURS]); the sleep debt and the poor-sleep duration rule both read it.
 */
internal object PhysioSleepNeed {

    const val HOURS = 5.5

    /** Minutes of sleep missing against [HOURS]; never negative. */
    fun debtMinutes(durationHours: Double, needHours: Double = HOURS): Int = ((needHours - durationHours) * 60).toInt().coerceAtLeast(0)
}
