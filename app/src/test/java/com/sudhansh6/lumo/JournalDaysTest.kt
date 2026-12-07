package com.sudhansh6.lumo

import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The continuous journal feed (NOTE-2, NOTE-5, NOTE-9). All entries are invented. */
class JournalDaysTest {
    private val today = LocalDate.parse("2026-11-19")
    private val journal = Journal.parse(
        "@2026-09-30\nold\n\n@2026-10-02\nfirst\n\n@2026-10-15\n\n@2026-11-01\nnov\n\n@2026-11-18\nyesterday\n\n@2026-11-19\n\n"
    )
    private val index = JournalDays.index(journal)
    private fun dates(vararg values: String) = values.map(LocalDate::parse)

    @Test fun feedIsNewestFirstWithTodayOnTopAndSkipsEmptyDays() {
        assertEquals(dates("2026-11-19", "2026-11-18", "2026-11-01", "2026-10-02", "2026-09-30"), JournalDays.days(index, today, thisMonth = false))
    }

    @Test fun todayIsAlwaysThereEvenInAnEmptyJournal() {
        assertEquals(listOf(today), JournalDays.days(JournalDays.index(Journal()), today, thisMonth = false))
    }

    @Test fun futureDaysNeverOutrankToday() {
        val withFuture = JournalDays.index(Journal.parse("@2026-11-18\nyesterday\n\n@2026-12-25\nplanned\n"))
        assertEquals(today, JournalDays.days(withFuture, today, false).first())
        assertTrue(LocalDate.parse("2026-12-25") !in JournalDays.days(withFuture, today, false))
    }

    @Test fun thisMonthFiltersToTodaysMonth() {
        assertEquals(dates("2026-11-19", "2026-11-18", "2026-11-01"), JournalDays.days(index, today, thisMonth = true))
    }

    @Test fun monthsAreNewestFirstWithEntryCountsAndSkipEmptyDays() {
        val months = JournalDays.months(index)
        assertEquals(listOf(YearMonth.of(2026, 11), YearMonth.of(2026, 10), YearMonth.of(2026, 9)), months.map { it.month })
        assertEquals(listOf(2, 1, 1), months.map { it.entries })
        assertEquals(LocalDate.parse("2026-11-18"), months.first().latest)
    }

    @Test fun aPageHoldsOnlyItsDays() {
        val page = journal.only(dates("2026-11-18", "2026-11-01").toSet())
        assertEquals(dates("2026-11-01", "2026-11-18"), page.sections.map { it.date })
        assertEquals("yesterday", page.sections.last().body.trim())
    }

    @Test fun jumpingToAnOldDayLoadsThroughItAndAPageBeyond() {
        val days = (0L until 60L).map { today.minusDays(it) }
        assertEquals(1 + JournalDays.PAGE_DAYS, JournalDays.loadedFor(days, today, JournalDays.PAGE_DAYS))
        assertEquals(30, JournalDays.loadedFor(days, today, 30)) // never unloads
        assertEquals(41 + JournalDays.PAGE_DAYS, JournalDays.loadedFor(days, today.minusDays(40), JournalDays.PAGE_DAYS))
        // A day between entries lands on the next older one; never more than every day.
        assertEquals(days.size, JournalDays.loadedFor(days, today.minusDays(400), JournalDays.PAGE_DAYS))
    }

    @Test fun shortRunsStayOneEditor() {
        assertEquals(listOf("a\nb"), JournalDays.chunks("a\nb"))
    }

    @Test fun longRunsSplitIntoBoundedChunksThatJoinBackExactly() {
        val text = (1..1_000).joinToString("\n") { if (it % 50 == 0) "" else "[Test] line $it" }
        val chunks = JournalDays.chunks(text)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.split('\n').size <= JournalDays.CHUNK_LINES })
        assertEquals(text, chunks.joinToString("\n"))
        // Breaks prefer the paragraph gap near the limit, so chunks end on a blank line.
        assertTrue(chunks.dropLast(1).all { it.split('\n').last().isBlank() })
    }

    @Test fun longRunsWithoutBlankLinesSplitAtTheLimit() {
        val text = (1..300).joinToString("\n") { "[Test] $it" }
        val chunks = JournalDays.chunks(text)
        assertEquals(listOf(120, 120, 60), chunks.map { it.split('\n').size })
        assertEquals(text, chunks.joinToString("\n"))
    }
}
