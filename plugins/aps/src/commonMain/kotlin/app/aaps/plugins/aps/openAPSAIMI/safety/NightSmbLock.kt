package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample

/**
 * No SMB at night while the glucose is low, unless the rise is fast or a meal is declared. The same idea as the
 * night mode of the Boost fork (SMB off at night below target + 27 mg/dL), built on [RiseReferenceCap].
 *
 * ## Why
 *
 * 28 nights (13.11. to 10.12.2026): 14 had a low under 70 mg/dL, all 16 episodes began between 22:00 and 04:00,
 * mostly after a series of 0.5 to 0.8 U SMBs given in the evening or at 01:00 to 03:00. The existing night
 * logic of AIMI starts at 23:00 (MPC, sleep guard) and knows a declared sleep note, but no common window.
 *
 * ## Rule
 *
 * The lock is in force in the night window, from [DEFAULT_START] to [DEFAULT_END] by default (local time, both settable as hh:mm), or
 * while the person is asleep (declared sleep note or live detection). It uses [RiseReferenceCap] with floor 0 and
 * the release glucose `target + offset`: under that glucose, with no declared meal and no fast rise, an SMB is
 * limited to the classic dose `(min(minPredBG, eventualBG) - target) / ISF` (which is 0 when the forecast is not
 * above target). A fast rise (the shared gate) or a declared meal lifts it, so a late dinner is not held back.
 */
internal object NightSmbLock {

    const val DEFAULT_START = "21:00"
    const val DEFAULT_END = "07:00"
    const val DEFAULT_OFFSET_MGDL = 27.0

    /** Mode of the lock; any unknown text reads as OBSERVE, which never changes a dose. */
    enum class Mode { OFF, OBSERVE, ACTIVE;

        companion object {
            fun fromKey(value: String?): Mode = entries.firstOrNull { it.name == value } ?: OBSERVE
        }
    }

    /**
     * "hh:mm" (also "h:mm" or "hh.mm") as minutes after local midnight, 0 to 1439. Anything else gives [defaultText]
     * read the same way, so a typing mistake never switches the lock off.
     */
    fun parseMinutes(text: String?, defaultText: String): Int =
        parseOrNull(text) ?: parseOrNull(defaultText) ?: 0

    private fun parseOrNull(text: String?): Int? {
        val parts = text?.trim()?.split(':', '.') ?: return null
        if (parts.size != 2) return null
        val h = parts[0].trim().toIntOrNull() ?: return null
        val m = parts[1].trim().toIntOrNull() ?: return null
        return if (h in 0..23 && m in 0..59) h * 60 + m else null
    }

    /**
     * [minuteOfDay] (0 to 1439, local) is inside the window from [startMin] to [endMin] (minutes after midnight). A start
     * equal to the end is an empty window. The window may cross midnight.
     */
    fun windowActive(minuteOfDay: Int, startMin: Int, endMin: Int): Boolean {
        if (startMin == endMin) return false
        return if (startMin < endMin) minuteOfDay in startMin until endMin else minuteOfDay >= startMin || minuteOfDay < endMin
    }

    /**
     * The lock for this tick, or null when it is off or neither the window nor sleep applies. Its
     * [RiseReferenceCap.Result.mode] is [mode]: only [Mode.ACTIVE] changes a dose.
     */
    fun evaluate(
        mode: Mode,
        windowActive: Boolean,
        asleep: Boolean,
        bg: Double,
        samples: List<TimestampedBgSample>,
        minPredBg: Double?,
        eventualBg: Double?,
        targetBg: Double,
        isf: Double,
        mealDeclared: Boolean,
        offset: Double = DEFAULT_OFFSET_MGDL,
        gate: RiseReferenceCap.Gate = RiseReferenceCap.Gate(),
    ): RiseReferenceCap.Result? {
        if (mode == Mode.OFF || !(windowActive || asleep)) return null
        val capMode = if (mode == Mode.ACTIVE) RiseReferenceCap.Mode.ACTIVE else RiseReferenceCap.Mode.OBSERVE
        return RiseReferenceCap.evaluate(
            mode = capMode,
            bg = bg,
            samples = samples,
            minPredBg = minPredBg,
            eventualBg = eventualBg,
            targetBg = targetBg,
            isf = isf,
            mealDeclared = mealDeclared,
            floorU = 0.0,
            releaseBg = targetBg + offset.coerceAtLeast(0.0),
            gate = gate,
        )
    }
}
