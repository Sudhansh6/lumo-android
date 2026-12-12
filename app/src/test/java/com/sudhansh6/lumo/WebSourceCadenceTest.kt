package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class WebSourceCadenceTest {
    private val at = 1_800_000_000_000L
    private val profile = WebSiteProfile(host = "", refreshMinutes = 30)
    private val site = WebSource("one", "https://example.test/", addedAt = at - 1,
        lastSyncAt = at, state = WebSourceState.SYNCED, readerRevision = "public-map")

    @Test fun onlyThisSourceSlowsAfterCompletedRoutineReads() {
        var count = 0
        repeat(3) { count = WebSourceCadence.next(count, routine = true, stablePublicRead = true, changed = false) }
        val learned = site.copy(quietPublicRefreshes = count)
        val other = site.copy(id = "two")
        assertEquals(3, count)
        assertFalse(WebSchedule.due(learned, profile, at + 31 * 60_000))
        assertTrue(WebSchedule.due(other, profile, at + 31 * 60_000))
        assertTrue(WebSchedule.due(learned, profile, at + 60 * 60_000))
        assertFalse(WebSourceCadence.slowed(learned.copy(signInAvailable = true)))
        assertFalse(WebSourceCadence.slowed(learned.copy(state = WebSourceState.FAILED)))
    }

    @Test fun freshDataAndReplacementResetWhileManualReadsDoNotTrain() {
        assertEquals(2, WebSourceCadence.next(2, routine = false, stablePublicRead = true, changed = false))
        assertEquals(0, WebSourceCadence.next(3, routine = true, stablePublicRead = false, changed = false))
        assertEquals(0, WebSourceCadence.next(3, routine = false, stablePublicRead = true, changed = true))
        assertEquals(3, WebSourceCadence.next(100, routine = true, stablePublicRead = true, changed = false))
    }
}
