package com.sudhansh6.lumo

import android.content.Context
import java.io.File

/*
 * User edits to pages and Spaces (U28 UI): create, rename, move, delete. Same store, lock and files as
 * NoteStorePages.kt (S2). Every write keeps the page's import hash, so a rename or move counts as a local
 * edit and a later re-import keeps it (PageMerge.SKIP_EDITED). New pages are Lumo-made (source null) and
 * LOCAL_ONLY until SemanticPrivacyGuard classifies page text. Disk I/O: call off the main thread.
 */

private fun editFiles(context: Context) = NotePageFiles(File(context.filesDir, "pages"))

/** A new Space (a root page) after the existing ones. */
fun NoteStore.createSpace(context: Context, title: String, now: Long = System.currentTimeMillis()): NotePage {
    val id = PageLinks.newId()
    val order = (spaces(context).maxOfOrNull { it.order } ?: -1) + 1
    val page = NotePage(id, title.trim().ifEmpty { "Untitled" }, null, order, id, "", now, null, NotePageFormat.PRIVACY_LOCAL)
    writePages(context, listOf(page))
    return page
}

/** A new page under [parentId], in the parent's Space: appended last unless [order] is given. Null when the parent is gone. */
fun NoteStore.createSubpage(context: Context, parentId: String, title: String, now: Long = System.currentTimeMillis(), order: Int? = null): NotePage? {
    val parent = page(context, parentId) ?: return null
    val tree = NotePageTree(pages(context, parent.space), parent.space)
    val page = NotePage(PageLinks.newId(), title.trim().ifEmpty { "Untitled" }, parent.id, order ?: tree.nextOrder(parent.id), parent.space, "", now, null, NotePageFormat.PRIVACY_LOCAL)
    writePages(context, listOf(page))
    return page
}

fun NoteStore.renamePage(context: Context, id: String, title: String, now: Long = System.currentTimeMillis()): NotePage? {
    val clean = title.trim().takeIf(String::isNotEmpty) ?: return null
    val page = page(context, id) ?: return null
    if (page.title == clean) return page
    return page.copy(title = clean, updatedAt = now).also { writePages(context, listOf(it)) }
}

/** Re-parents [id] under [newParent] (same Space), appended last. Null when the move isn't allowed. */
fun NoteStore.movePage(context: Context, id: String, newParent: String, now: Long = System.currentTimeMillis()): NotePage? {
    val page = page(context, id) ?: return null
    val moved = NotePageTree(pages(context, page.space), page.space).move(id, newParent, now) ?: return null
    writePages(context, listOf(moved))
    return moved
}

/** The ids [deletePages] would remove for [id]: the page and all its descendants. */
fun NoteStore.subtreeIds(context: Context, id: String): Set<String> {
    val page = page(context, id) ?: return emptySet()
    return NotePageTree(pages(context, page.space), page.space).subtree(id)
}

/** Removes the pages' files and their search entries. Deleting a Space's root deletes the Space. */
fun NoteStore.deletePages(context: Context, ids: Set<String>) {
    val removed = synchronized(NoteStore) {
        ids.filter { NotePageFormat.validId(it) && File(File(context.filesDir, "pages"), "$it.md").delete() }
    }
    removed.forEach { SearchIndex.delete(context, "page:$it") }
    if (removed.isNotEmpty()) LumoBus.publish("view.updated", "source" to "notes")
}

/** Writes pages, keeping each one's import hash, and re-indexes them. */
private fun NoteStore.writePages(context: Context, pages: List<NotePage>) {
    synchronized(NoteStore) {
        val files = editFiles(context)
        pages.forEach { page -> files.write(StoredPage(page, files.read(page.id)?.importedHash)) }
    }
    pages.forEach { indexPage(context, it) }
    if (pages.isNotEmpty()) LumoBus.publish("view.updated", "source" to "notes")
}
