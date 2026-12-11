package app.aaps.plugins.aps.openAPSAIMI.safety

/**
 * The three states of one of our own functions (the "Rise & recovery" card, formerly "Boost in AIMI"): off, observe (log only, never changes a dose) or active.
 * Any unknown text reads as [OBSERVE], so a damaged setting never changes a dose.
 */
internal enum class AimiFeatureMode {
    OFF, OBSERVE, ACTIVE;

    companion object {
        fun fromKey(value: String?): AimiFeatureMode = entries.firstOrNull { it.name == value } ?: OBSERVE
    }
}
