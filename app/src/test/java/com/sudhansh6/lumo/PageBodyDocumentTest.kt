package com.sudhansh6.lumo

import android.content.ContextWrapper
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PageBodyDocumentTest {
    private fun PageBodyDocument.change(row: PageBodyRow, text: String) = edit(row.id, JournalEdit(text, text.length)).first
    private fun assertBounded(doc: PageBodyDocument) {
        assertEquals(doc.rows.size, doc.rows.distinctBy { it.id }.size)
        doc.rows.filter { it.block == null }.forEach { row ->
            assertTrue(row.text.length <= PageBodyDocument.MAX_CHARS)
            assertTrue(row.text.count { it == '\n' } < PageBodyDocument.MAX_LINES)
            assertFalse(row.text.firstOrNull()?.isLowSurrogate() == true)
            assertFalse(row.text.lastOrNull()?.isHighSurrogate() == true)
        }
    }

    @Test fun longPrivateBodyAndItsStructureRoundTripExactly() {
        val link = "[Child](lumo-page:p-child)"
        val code = "```\r\n" + "code\r\n".repeat(3_000) + "```\r\n"
        val line = "x".repeat(PageBodyDocument.MAX_CHARS - 1) + "💡".repeat(55_000)
        val body = "# Header\n\n" + "- invented\n".repeat(18_000) + line + "\n$link\n" + code + "end\n\n"
        val doc = PageBodyDocument.parse(body)
        assertEquals(body, doc.body); assertBounded(doc)
        assertTrue(doc.rows.any { it.block is NoteBlock.PageLink })
        assertTrue(doc.rows.any { it.verbatim })
        assertEquals(setOf("p-child"), doc.linkedIds)
        val edited = doc.change(doc.rows.last(), "changed\n")
        assertEquals(body.substringBeforeLast("end\n\n") + "changed\n\n", edited.body)
        val page = NotePage("p-local", "Synthetic", null, 0, "p-local", edited.body, 0, null, NotePageFormat.PRIVACY_LOCAL)
        val stored = StoredPage(page, "import-marker")
        assertEquals(stored, NotePageFormat.decode(NotePageFormat.encode(stored)))
    }

    @Test fun repeatedMediaKeysAddressTheirOwnOccurrence() {
        val media = "![voice](voice/test.m4a)"
        val body = "$media\nsame\n$media\nsame\n$media\n"
        val doc = PageBodyDocument.parse(body)
        val second = doc.rows.filter { it.editable && it.text == "same" }.last()
        assertEquals("$media\nsame\n$media\nnew\n$media\n", doc.change(second, "new").body)
        val tail = doc.rows.last()
        val appended = doc.change(tail, "tail")
        assertEquals(body.dropLast(1) + "\ntail\n", appended.body)
        assertEquals(body, appended.change(appended.rows.last(), "").body)
        for (s in listOf("", "\n", "\n\n", "a\n", media, "$media\n", "---\n\n# Head", "\r\n\r\n")) assertEquals(s, PageBodyDocument.parse(s).body)
    }

    @Test fun pasteAndContinuedTypingKeepTheCursorInTheRightSlice() {
        val doc = PageBodyDocument.parse("before\n[Child](lumo-page:p-child)\nafter")
        val id = doc.rows.first().id
        val paste = "a".repeat(95_000)
        for (cursor in listOf(0, 2048, 79_990, paste.length)) {
            val (split, field) = doc.edit(id, JournalEdit(paste, cursor))
            assertBounded(split); assertEquals(split.rows.single { it.id == id }.text, field.text)
            val continued = field.text.replaceRange(field.selectionEnd, field.selectionEnd, "!")
            val (after, _) = split.edit(id, JournalEdit(continued, field.selectionEnd + 1))
            assertEquals(paste.replaceRange(cursor, cursor, "!") + "\n[Child](lumo-page:p-child)\nafter", after.body)
        }
    }

    @Test fun fullDepthNavigationAndRecurringMonthsHaveReachableDistinctRows() {
        fun page(i: Int) = NotePage("p-$i", "Node", if (i == 0) null else "p-${i-1}", 0, "p-0", "", 0, null, "local")
        val pages = (0..5_000).map(::page).reversed()
        val tree = NotePageTree(pages, "p-0")
        assertEquals(5_000, tree.ancestors("p-5000").size)
        assertEquals(5_000, tree.rows(tree.byId.keys).size)
        val root = page(0)
        val months = (1..2).map { page(it).copy(parent = root.id, title = "May 2026", body = "Synthetic") }
        val items = NotesHierarchy.journalList(NotePageTree(months + root, root.id), root, emptySet())
        assertEquals(2, items.filterIsInstance<JournalListItem.Section>().size)
        assertEquals(items.size, items.distinctBy { it.key }.size)
    }

    @Test fun debounceDisposeAndReopenCannotWriteAnOlderDraftLast() {
        val jobs = ArrayDeque<Runnable>()
        val drafts = PageDraftWrites { jobs.addLast(it) }
        val original = PageBodyDocument.parse("synthetic\n[Protected](lumo-page:p-child)\n")
        val first = original.change(original.rows.first(), "first")
        val last = first.change(first.rows.first(), "last")
        val disk = mutableListOf<String>()
        drafts.flush("p-a", original, disk::add) // Opening untouched content does not write.
        assertTrue(jobs.isEmpty())
        drafts.stage("p-a", first); drafts.flush("p-a", first, disk::add)
        drafts.stage("p-a", last); drafts.flush("p-a", last, disk::add)
        drafts.flush("p-a", first, disk::add); drafts.flush("p-a", last, disk::add) // outgoing editor and duplicate callback
        assertEquals(2, jobs.size); jobs.removeFirst().run()
        assertSame(last, drafts.pending("p-a")) // re-open before disk catches up
        jobs.removeFirst().run(); assertNull(drafts.pending("p-a"))
        assertEquals(listOf(first.body, last.body), disk)
    }

    @Test fun navigationNeverLoadsUnrelatedBodiesOrSavesHeaderProjections() {
        val root = kotlin.io.path.createTempDirectory("synthetic-note-navigation").toFile()
        try {
            val ctx = object : ContextWrapper(null) { override fun getFilesDir() = root }
            val files = NotePageFiles(File(root, "pages"))
            val space = NotePage("p-root", "Journal", null, 0, "p-root", "loose root writing", 1, null, "local")
            val month = space.copy(id = "p-month", title = "May 2026", parent = space.id, body = "loose month writing")
            val child = month.copy(id = "p-private", title = "Invented child", parent = month.id, body = "private fixture\n".repeat(25_000))
            listOf(space, month, child).forEach { files.write(StoredPage(it, "imported")) }
            val tree = NoteStore.navigationTree(ctx, space.id)
            assertEquals(3, tree.byId.size); assertTrue(tree.byId.values.all { it.body.isEmpty() })
            val list = NoteStore.navigationTree(ctx, space.id, journalList = true)
            assertEquals(month.body, list.byId.getValue(month.id).body)
            assertEquals("", list.byId.getValue(child.id).body)
            assertEquals(child, loadPageForEditor(ctx, child.id))
            assertEquals(StoredPage(child, "imported"), files.read(child.id))
        } finally { root.deleteRecursively() }
    }
}
