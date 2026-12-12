package com.sudhansh6.lumo

/** Shared decisions, not I/O. Clients provide evidence, not a provider or wake command.
 * Android capabilities, consent and the privacy broker remain separate enforcement boundaries. */
internal object MindPolicy {
    private val hidden = setOf("system", "summary", "muted", "quiet")

    /** Same source and freshness contract for the decision model and deeper automatic reasoning.
     * Unknown provenance never becomes coarse location by default. */
    fun modelEvidence(item: Item, policy: HomeSignalPolicy, now: Long, selected: Set<CloudSource>): CloudSource? {
        if (!policy.admitsAutomaticModel(item) || !policy.visible(item, now) || item.facts.any { it in hidden }) return null
        val source = when (item.source) {
            "mail" -> CloudSource.MAIL
            "calendar" -> CloudSource.CALENDAR
            "note" -> CloudSource.NOTES
            "notification" -> CloudSource.NOTIFICATIONS
            "web" -> CloudSource.WEB_MESSAGES
            "device" -> CloudSource.COARSE_PLACE
            else -> return null
        }
        return source.takeIf { it in selected }
    }

    enum class Wake { QUIET, DECISION_ESCALATED, ARRIVAL, ROUTINE, MORNING, PERIODIC_REVIEW }

    fun homeWake(elapsed: Long, hour: Int, escalation: Boolean, arrival: Boolean,
                 routine: Boolean, refreshNeeded: () -> Boolean): Wake = when {
        elapsed < 15 * 60_000 -> Wake.QUIET
        escalation -> Wake.DECISION_ESCALATED
        arrival -> Wake.ARRIVAL
        routine -> Wake.ROUTINE
        hour == 7 && elapsed >= 4 * 3_600_000 -> Wake.MORNING
        elapsed >= 6 * 3_600_000 && refreshNeeded() -> Wake.PERIODIC_REVIEW
        else -> Wake.QUIET
    }
}
