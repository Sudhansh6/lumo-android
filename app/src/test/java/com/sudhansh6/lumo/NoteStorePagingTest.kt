package com.sudhansh6.lumo

import android.content.ContextWrapper
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

/** NOTE-5: the store serves the journal a page of days at a time from a cache that never drifts from the file. Invented data. */
class NoteStorePagingTest {
    private val today = LocalDate.parse("2026-11-19")

    private fun context(body: String): Pair<FilesContext, File> {
        val root = Files.createTempDirectory("lumo-paging").toFile()
        val file = File(root, "pages/journal.md").apply { parentFile.mkdirs(); writeText(body) }
        return FilesContext(root) to file
    }

    @Test fun readsOnlyTheRequestedDaysAndIndexesNewestFirst() {
        val (context, _) = context("@2026-11-17\n[Test] a\n\n@2026-11-18\n[Test] b\n\n@2026-11-19\n[Test] c\n")
        assertEquals(listOf("2026-11-19", "2026-11-18", "2026-11-17"), NoteStore.journalDays(context, today).map { it.date.toString() })
        val page = NoteStore.readDays(context, setOf(LocalDate.parse("2026-11-18")), today)
        assertEquals(listOf("[Test] b"), page.sections.map { it.body.trim() })
    }

    @Test fun anOutsideEditIsSeenOnTheNextRead() {
        val (context, file) = context("@2026-11-19\n[Test] before\n")
        NoteStore.journalDays(context, today)
        file.writeText("@2026-11-18\n[Test] other day, longer text\n\n@2026-11-19\n[Test] after\n")
        file.setLastModified(file.lastModified() + 2_000)
        assertEquals("[Test] after", NoteStore.readDays(context, setOf(today), today).sections.single().body.trim())
    }

    private class FilesContext(private val directory: File) : ContextWrapper(null) {
        override fun getFilesDir(): File = directory
        override fun getApplicationContext() = this
    }
}
