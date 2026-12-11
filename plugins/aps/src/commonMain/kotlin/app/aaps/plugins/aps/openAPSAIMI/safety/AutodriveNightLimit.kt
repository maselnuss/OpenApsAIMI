package app.aaps.plugins.aps.openAPSAIMI.safety

/**
 * When Autodrive treats the tick as "night".
 *
 * ## Why
 *
 * The night flag of Autodrive was the clock: `hour >= 23 || hour < 6`, with no setting. In that mode the MPC
 * solver may give at most 0.5 U per step in total and pays 150 instead of 10 to 20 for insulin, so on a rise
 * it proposed the same 0.29 U every 5 minutes from 154 to 237 mg/dL (15.12.2026, 23:56 to 00:26, awake, after
 * beer and nuts). The phone log of 08. to 16.12. shows it: the dose Autodrive let through was never above
 * 0.50 U between 23:00 and 03:00, and up to 1.35 U between 11:00 and 22:00. The clock does not know whether
 * the person sleeps, so a late meal in an evening that goes on past 23:00 was treated like deep sleep.
 * The same flag also switches off the hyper trajectory release (`HyperTrajectoryReleaseEvaluator`: "night").
 *
 * ## Rule ([Mode.ACTIVE])
 *
 * Night only while the person is asleep (declared sleep note or live sleep detection) and **not** in a
 * confirmed rise ([riseReleased]). A person who sits still on the sofa reads as asleep to the detector (heart
 * rate and steps look the same), so the rise is the net under it: from [DEFAULT_RELEASE_BG] on, with the 5-minute
 * change and the 15-minute mean both at least [RELEASE_DELTA], the tick runs as a day tick. Replay on 23 nights
 * (03.12. to 16.12.2026, 1797 night ticks): 15 such rises, 8 of them followed by a peak of +40 or more and 2 by a
 * low under 70 within 3 hours.
 *
 * [Mode.OBSERVE] keeps the clock rule and writes what [Mode.ACTIVE] would have done; [Mode.OFF] keeps the clock rule.
 */
internal object AutodriveNightLimit {

    /** Glucose from which a confirmed rise lifts the night limit (settable). */
    const val DEFAULT_RELEASE_BG = 140.0

    /** The rise that lifts it: change over 5 minutes and mean change per 5 minutes over 15 minutes, mg/dL. */
    const val RELEASE_DELTA = 7.0

    enum class Mode { OFF, OBSERVE, ACTIVE;

        companion object {
            /** Any unknown text reads as [OBSERVE]: it keeps the clock rule that was there before. */
            fun fromKey(value: String?): Mode = entries.firstOrNull { it.name == value } ?: OBSERVE
        }
    }

    /**
     * @property active the night limits apply to this tick
     * @property wouldBeActive what [Mode.ACTIVE] would decide; null when the sleep detection did not run ([Mode.OFF])
     */
    data class Decision(
        val mode: Mode,
        val active: Boolean,
        val clockNight: Boolean,
        val asleep: Boolean?,
        val released: Boolean,
        val wouldBeActive: Boolean?,
    ) {
        fun logLine(bg: Double, hourOfDay: Int, releaseBg: Double): String =
            "NIGHT_LIMIT: mode=$mode active=$active clock=$clockNight asleep=${asleep ?: "n/a"} released=$released " +
                "would_be=${wouldBeActive ?: "n/a"} bg=${bg.toInt()} release_bg=${releaseBg.toInt()} hour=$hourOfDay"
    }

    /** The old fixed window of Autodrive, 23:00 to 06:00 local. */
    fun clockNight(hourOfDay: Int): Boolean = hourOfDay >= 23 || hourOfDay < 6

    /** A confirmed rise at or above [releaseBg]: [RiseReferenceCap.Features.delta] and `avg15` both at least [RELEASE_DELTA]. */
    fun riseReleased(bg: Double, features: RiseReferenceCap.Features?, releaseBg: Double): Boolean =
        bg.isFinite() && bg >= releaseBg && features != null &&
            features.delta >= RELEASE_DELTA && features.avg15 >= RELEASE_DELTA

    /** @param asleep called at most once, and not at all for [Mode.OFF], so the sleep detection runs only when it is needed */
    fun decide(
        mode: Mode,
        hourOfDay: Int,
        bg: Double,
        releaseBg: Double,
        features: RiseReferenceCap.Features?,
        asleep: () -> Boolean,
    ): Decision {
        val clock = clockNight(hourOfDay)
        if (mode == Mode.OFF) return Decision(mode, clock, clock, null, false, null)
        val sleeping = asleep()
        val released = riseReleased(bg, features, releaseBg)
        val proposed = sleeping && !released
        return Decision(mode, if (mode == Mode.ACTIVE) proposed else clock, clock, sleeping, released, proposed)
    }
}
