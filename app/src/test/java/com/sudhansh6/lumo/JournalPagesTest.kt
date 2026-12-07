package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/** U28 one Journal. All data is invented. */
class JournalPagesTest {
    private fun page(id: String, title: String, parent: String?, order: Int, space: String = "p-root") =
        NotePage(id, title, parent, order, space, "", 0L, null, NotePageFormat.PRIVACY_LOCAL)

    @Test fun journalTitles() {
        assertTrue(JournalPages.isJournalTitle("Daily Journal"))
        assertTrue(JournalPages.isJournalTitle("  daily   JOURNAL "))
        assertTrue(JournalPages.isJournalTitle("Journal"))
        assertTrue(JournalPages.isJournalTitle("📓 Daily Journal"))
        assertFalse(JournalPages.isJournalTitle("Journal ideas"))
        assertFalse(JournalPages.isJournalTitle("Recipes"))
    }

    @Test fun journalSpacesAreHiddenAndThePinWins() {
        val spaces = listOf(NoteSpace("p-a", "Recipes", 0), NoteSpace("p-b", "Daily Journal", 1), NoteSpace("p-c", "Journal", 2))
        assertEquals(setOf("p-b", "p-c"), JournalPages.journalSpaceIds(spaces, null))
        assertEquals("p-b", JournalPages.pick(spaces, null)?.id)
        // Pinned on upgrade: a later rename keeps it the journal, and it stays off the tabs.
        val renamed = listOf(NoteSpace("p-a", "Recipes", 0), NoteSpace("p-b", "My days", 1))
        assertEquals("p-b", JournalPages.pick(renamed, "p-b")?.id)
        assertEquals(setOf("p-b"), JournalPages.journalSpaceIds(renamed, "p-b"))
        // A pin to a deleted Space falls back to the titles.
        assertEquals("p-c", JournalPages.pick(listOf(NoteSpace("p-c", "Journal", 0)), "p-gone")?.id)
        assertNull(JournalPages.pick(listOf(NoteSpace("p-a", "Recipes", 0)), null))
    }

    @Test fun monthTitlesParse() {
        assertEquals(YearMonth.of(2024, 11), JournalPages.monthOf("November 2024"))
        assertEquals(YearMonth.of(2024, 11), JournalPages.monthOf("november 2024"))
        assertEquals(YearMonth.of(2024, 11), JournalPages.monthOf("Nov 2024"))
        assertEquals(YearMonth.of(2025, 3), JournalPages.monthOf("2025-03"))
        assertEquals(YearMonth.of(2025, 3), JournalPages.monthOf("🗓️ March, 2025"))
        assertNull(JournalPages.monthOf("Trip ideas 2024"))
        assertNull(JournalPages.monthOf("November"))
        assertNull(JournalPages.monthOf(""))
    }

    @Test fun monthPagesPreferTheShallowest() {
        val pages = listOf(
            page("p-root", "Daily Journal", null, 0),
            page("p-nov", "November 2024", "p-root", 0),
            page("p-dec", "December 2024", "p-root", 1),
            page("p-deep", "November 2024", "p-nov", 0), // a child that repeats the title
            page("p-note", "Packing list", "p-dec", 0)
        )
        val months = JournalPages.monthPages(NotePageTree(pages, "p-root"), pages)
        assertEquals(mapOf(YearMonth.of(2024, 11) to "p-nov", YearMonth.of(2024, 12) to "p-dec"), months.mapValues { it.value.id })
    }

    @Test fun newMonthGoesFirstWhenMonthsRunNewestFirst() {
        val newestFirst = listOf(YearMonth.of(2024, 12) to 0, YearMonth.of(2024, 11) to 1, YearMonth.of(2024, 10) to 2)
        assertEquals(-1, JournalPages.newMonthOrder(newestFirst, YearMonth.of(2025, 1)))
        val oldestFirst = listOf(YearMonth.of(2024, 10) to 0, YearMonth.of(2024, 11) to 1)
        assertNull(JournalPages.newMonthOrder(oldestFirst, YearMonth.of(2025, 1)))
        assertNull(JournalPages.newMonthOrder(emptyList(), YearMonth.of(2025, 1)))
    }

    @Test fun linksStayInline() {
        val link = JournalPages.linkText(page("p-1a2b", "Plan [draft]\nv2", "p-nov", 0))
        assertEquals("[Plan draft v2](lumo-page:p-1a2b) ", link)
        assertEquals("p-1a2b", PageLinks.id("lumo-page:p-1a2b"))
    }
}
