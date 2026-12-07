package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The note store's atomic repair (used by Notion sync). Synthetic [Test] pages only. */
class NotePageRepairTest {
    @get:Rule val folder = TemporaryFolder()
    private fun page(id: String, body: String = "[Test] Writing\n") = NotePage(
        id, "[Test] Page", null, 0, id, body, 1, "notion", NotePageFormat.PRIVACY_LOCAL,
    )

    @Test fun repairKeepsEditMarkersAndWritesTheMergedCopyBeforeRetiringADuplicate() {
        val files = NotePageFiles(folder.newFolder())
        val root = page("p-root")
        val child = page("p-child")
        val duplicate = page("p-duplicate", "[Test] Additional writing\n")
        val originalHash = NotePageFormat.contentHash(child)
        val edited = child.copy(body = "[Test] Phone edit\n")
        files.write(StoredPage(root, NotePageFormat.contentHash(root)))
        files.write(StoredPage(edited, originalHash))
        files.write(StoredPage(duplicate, NotePageFormat.contentHash(duplicate)))
        val before = files.all().map { it.page }
        val merged = edited.copy(parent = root.id, space = root.id, body = edited.body + duplicate.body)
        assertTrue(files.repair(before, listOf(root, merged)))
        assertNull(files.read(duplicate.id))
        assertEquals(merged, files.read(child.id)?.page)
        assertEquals(originalHash, files.read(child.id)?.importedHash)
        assertTrue(files.read(child.id)!!.editedLocally)
        assertFalse(files.read(root.id)!!.editedLocally)
    }

    @Test fun structuralRepairAloneDoesNotTurnAnImportIntoAUserEdit() {
        val files = NotePageFiles(folder.newFolder())
        val root = page("p-root"); val child = page("p-child")
        listOf(root, child).forEach { files.write(StoredPage(it, NotePageFormat.contentHash(it))) }
        val repaired = child.copy(parent = root.id, space = root.id)
        assertTrue(files.repair(listOf(root, child), listOf(root, repaired)))
        assertFalse(files.read(child.id)!!.editedLocally)
    }

    @Test fun concurrentEditorWriteRefusesRepairWithoutRetiringAnyPage() {
        val files = NotePageFiles(folder.newFolder())
        val first = page("p-first"); val duplicate = page("p-duplicate")
        listOf(first, duplicate).forEach { files.write(StoredPage(it, NotePageFormat.contentHash(it))) }
        val current = first.copy(body = "[Test] Typed during sync\n")
        files.write(StoredPage(current, NotePageFormat.contentHash(first)))
        assertFalse(files.repair(listOf(first, duplicate), listOf(first)))
        assertEquals(current, files.read(first.id)?.page)
        assertEquals(duplicate, files.read(duplicate.id)?.page)
    }
}
