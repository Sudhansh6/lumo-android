package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarSourcesTest {
    private val personal = CalendarSources.Account(CalendarSources.key("example.account", "one@example.test"), "[Test] One", setOf(11, 12))
    private val work = CalendarSources.Account(CalendarSources.key("example.account", "two@example.test"), "[Test] Two", setOf(20))
    private val accounts = listOf(personal, work)

    @Test fun discoverySeparatesPermissionSyncAndProviderFailure() {
        with(CalendarSources) {
            assertEquals(CalendarSources.Availability.PERMISSION_NEEDED, discover(false) { error("must not query without permission") }.availability)
            assertEquals(CalendarSources.Availability.NO_SYNCED_CALENDARS, discover(true) { emptyList() }.availability)
            assertEquals(CalendarSources.Availability.PROVIDER_UNAVAILABLE, discover(true) { error("[Test] provider unavailable") }.availability)
            val loaded = discover(true) { accounts }
            assertEquals(CalendarSources.Availability.READY, loaded.availability)
            assertEquals(accounts, loaded.accounts)
        }
    }

    @Test fun grantsNeverFollowAnotherAccountOrDefaultToAll() {
        assertEquals("1=0", CalendarSources.scope(accounts, emptySet()).where)
        assertEquals("1=0", CalendarSources.scope(accounts, setOf("stale")).where)
        assertEquals("1=0", CalendarSources.scope(listOf(work), setOf(personal.key)).where)
        val selection = CalendarSources.scope(accounts, setOf(personal.key))
        assertEquals("calendar_id IN (?,?)", selection.where)
        assertEquals(listOf("11", "12"), selection.args.toList())
        assertNotEquals(personal.key, CalendarSources.key("different.type", "one@example.test"))
    }

    @Test fun cueDispatchScopeCannotUsePreviousSelectionOrMixFixtureAndRealEvents() {
        var selected = setOf(personal.key)
        fun live() = CalendarSources.eventScope(false) { CalendarSources.scope(accounts, selected) }
        assertEquals(listOf("11", "12", TestData.CALENDAR), live().args.toList())
        selected = setOf(work.key)
        assertEquals(listOf("20", TestData.CALENDAR), live().args.toList())
        selected = emptySet()
        assertTrue(live().where.startsWith("(1=0) AND"))
        val fixture = CalendarSources.eventScope(true) { error("test mode must not read real accounts") }
        assertEquals(listOf(TestData.CALENDAR), fixture.args.toList())
    }

    @Test fun staleIndexedRowsRequireTheEventsCurrentAccountToBeAllowed() {
        assertTrue(CalendarSources.indexedEventAllowed("calendar:31:170000", setOf(31L)))
        assertFalse(CalendarSources.indexedEventAllowed("calendar:31:170000", setOf(21L)))
        assertFalse(CalendarSources.indexedEventAllowed("calendar:31:170000", emptySet()))
        assertFalse(CalendarSources.indexedEventAllowed("calendar:invalid:170000", setOf(31L)))
        assertFalse(CalendarSources.indexedEventAllowed("other:31:170000", setOf(31L)))
    }
}
