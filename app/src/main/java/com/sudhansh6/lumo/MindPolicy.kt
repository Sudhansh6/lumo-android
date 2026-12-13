package com.sudhansh6.lumo

/** Shared decisions, not I/O. Clients provide evidence, not a provider or wake command.
 * Android capabilities, consent and the privacy broker remain separate enforcement boundaries. */
internal object MindPolicy {
    private val hidden = setOf("system", "summary", "muted", "quiet")

    /** A sync spinner, login status or duplicate notification is not new evidence for Home. */
    fun launcherWake(topic: String): LauncherWake? = when (topic) {
        "notification.posted", "notification.removed", "notification.feed.changed", "calendar.changed",
        "note.saved", "note.edited", "notes.synced", "note.deleted", "notes.imported", "transcript.ready",
        "battery.outing.changed", "recipes.changed" -> LauncherWake.SOURCE
        "clock.changed" -> LauncherWake.CLOCK
        "time.tick" -> LauncherWake.HEARTBEAT
        "device.arrived" -> LauncherWake.ARRIVAL
        "launcher.config.changed" -> LauncherWake.CONFIG
        else -> LauncherWake.SOURCE.takeIf { MindSourceEvidence.topic(topic) }
    }

    fun websiteDue(source: WebSource, profile: WebSiteProfile, now: Long): Boolean {
        val lastRead = maxOf(source.lastTriedAt, source.lastSyncAt)
        return now >= lastRead && now - lastRead >= WebSourceCadence.interval(profile, source) - 2 * 60_000L
    }

    fun automaticWebsiteRefresh(source: WebSource, profile: WebSiteProfile, scope: String, metered: Boolean, now: Long): Boolean =
        source.state != WebSourceState.NEEDS_SIGN_IN && !profile.quotes && websiteDue(source, profile, now) && when (scope) {
            WebSchedule.UNMETERED -> !metered
            WebSchedule.ANY -> profile.anyNetwork
            WebSchedule.WAKE -> profile.anyNetwork || !metered
            else -> false
        }

    fun websiteWorkNetwork(scope: String, profile: WebSiteProfile): androidx.work.NetworkType =
        if (scope == WebSchedule.UNMETERED || !profile.anyNetwork) androidx.work.NetworkType.UNMETERED
        else androidx.work.NetworkType.CONNECTED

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
