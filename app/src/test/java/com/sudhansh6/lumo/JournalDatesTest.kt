package com.sudhansh6.lumo

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOTE-3: natural dates become @date markers. All entries are invented. */
class JournalDatesTest {
    private val today = LocalDate.parse("2026-11-19") // a Thursday
    private fun d(value: String) = LocalDate.parse(value)

    @Test fun recognizesDatesWrittenNaturally() {
        val cases = mapOf(
            "Today" to "2026-11-19", "yesterday" to "2026-11-18", "2026-11-17" to "2026-11-17", "17/11/2026" to "2026-11-17",
            "17.11.2026" to "2026-11-17", "Nov 17" to "2026-11-17", "November 17th, 2026" to "2026-11-17",
            "17 November" to "2026-11-17", "17th of Nov" to "2026-11-17", "Tuesday, Nov 17" to "2026-11-17",
            "Tue 17 November 2026:" to "2026-11-17", "## Sept 3" to "2026-09-03", "@Mar 1, 2025" to "2025-03-01"
        )
        cases.forEach { (line, expected) -> assertEquals(line, d(expected), JournalDates.line(line, today)) }
    }

    @Test fun aDateWithoutAYearIsItsLatestPastOccurrence() {
        assertEquals(d("2025-12-25"), JournalDates.line("Dec 25", today))
        assertEquals(d("2024-02-29"), JournalDates.line("29 Feb", today))
    }

    @Test fun proseListsAndWrongWeekdaysAreNotDates() {
        listOf("Met [Test] Sam on Nov 17", "- Nov 17", "Monday", "Monday, Nov 17", "2 apples", "31/02/2026", "12:30", "[Test] note", "")
            .forEach { assertNull(it, JournalDates.line(it, today)) }
    }

    @Test fun aDateLineMovesItsTextToThatDay() {
        val journal = Journal.parse("@2026-11-19\n[Test] today line\nNov 17\n[Test] about tuesday\nmore\n")
        val promoted = journal.promoteDates(today, today)
        assertEquals("[Test] today line", promoted.sections.first { it.date == today }.body.trim())
        assertEquals("[Test] about tuesday\nmore", promoted.sections.first { it.date == d("2026-11-17") }.body.trim())
        // Sections stay in date order and the document round-trips.
        assertEquals(listOf(d("2026-11-17"), today), promoted.sections.map { it.date })
        assertEquals(promoted, Journal.parse(promoted.serialize()))
    }

    @Test fun movedTextJoinsAnExistingDayAfterWhatItHolds() {
        val journal = Journal.parse("@2026-11-17\n[Test] already\n\n@2026-11-19\nNov 17\n[Test] late thought\n")
        val promoted = journal.promoteDates(today, today)
        assertEquals("[Test] already\n\n[Test] late thought", promoted.sections.first { it.date == d("2026-11-17") }.body.trim())
        assertEquals("", promoted.sections.first { it.date == today }.body.trim())
    }

    @Test fun twoDateLinesSplitIntoTwoDays() {
        val journal = Journal.parse("@2026-11-19\nNov 16\n[Test] a\nNov 17\n[Test] b\n")
        val promoted = journal.promoteDates(today, today)
        assertEquals("[Test] a", promoted.sections.first { it.date == d("2026-11-16") }.body.trim())
        assertEquals("[Test] b", promoted.sections.first { it.date == d("2026-11-17") }.body.trim())
    }

    @Test fun futureDatesAndTheDaysOwnDateStayAsText() {
        val journal = Journal.parse("@2026-11-19\nDec 25, 2026\n[Test] plan\nToday\n[Test] same day\n")
        assertEquals(journal, journal.promoteDates(today, today))
    }

    @Test fun mediaNeverMoves() {
        val journal = Journal.parse("@2026-11-19\nNov 17\n[Test] before\n![voice](voice/test.m4a)\n[Test] after\n")
        val promoted = journal.promoteDates(today, today)
        assertEquals(journal.embeds().map { it.embed }, promoted.embeds().map { it.embed })
        assertTrue(promoted.sections.first { it.date == today }.body.contains("![voice](voice/test.m4a)"))
        assertEquals("[Test] before", promoted.sections.first { it.date == d("2026-11-17") }.body.trim())
    }

    @Test fun typingIntoADayWithoutAMarkerCreatesIt() {
        val journal = Journal.parse("@2026-11-18\n[Test] yesterday\n")
        val typed = journal.replaceTextRun(today, null, "[Test] first words")
        assertEquals("[Test] first words", typed.sections.first { it.date == today }.body.trim())
        assertEquals("[Test] yesterday", typed.sections.first { it.date == d("2026-11-18") }.body.trim())
    }
}
