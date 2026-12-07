package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class JournalImportTest {
    private val export = "@2024-11-14\nFirst day\n- a bullet\n\n@2024-11-15\nSecond day\n"

    @Test
    fun recognisesOnlyJournalFormat() {
        assertTrue(JournalImport.isJournal(export))
        assertFalse(JournalImport.isJournal("Just a shared note\n@2024-11-14\nlater"))
        assertFalse(JournalImport.isJournal("https://example.com"))
        assertFalse(JournalImport.isJournal(""))
    }

    @Test
    fun insertsDaysInDateOrderAndKeepsExistingText() {
        val current = Journal.parse("@2024-11-15\nAlready here\n\n@2026-11-19\nToday\n")
        val (merged, changed) = JournalImport.merge(current, Journal.parse(export))
        assertEquals(2, changed)
        assertEquals(listOf("2024-11-14", "2024-11-15", "2026-11-19"), merged.sections.map { it.date.toString() })
        val day15 = merged.sections.first { it.date == LocalDate.parse("2024-11-15") }.body
        assertTrue(day15.contains("Already here") && day15.contains("Second day"))
    }

    @Test
    fun removeTakesBackOnlyTheImportedText() {
        val today = LocalDate.parse("2026-11-19")
        val start = Journal.parse("@2024-11-15\nAlready here\n\n@2026-11-19\nToday\n")
        val (merged, _) = JournalImport.merge(start, Journal.parse(export))
        val (back, changed) = JournalImport.unmerge(merged, Journal.parse(export), today)
        assertEquals(2, changed)
        assertEquals(listOf("2024-11-15", "2026-11-19"), back.sections.map { it.date.toString() })
        assertEquals("Already here", back.sections.first().body.trim())
        // Text the sender doesn't have verbatim is never touched.
        assertEquals(0, JournalImport.unmerge(back, Journal.parse("@2024-11-15\nsomething else\n"), today).second)
    }

    @Test
    fun importingTwiceChangesNothing() {
        val (once, _) = JournalImport.merge(Journal.parse("@2026-11-19\n\n"), Journal.parse(export))
        val (twice, changed) = JournalImport.merge(once, Journal.parse(export))
        assertEquals(0, changed)
        assertEquals(once.serialize(), twice.serialize())
    }
}
