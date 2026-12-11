package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

class FocusJournalStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val day = LocalDate.of(2026, 12, 11)

    @Test fun focusDocumentsDoNotMixWithHomeOrEachOtherAndReadingDoesNotCreateFiles() {
        val root = temp.root
        val personal = File(root, "pages/journal.md").also { it.parentFile!!.mkdirs(); it.writeText("home journal") }
        assertTrue(FocusJournalStore.read(root, "alpha", day).sections.single().body.isBlank())
        assertFalse(File(root, "focus-journals").exists())
        FocusJournalStore.save(root, "alpha", day, null, "Only Alpha\n")
        FocusJournalStore.save(root, "beta", day, null, "Only Beta\n")
        assertTrue(FocusJournalStore.read(root, "alpha", day).serialize().contains("Only Alpha"))
        assertFalse(FocusJournalStore.read(root, "alpha", day).serialize().contains("Only Beta"))
        assertTrue(FocusJournalStore.read(root, "beta", day).serialize().contains("Only Beta"))
        assertEquals("home journal", personal.readText())
    }

    @Test fun scopeIsAnOpaqueKeyAndDateChangesStayInScope() {
        val root = temp.root
        FocusJournalStore.save(root, "../outside", day, null, "2026-12-08\nOlder entry\n")
        val moved = FocusJournalStore.promote(root, "../outside", day, day)
        assertTrue(moved.sections.any { it.date == day.minusDays(3) && it.body.contains("Older entry") })
        assertTrue(FocusJournalStore.read(root, "outside", day).sections.single().body.isBlank())
        assertFalse(File(root, "outside.md").exists())
    }
}
