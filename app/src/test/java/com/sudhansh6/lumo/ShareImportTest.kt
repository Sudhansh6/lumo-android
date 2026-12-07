package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ShareImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val home = "1".repeat(32)
    private val trip = "2".repeat(32)
    private val day = "3".repeat(32)
    private val books = "4".repeat(32)
    private val dune = "5".repeat(32)
    private val solo = "6".repeat(32)

    private fun zip(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() } }
    }.toByteArray()

    /** A synthetic "Markdown & CSV" style export: 3 levels, a database with a row page, an image, cross-links, a nested part zip. */
    private fun exportZip(tripBody: String = "Packing list"): ByteArray {
        val part = zip(mapOf(
            "Home $home.md" to "# Home\n\n[Trip $trip](Home%20$home/Trip%20$trip.md)\n[Books](Home%20$home/Books%20$books.csv)\n".toByteArray(),
            "Home $home/Trip $trip.md" to "# Trip\n\n$tripBody\n[Day 1](Trip%20$trip/Day%201%20$day.md)\n![map](Trip%20$trip/map.png)\n".toByteArray(),
            "Home $home/Trip $trip/Day 1 $day.md" to "# Day 1\n\n- [ ] Pack\n<aside>\n💡\nSee [Dune](../Books%20$books/Dune%20$dune.md) and [gone](Missing.md)\n</aside>\n".toByteArray(),
            "Home $home/Trip $trip/map.png" to byteArrayOf(1, 2, 3),
            "Home $home/Books $books.csv" to "Name,Author\nDune,Herbert\n\"Odd, title\",X\n".toByteArray(),
            "Home $home/Books $books/Dune $dune.md" to "# Dune\n\nAuthor: Herbert\n\nGreat.\n".toByteArray(),
            "Solo $solo.md" to "# Solo\n\nA leaf page.\n".toByteArray(),
        ))
        return zip(mapOf("Export-Part-1.zip" to part))
    }

    private fun importPages(bytes: ByteArray): List<NotePage> {
        val contents = ZipTree.read(ByteArrayInputStream(bytes), tmp.newFolder())
        return FolderImport.pages(ImportInput(contents.files, "Export") { path -> "media/import/h/" + path.substringAfterLast('/') }, now = 1L)
    }

    private fun List<NotePage>.byTitle(title: String) = single { it.title == title }

    @Test fun exportBecomesHierarchyWithSpacesTablesMediaAndLinks() {
        val pages = importPages(exportZip())
        val homePage = pages.byTitle("Home")
        val tripPage = pages.byTitle("Trip")
        val dayPage = pages.byTitle("Day 1")
        val booksPage = pages.byTitle("Books")
        val dunePage = pages.byTitle("Dune")

        assertEquals("p-$home", homePage.id)
        assertNull(homePage.parent)
        assertEquals(homePage.id, homePage.space)
        assertEquals(homePage.id, tripPage.parent)
        assertEquals(tripPage.id, dayPage.parent)
        assertEquals(homePage.id, dayPage.space)
        assertEquals(booksPage.id, dunePage.parent)
        assertTrue("ids are stripped from titles", pages.none { it.title.contains(home) || it.title.contains(dune) })

        // Sibling order follows the parent's links; links resolve to Lumo page links.
        assertEquals(listOf(tripPage.id, booksPage.id), pages.filter { it.parent == homePage.id }.sortedBy { it.order }.map { it.id })
        assertTrue(tripPage.body.contains("[Day 1](lumo://page/p-$day)"))
        assertTrue(tripPage.body.contains("![map](media/import/h/map.png)"))
        assertTrue(dayPage.body.contains("> [!callout] 💡 See [Dune](lumo://page/p-$dune) and gone"))
        assertFalse("dead links keep only their text", dayPage.body.contains("Missing.md"))
        assertFalse("the repeated H1 title is removed", tripPage.body.startsWith("# Trip"))

        // The database is a table page; its row page is a child linked from the first column.
        assertTrue(booksPage.body.contains("| Name | Author |"))
        assertTrue(booksPage.body.contains("| [Dune](lumo://page/p-$dune) | Herbert |"))
        assertTrue(booksPage.body.contains("| Odd, title | X |"))

        // A top-level leaf goes to the loose Space named after the archive.
        val loose = pages.byTitle("Export")
        assertEquals(loose.id, pages.byTitle("Solo").parent)
        assertEquals(setOf(homePage.id, loose.id), pages.filter { it.parent == null }.map { it.id }.toSet())

        val blocks = PageMarkdown.blocks(booksPage.body)
        assertTrue(blocks.single() is PageBlock.Table)
        assertTrue(PageMarkdown.blocks("[Day 1](lumo://page/p-$day)").single() == PageBlock.PageLink("p-$day", "Day 1"))
    }

    @Test fun reimportUpdatesByIdWithoutDuplicatesAndKeepsLocalEdits() {
        val store = mutableMapOf<String, StoredPage>()
        val write: (StoredPage) -> Unit = { store[it.page.id] = it }
        val first = PageMerge.apply(store.toMap(), importPages(exportZip()), write).first
        assertEquals(7, first.added) // Home, Trip, Day 1, Books, Dune, Solo + loose Space "Export"
        val again = PageMerge.apply(store.toMap(), importPages(exportZip()), write).first
        assertEquals(PageImportCounts(skipped = 7), again)

        val changed = PageMerge.apply(store.toMap(), importPages(exportZip(tripBody = "Packing list v2")), write).first
        assertEquals(PageImportCounts(updated = 1, skipped = 6), changed)
        assertEquals(7, store.size)

        val tripStored = store.getValue("p-$trip")
        store["p-$trip"] = tripStored.copy(page = tripStored.page.copy(body = "my own edit\n"))
        val (afterEdit, _) = PageMerge.apply(store.toMap(), importPages(exportZip(tripBody = "v3")), write)
        assertEquals(0, afterEdit.updated)
        assertEquals("my own edit\n", store.getValue("p-$trip").page.body)
    }

    @Test fun plainFolderWithoutIdsGetsStablePathIdsAndStripsWrapper() {
        val files = listOf(
            ImportFile("Vault/Projects/Plan.md", "# Plan\n\nSee [Ideas](../Ideas.md)\n"),
            ImportFile("Vault/Ideas.md", "Some ideas\n"),
            ImportFile("Vault/.obsidian/app.json", null),
        )
        val pages = FolderImport.pages(ImportInput(files, "Vault") { null })
        val projects = pages.byTitle("Projects")
        val plan = pages.byTitle("Plan")
        val ideas = pages.byTitle("Ideas")
        assertEquals(projects.id, plan.parent)
        assertNull("folder with children is a Space", projects.parent)
        assertEquals(FolderImport.looseSpaceId("Vault"), ideas.parent)
        assertTrue(plan.body.contains("[Ideas](lumo://page/${ideas.id})"))
        assertEquals(pages.map { it.id }, FolderImport.pages(ImportInput(files, "Vault") { null }).map { it.id })
        assertTrue(pages.none { it.title == "app" || it.title == ".obsidian" })
    }

    @Test fun pageFileFormatRoundTripsAndFailsClosed() {
        val page = NotePage("p-$home", "Title: with colon", null, 3, "p-$home", "# H\n\nbody\n---\nafter\n", 9, "import", NotePageFormat.PRIVACY_LOCAL)
        val stored = StoredPage(page, NotePageFormat.contentHash(page))
        val decoded = NotePageFormat.decode(NotePageFormat.encode(stored))
        assertEquals(stored, decoded)
        assertFalse(decoded!!.editedLocally)
        assertNull(NotePageFormat.decode("---\nid: ../../etc\n---\nx"))
        assertEquals(NotePageFormat.PRIVACY_LOCAL, NotePageFormat.decode("---\nid: p-1\nprivacy: weird\n---\nx")!!.page.privacy)

        val files = NotePageFiles(tmp.newFolder("pages"))
        files.write(stored)
        assertEquals(listOf(stored), files.all())
    }

    @Test fun blocksParseTheStoredDialect() {
        val blocks = PageMarkdown.blocks(
            "## Plan\n- [x] done\n  - nested\n1. one\n> [!callout] 💡 tip\n> quote\n<details>\n<summary>More</summary>\ninside\n</details>\n```kt\nval x = 1\n```\n---\n![a](media/x.png)\n[f.pdf](media/f.pdf)\ntext"
        )
        assertEquals(PageBlock.Heading(2, "Plan"), blocks[0])
        assertEquals(PageBlock.Todo(true, "done", 0), blocks[1])
        assertEquals(PageBlock.Bullet("nested", 1), blocks[2])
        assertEquals(PageBlock.Numbered(1, "one", 0), blocks[3])
        assertEquals(PageBlock.Callout("💡 tip"), blocks[4])
        assertEquals(PageBlock.Quote("quote"), blocks[5])
        assertEquals(PageBlock.Toggle("More", listOf(PageBlock.Paragraph("inside"))), blocks[6])
        assertEquals(PageBlock.Code("kt", "val x = 1"), blocks[7])
        assertEquals(PageBlock.Divider, blocks[8])
        assertEquals(PageBlock.Image("media/x.png", "a"), blocks[9])
        assertEquals(PageBlock.FileLink("media/f.pdf", "f.pdf"), blocks[10])
        assertEquals(PageBlock.Paragraph("text"), blocks[11])
    }

    @Test fun sharedTextBecomesOneStablePageInSharedSpace() {
        val page = SharePages.textPage("", "https://example.com/a\nnote", 2_000)
        assertEquals("example.com/a", page.title)
        assertTrue(page.body.startsWith("[https://example.com/a](https://example.com/a)"))
        assertEquals(SharePages.spaceId(), page.parent)
        assertEquals(page.id, SharePages.textPage("", "https://example.com/a\nnote", 9_000).id)
        assertEquals(NotePageFormat.PRIVACY_LOCAL, page.privacy)
        assertNotNull(NotePageFormat.decode(NotePageFormat.encode(StoredPage(page, null))))
        assertEquals("a_b.png", ShareInbox.safeName("../../a?b.png"))
    }
}
