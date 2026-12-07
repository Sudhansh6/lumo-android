package com.sudhansh6.lumo

import android.content.ContextWrapper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invented pages only (RULES.md "Real data"). */
class PagePreviewTest {
    private class FilesContext(private val directory: File) : ContextWrapper(null) {
        override fun getFilesDir(): File = directory
        override fun getApplicationContext() = this
    }

    private fun page(id: String, title: String, parent: String?, space: String, body: String) =
        NotePage(id, title, parent, 0, space, body, 1L, null, NotePageFormat.PRIVACY_LOCAL)

    @Test fun excerptIsTheFirstTextLineNotAChildLinkOrTable() {
        val body = "[Child](lumo-page:p-child)\n| a | b |\n| --- | --- |\n| 1 | 2 |\n\n**Packing** list for the [trip](https://example.com)\nsecond line"
        assertEquals("Packing list for the trip", NoteText.excerpt(body))
        assertEquals("", NoteText.excerpt("[Only](lumo-page:p-x)"))
    }

    @Test fun previewShowsStoredTitleIconExcerptAndChildCount() {
        val root = kotlin.io.path.createTempDirectory("lumo-page-preview-").toFile()
        try {
            val files = NotePageFiles(File(root, "pages"))
            files.write(StoredPage(page("p-space", "Space", null, "p-space", ""), null))
            files.write(StoredPage(page("p-trip", "\uD83C\uDFD6\uFE0F Beach trip", "p-space", "p-space", "Bring sunscreen\nand hats"), null))
            files.write(StoredPage(page("p-day1", "Day one", "p-trip", "p-space", ""), null))
            files.write(StoredPage(page("p-day2", "Day two", "p-trip", "p-space", ""), null))
            val info = pagePreviewInfo(FilesContext(root), NoteBlock.PageLink("old link text", "p-trip"))
            assertFalse(info.missing)
            assertEquals("\uD83C\uDFD6\uFE0F", info.icon)
            assertEquals("Beach trip", info.title)
            assertEquals("Bring sunscreen", info.excerpt)
            assertEquals(2, info.children)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun aMissingPageIsMarkedNotRaw() {
        val root = kotlin.io.path.createTempDirectory("lumo-page-missing-").toFile()
        try {
            val info = pagePreviewInfo(FilesContext(root), NoteBlock.PageLink("Gone page", "p-gone"))
            assertTrue(info.missing)
            assertEquals("Gone page", info.title)
        } finally {
            root.deleteRecursively()
        }
    }
}
