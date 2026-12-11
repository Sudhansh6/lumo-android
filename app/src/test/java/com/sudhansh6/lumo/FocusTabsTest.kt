package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusTabsTest {
    private val work = Focus("project", "[Test] Project", 3)
    private val trip = Focus("trip", "[Test] Trip", 1)
    private val unpinned = Focus("journal", "[Test] Journal", 2, pinned = false)
    private val saved = listOf(work, unpinned, trip)

    @Test fun consistentOrderedIdsIncludeOnlyPinnedAndSelectedUnpinned() {
        assertEquals(listOf(null, "project", "trip"), FocusTabs.snapshot(saved, null).stops)
        assertEquals(listOf(null, "project", "trip", "journal"), FocusTabs.snapshot(saved, unpinned.id).stops)
        assertEquals(listOf(null, "project", "trip"), FocusTabs.snapshot(saved, work.id).stops)
        assertEquals(listOf(null), FocusTabs.snapshot(emptyList(), null).stops)
        val home = saved.map { FocusCard(it.id, it.title, "project", "", pinned = it.pinned) }
        assertEquals(FocusTabs.snapshot(saved, unpinned.id).focuses.map(Focus::id),
            FocusTabs.ordered(home, unpinned.id, FocusCard::id, FocusCard::pinned).map(FocusCard::id))
    }

    @Test fun deletionOrInvalidSelectionCannotLeaveGhostOrCommitStalePagerIndex() {
        val before = FocusTabs.snapshot(saved, unpinned.id)
        val after = FocusTabs.snapshot(saved - unpinned, unpinned.id)
        assertNull(after.selected)
        assertEquals(listOf(null, "project", "trip"), after.stops)
        assertNull(FocusTabs.settle(before.stops, after.stops, 2, 3))
        assertNull(FocusTabs.settle(after.stops, after.stops, 1, 1))
    }

    @Test fun completedNavigationUsesTheSameStableIdentityInEitherDirection() {
        val tabs = FocusTabs.snapshot(saved, work.id).stops
        assertEquals(FocusTabs.Settled("trip"), FocusTabs.settle(tabs, tabs, 1, 2))
        assertEquals(FocusTabs.Settled("project"), FocusTabs.settle(tabs, tabs, 2, 1))
        assertEquals(FocusTabs.Settled(null), FocusTabs.settle(tabs, tabs, 1, 0))
    }
    @Test fun rapidReplayMustMatchTheCurrentSelectionAndLatestAdjacency() {
        val latest = FocusTabs.snapshot(listOf(trip, work, unpinned), work.id)
        assertEquals(FocusTabs.Settled("trip"), FocusTabs.neighbor(latest, work.id, -1))
        assertNull(FocusTabs.neighbor(latest, work.id, 1))
        assertNull(FocusTabs.neighbor(latest, trip.id, -1))
        assertNull(FocusTabs.neighbor(latest, work.id, -2))
        assertNull(FocusTabs.neighbor(FocusTabs.snapshot(listOf(work), work.id), trip.id, -1))
        assertEquals(FocusTabs.Settled(null), FocusTabs.neighbor(FocusTabs.snapshot(listOf(work), work.id), work.id, -1))
    }
}
