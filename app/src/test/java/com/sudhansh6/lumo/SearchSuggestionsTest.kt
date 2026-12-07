package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchSuggestionsTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day

    @Test fun ranksByFrequencyAndRecency() {
        val stats = mapOf(
            "often/old" to LaunchStat(count = 8, lastMillis = now - 28 * day), // 8 x 1/16 = 0.5
            "few/recent" to LaunchStat(count = 2, lastMillis = now - day),     // ~1.8
            "once/now" to LaunchStat(count = 1, lastMillis = now)              // 1.0
        )
        assertEquals(listOf("few/recent", "once/now", "often/old"), SearchSuggestions.rank(stats, now))
    }

    @Test fun tiesBreakByComponentSoTheRowIsStable() {
        val stats = mapOf("b/x" to LaunchStat(1, now), "a/x" to LaunchStat(1, now))
        assertEquals(listOf("a/x", "b/x"), SearchSuggestions.rank(stats, now))
    }

    @Test fun launchesAccumulateAndRoundTrip() {
        val once = SearchSuggestions.withLaunch(emptyMap(), "com.app/.Main", now - day)
        val twice = SearchSuggestions.withLaunch(once, "com.app/.Main", now)
        assertEquals(LaunchStat(2, now), twice["com.app/.Main"])
        assertEquals(twice, SearchSuggestions.decodeLaunches(SearchSuggestions.encodeLaunches(twice)))
        assertEquals(emptyMap<String, LaunchStat>(), SearchSuggestions.decodeLaunches("garbage\n\tx\ty"))
    }

    @Test fun recentSearchesAreNewestFirstDistinctAndCapped() {
        var recents = emptyList<String>()
        (1..10).forEach { recents = SearchSuggestions.withRecent(recents, "query $it") }
        recents = SearchSuggestions.withRecent(recents, "  QUERY   5 ")
        recents = SearchSuggestions.withRecent(recents, "   ")
        assertEquals(SearchSuggestions.MAX_RECENTS, recents.size)
        assertEquals("QUERY 5", recents.first())
        assertEquals(1, recents.count { it.equals("query 5", ignoreCase = true) })
        assertEquals("query 10", recents[1])
    }
}
