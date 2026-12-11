package com.sudhansh6.lumo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FocusRefreshTest {
    private val focus = Focus("id", "Kiln", 7)

    @Test fun automaticCoverageIsShownWithoutConfusingItWithRefreshOrUnlock() {
        val today = java.time.LocalDate.of(2030, 9, 2)
        val coverage = "Notes: no match · Email: unavailable · Chat-list previews: unavailable."
        val ready = FocusModel(focus, localCoverage = coverage, dates = FocusDates(today, today))
        fun status(model: FocusModel? = ready, unlocked: Boolean = true, automatic: Boolean = true, manual: FocusRefreshStatus? = null) =
            focusCollectionStatus(model, unlocked, automatic, manual, today)
        assertEquals("Checking saved copies…", status(model = null).title)
        assertEquals("No related items found in saved copies", status().title)
        assertEquals(coverage, status().detail)
        assertNull(status(unlocked = false).detail)
        assertEquals("Automatic collection is off", status(automatic = false).title)
        val running = FocusRefreshStatus(FocusRefreshRun(focus, savedOnly = true))
        assertEquals("Refreshing this focus", status(automatic = false, manual = running).title)
        val afterGrantChange = ready.withoutSource("email")
        assertNull(afterGrantChange.localCoverage)
        assertEquals("Checking saved copies…", status(model = afterGrantChange).title)
        assertTrue(HomeRenderer.focusItems(emptyList(), status().title, java.time.ZoneOffset.UTC, status().detail).contains("Email: unavailable"))
    }

    @Test fun statusIsImmediateAndPerFocusIncludingTheWaitForTheMutex() = runTest {
        val book = FocusRefreshes()
        val lock = Mutex(locked = true)
        var called = 0
        book.start(this, focus, false) { run -> lock.withLock {
            called++
            assertEquals(UsageOrigin.USER, usageOrigin())
            book.update(run) { it.copy(stage = "Ranking related items") }
        } }
        val waiting = book.state.value.getValue(focus.id)
        assertTrue(waiting.active)
        assertEquals("Waiting to check saved copies", waiting.stage)
        book.start(this, focus.copy(pinned = false), true) { error("duplicate run") }
        val other = focus.copy(id = "another")
        book.start(this, other, true) { run -> book.update(run) { it.copy(local = "other result") } }
        testScheduler.runCurrent()
        assertEquals(waiting, book.state.value[focus.id])
        assertEquals("other result", book.state.value[other.id]?.local)
        assertEquals(0, called)
        lock.unlock(); testScheduler.runCurrent()
        assertEquals(1, called)
        assertFalse(book.state.value.getValue(focus.id).active)
        assertNull(book.state.value.getValue(focus.id).stage)
    }

    @Test fun revokeClearsLocalFactsButDoesNotCancelTheObserverProducingFreshCopies() = runTest {
        val book = FocusRefreshes()
        val completed = CompletableDeferred<Unit>()
        book.start(this, focus, false) { run ->
            book.update(run) { it.copy(local = "3 matched", coverage = "Notes: matched", sync = "queued") }
            completed.await()
            book.update(run) { it.copy(local = "0 matched", coverage = "Notes: no match", sync = "refreshed") }
        }
        testScheduler.runCurrent(); book.invalidate("email")
        val waiting = book.state.value.getValue(focus.id)
        assertTrue(waiting.active); assertNull(waiting.coverage); assertNotEquals("3 matched", waiting.local)
        assertEquals("queued", waiting.sync)
        completed.complete(Unit); testScheduler.runCurrent()
        assertEquals("0 matched", book.state.value[focus.id]?.local)
        assertEquals("refreshed", book.state.value[focus.id]?.sync)
        book.invalidate(null)
        assertTrue(book.state.value.isEmpty())
    }

    @Test fun editsLockAndLateCallbacksNeverRepopulateAnOldRun() = runTest {
        val book = FocusRefreshes()
        book.start(this, focus, false) { awaitCancellation() }
        val first = book.state.value.getValue(focus.id).run
        val renamed = focus.copy(title = "Cabin")
        book.retain(listOf(renamed))
        book.start(this, renamed, false) { awaitCancellation() }
        val second = book.state.value.getValue(focus.id).run
        book.update(first) { it.copy(coverage = "obsolete") }
        book.discard(first)
        assertSame(second, book.state.value[focus.id]?.run)
        assertNull(book.state.value[focus.id]?.coverage)
        book.invalidate(null)
        book.update(second) { it.copy(sync = "obsolete") }
        assertTrue(book.state.value.isEmpty())
    }

    @Test fun connectorWaitDoesNotOwnTheScanLockAndOnlyConfirmedFreshRescans() = runTest {
        for (fresh in listOf(true, false)) {
            val scans = mutableListOf<Boolean>()
            val reports = mutableListOf<String>()
            val lock = Mutex()
            performFocusRefresh(false, { true }, { cloud -> lock.withLock { scans += cloud } }, reports::add) { report ->
                assertTrue(lock.tryLock()); lock.unlock()
                report("queued"); report(if (fresh) "refreshed" else "still queued"); fresh
            }
            assertEquals(if (fresh) listOf(true, true) else listOf(true), scans)
            assertEquals(if (fresh) "refreshed" else "still queued", reports.last())
        }
    }

    @Test fun savedCopiesAreStrictlyOfflineAndManualModeNeverQueuesOrFollowsUp() = runTest {
        val scans = mutableListOf<Boolean>()
        val reports = mutableListOf<String>()
        performFocusRefresh(true, { error("no connector policy lookup needed") }, { scans += it }, reports::add) { error("offline enqueued") }
        assertEquals(listOf(false), scans); assertTrue(reports.isEmpty())
        performFocusRefresh(false, { false }, { scans += it }, reports::add) { error("manual enqueued") }
        assertEquals(listOf(false, true), scans); assertTrue(reports.single().contains("manual"))
        var allowed = true
        performFocusRefresh(false, { allowed }, { scans += it }, reports::add) { allowed = false; true }
        assertEquals(listOf(false, true, true), scans)
    }

    @Test fun groundedAliasesRerunTheCanonicalLookupButManualReprojectionDoesNot() = runTest {
        val base = FocusSources.terms(focus.title)
        val profile = FocusProfiles.local(focus.title, base)
        val anchor = FocusItem("calendar:1", FocusKind.PLAN, "Kiln", "Destination: Glass Slope", "calendar", score = 1f)
        val canonical = FocusItem("page:2", FocusKind.PAGE, "Glass Slope", source = "notes")
        for (discover in listOf(true, false)) {
            val lookups = mutableListOf<List<String>>()
            val result = collectFocusPasses(profile, base, discover, { aliases ->
                lookups += aliases
                if ("glass slope" in aliases) listOf(canonical) else emptyList()
            }, { p, rows -> FocusModel(focus, items = rows + anchor, profile = p) })
            assertEquals(if (discover) listOf(emptyList(), listOf("glass slope")) else listOf(emptyList<String>()), lookups)
            assertEquals(discover, canonical in result.items)
        }
    }

    @Test fun aLostGrantRemovesItsRowsAndInferencesWithoutBlankingIndependentResults() {
        val email = FocusItem("mail", FocusKind.STAY, "Old copy", source = "email")
        val notes = FocusItem("page:1", FocusKind.NOTE, "Saved note", source = "notes")
        val photo = FocusItem("photo:2", FocusKind.PHOTO, "Date-based", source = "photos")
        val old = FocusModel(focus, items = listOf(email, notes), maybe = listOf(photo), gaps = listOf("Old dates"), related = focus.copy(id = "x"))
        assertSame(old, old.withoutSource("messages"))
        val redacted = old.withoutSource("email")
        assertTrue(redacted.gathering); assertEquals(listOf(notes), redacted.items)
        assertTrue(redacted.maybe.isEmpty()); assertTrue(redacted.gaps.isEmpty()); assertNull(redacted.related)
    }

    @Test fun resultCountsUniqueSourceRowsAndDistinguishesAChangedClassification() {
        val row = FocusItem("page:1", FocusKind.NOTE, "Saved note")
        val derived = row.copy(id = "task:page:1:send", kind = FocusKind.TODO)
        val own = derived.copy(source = "own")
        val model = FocusModel(focus, items = listOf(row, row, derived, own))
        val before = FocusMatches.from(model)!!
        assertEquals("1 matched · 0 maybe related · No change to matches", before.summary(before))
        assertEquals("0 matched · 1 maybe related", FocusMatches.from(model.copy(items = emptyList(), maybe = listOf(row)))!!.summary(before))
        assertEquals("0 matched · 0 maybe related", FocusMatches.from(FocusModel(focus))!!.summary(null))
        assertNull(FocusMatches.from(model.copy(unavailable = true)))
        assertNull(FocusMatches.from(model.copy(gathering = true)))
    }
}
