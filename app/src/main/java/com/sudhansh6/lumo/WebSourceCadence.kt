package com.sudhansh6.lumo

/** Local feedback for the Mind's scheduled public reader refreshes, not a provider permission. */
internal object WebSourceCadence {
    private const val QUIET_LIMIT = 3
    private const val MINUTE = 60_000L
    private const val MAX_EXTRA = 2 * 60 * MINUTE

    fun next(before: Int, routine: Boolean, stablePublicRead: Boolean, changed: Boolean): Int = when {
        !stablePublicRead || changed -> 0
        !routine -> before.coerceIn(0, QUIET_LIMIT)
        else -> (before.coerceIn(0, QUIET_LIMIT) + 1).coerceAtMost(QUIET_LIMIT)
    }

    fun slowed(source: WebSource): Boolean =
        source.state == WebSourceState.SYNCED && !source.signInAvailable && source.readerRevision.isNotBlank() &&
            source.quietPublicRefreshes >= QUIET_LIMIT

    fun interval(profile: WebSiteProfile, source: WebSource): Long {
        val base = profile.refreshMinutes.coerceAtLeast(15) * MINUTE
        return if (slowed(source)) base + base.coerceAtMost(MAX_EXTRA) else base
    }
}
