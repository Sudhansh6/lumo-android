package com.sudhansh6.lumo

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/*
 * Hierarchical pages and Spaces for NoteStore (split out of NoteStore.kt, which is near its size limit).
 * Same store and directory as the journal: filesDir/pages/<id>.md, each a small front matter + Lumo page Markdown.
 * Contract: docs/INTERFACE.md "Hierarchical pages and Spaces".
 */

data class NotePage(
    val id: String,
    val title: String,
    val parent: String?,
    val order: Int,
    val space: String,
    val body: String,
    val updatedAt: Long,
    val source: String?,
    val privacy: String,
)

data class NoteSpace(val id: String, val title: String, val order: Int)

/** A page as stored, plus the hash of its content at the last import (null for Lumo-made pages). */
internal data class StoredPage(val page: NotePage, val importedHash: String?) {
    /** True when the user changed the page in Lumo since it was imported. */
    val editedLocally: Boolean get() = importedHash != null && importedHash != NotePageFormat.contentHash(page)
}

internal object NotePageFormat {
    const val PRIVACY_ALLOW = "allow"
    const val PRIVACY_LOCAL = "local"
    private val idPattern = Regex("^[a-z]-[0-9a-z-]{1,64}$")
    private val headerEnd = Regex("(?m)^---\\r?\\n")

    fun validId(id: String) = idPattern.matches(id)

    fun contentHash(page: NotePage): String =
        sha(listOf(page.title, page.parent.orEmpty(), page.order.toString(), page.space, page.body).joinToString("\u0000"))

    fun sha(value: String, bytes: Int = 12): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .take(bytes).joinToString("") { "%02x".format(it) }

    fun sha32(value: String) = sha(value, 16)

    fun encode(stored: StoredPage): String {
        val p = stored.page
        fun clean(value: String) = value.replace('\n', ' ').replace('\r', ' ').trim()
        return buildString {
            append("---\n")
            append("id: ").append(p.id).append('\n')
            append("title: ").append(clean(p.title)).append('\n')
            append("parent: ").append(p.parent.orEmpty()).append('\n')
            append("order: ").append(p.order).append('\n')
            append("space: ").append(p.space).append('\n')
            append("updated: ").append(p.updatedAt).append('\n')
            append("source: ").append(p.source.orEmpty()).append('\n')
            append("privacy: ").append(p.privacy).append('\n')
            append("imported: ").append(stored.importedHash.orEmpty()).append('\n')
            append("---\n")
            append(p.body)
        }
    }

    fun decode(text: String): StoredPage? {
        val start = when { text.startsWith("---\n") -> 4; text.startsWith("---\r\n") -> 5; else -> return null }
        val end = headerEnd.find(text, start) ?: return null
        val fields = text.substring(start, end.range.first).lineSequence().mapNotNull { line ->
            val colon = line.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
            line.substring(0, colon).trim() to line.substring(colon + 1).trim()
        }.toMap()
        val id = fields["id"]?.takeIf(::validId) ?: return null
        val page = NotePage(
            id = id,
            title = fields["title"].orEmpty(),
            parent = fields["parent"]?.takeIf(::validId),
            order = fields["order"]?.toIntOrNull() ?: 0,
            space = fields["space"]?.takeIf(::validId) ?: id,
            body = text.substring(end.range.last + 1), // only front matter is normalized; edits preserve other line endings
            updatedAt = fields["updated"]?.toLongOrNull() ?: 0,
            source = fields["source"]?.takeIf(String::isNotBlank),
            privacy = if (fields["privacy"] == PRIVACY_ALLOW) PRIVACY_ALLOW else PRIVACY_LOCAL, // unknown = local (fail closed)
        )
        return StoredPage(page, fields["imported"]?.takeIf(String::isNotBlank))
    }

    /** Text for the search index: Markdown link targets removed, so paths and ids are not searchable words. */
    fun searchText(body: String): String = NoteText.plain(body).take(20_000)
}

/** File access for one pages directory; JVM-testable. Callers hold NoteStore's lock. */
internal class NotePageFiles(private val dir: File) {
    fun all(): List<StoredPage> = dir.listFiles { file -> file.isFile && file.extension == "md" && file.name != "journal.md" }.orEmpty()
        .mapNotNull { file -> runCatching { NotePageFormat.decode(file.readText()) }.getOrNull()?.takeIf { "${it.page.id}.md" == file.name } }

    /** Read front matter only. List/tree projections must never be used as page bodies for a write. */
    fun headers(): List<NotePage> = dir.listFiles { f -> f.extension == "md" && NotePageFormat.validId(f.nameWithoutExtension) }.orEmpty().mapNotNull { f ->
        runCatching { f.bufferedReader().use { reader ->
            if (reader.readLine() != "---") return@use null
            val header = StringBuilder("---\n")
            while (true) {
                val line = reader.readLine() ?: return@use null
                header.append(line).append('\n')
                if (line == "---") break
            }
            NotePageFormat.decode(header.toString())?.page?.takeIf { it.id == f.nameWithoutExtension }
        } }.getOrNull()
    }

    fun read(id: String): StoredPage? = file(id)?.takeIf(File::isFile)?.let { runCatching { NotePageFormat.decode(it.readText()) }.getOrNull() }

    fun write(stored: StoredPage) {
        val target = file(stored.page.id) ?: return
        dir.mkdirs()
        val temp = File(dir, "${target.name}.tmp")
        temp.writeText(NotePageFormat.encode(stored))
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Caller holds NoteStore's lock. A raced editor write refuses the whole repair before any file changes. */
    fun repair(before: List<NotePage>, after: List<NotePage>): Boolean {
        val current = all().associateBy { it.page.id }
        if (current.mapValues { it.value.page } != before.associateBy { it.id }) return false
        val retained = after.associateBy { it.id }
        after.filter { current[it.id]?.page != it }.forEach { page ->
            val stored = current.getValue(page.id)
            write(StoredPage(page, if (stored.editedLocally || stored.importedHash == null) stored.importedHash else NotePageFormat.contentHash(page)))
        }
        // Every surviving page and reference is on disk before a redundant file is retired.
        before.filter { it.id !in retained }.forEach { page -> file(page.id)?.let { check(!it.exists() || it.delete()) } }
        return true
    }

    private fun file(id: String) = if (NotePageFormat.validId(id)) File(dir, "$id.md") else null
}

private fun pageFiles(context: Context) = NotePageFiles(File(context.filesDir, "pages"))

fun NoteStore.spaces(context: Context): List<NoteSpace> = synchronized(NoteStore) {
    pageFiles(context).headers().filter { it.parent == null && it.space == it.id }
        .sortedWith(compareBy({ it.order }, { it.title.lowercase() }))
        .map { NoteSpace(it.id, it.title, it.order) }
}

/** Every page (all Spaces), unordered. */
fun NoteStore.allPages(context: Context): List<NotePage> = synchronized(NoteStore) { pageFiles(context).all().map { it.page } }

fun NoteStore.pages(context: Context, space: String): List<NotePage> = synchronized(NoteStore) {
    pageFiles(context).all().map { it.page }.filter { it.space == space }.sortedWith(compareBy({ it.order }, { it.title.lowercase() }))
}

fun NoteStore.page(context: Context, id: String): NotePage? = synchronized(NoteStore) { pageFiles(context).read(id)?.page }

/** Breadcrumbs, child counts and tree rows need no bodies. Only journal container rows inspect their own writing. */
internal fun NoteStore.navigationTree(context: Context, space: String, hidden: Set<String> = emptySet(), journalList: Boolean = false): NotePageTree {
    val pages = synchronized(NoteStore) {
        val files = pageFiles(context)
        files.headers().filter { it.space == space && it.id !in hidden }.map { header ->
            if (journalList && (header.id == space || header.parent == space && JournalPages.monthOf(header.title) != null))
                files.read(header.id)?.page ?: header else header
        }
    }
    return NotePageTree(pages, space)
}

/** A user edit. Keeps the import hash, so a later re-import sees the local edit and does not overwrite it. */
fun NoteStore.savePageBody(context: Context, id: String, body: String, reviewedLocalOnly: Boolean = false): NotePage? {
    val saved = synchronized(NoteStore) {
        val files = pageFiles(context)
        val stored = files.read(id) ?: return null
        if (stored.page.body == body) return stored.page
        val page = stored.page.copy(body = body, updatedAt = System.currentTimeMillis())
        files.write(stored.copy(page = page))
        page
    }
    indexPage(context, saved)
    // note.edited feeds model-backed skills, so LOCAL_ONLY pages never announce their edits.
    if (reviewedLocalOnly) {
        FocusRuntime.invalidateEvidence("notes")
        return saved // In particular, do not trigger NotionScheduler's view.updated/notes listener.
    }
    if (saved.privacy == NotePageFormat.PRIVACY_ALLOW) LumoBus.publish("note.edited", "path" to "pages/${saved.id}.md")
    // Local projections need invalidation without exposing the path or contents of a local-only page.
    LumoBus.publish("view.updated", "source" to "notes")
    return saved
}

internal fun indexPage(context: Context, page: NotePage) =
    SearchIndex.upsert(context, SearchHit("page:${page.id}", page.title, NotePageFormat.searchText(page.body), "notes", "pages/${page.id}.md"), page.updatedAt)

/** Counts of one import; metadata only (never page text). */
data class PageImportCounts(val added: Int = 0, val updated: Int = 0, val skipped: Int = 0, val private: Int = 0)

/** Pure re-import decision: update by id, never duplicate, never overwrite a page the user edited in Lumo. */
internal object PageMerge {
    enum class Decision { ADD, UPDATE, SKIP_SAME, SKIP_EDITED }

    fun decide(existing: StoredPage?, incoming: NotePage): Decision = when {
        existing == null -> Decision.ADD
        existing.importedHash == null || existing.editedLocally -> Decision.SKIP_EDITED // Lumo-made or edited since import
        existing.page.copy(updatedAt = 0) == incoming.copy(updatedAt = 0) -> Decision.SKIP_SAME
        else -> Decision.UPDATE
    }

    /** Applies [incoming] through [existing]/[write]; returns counts and the pages written. */
    fun apply(existing: Map<String, StoredPage>, incoming: List<NotePage>, write: (StoredPage) -> Unit): Pair<PageImportCounts, List<NotePage>> {
        var counts = PageImportCounts()
        val written = mutableListOf<NotePage>()
        incoming.forEach { page ->
            when (decide(existing[page.id], page)) {
                Decision.ADD -> counts = counts.copy(added = counts.added + 1)
                Decision.UPDATE -> counts = counts.copy(updated = counts.updated + 1)
                Decision.SKIP_SAME, Decision.SKIP_EDITED -> { counts = counts.copy(skipped = counts.skipped + 1); return@forEach }
            }
            write(StoredPage(page, NotePageFormat.contentHash(page)))
            written += page
        }
        return counts to written
    }
}

/**
 * Privacy gate for imported/shared text. Until SemanticPrivacyGuard (G, U27) lands, every page is LOCAL_ONLY:
 * stored and searchable on this device, never sent to a model. Swap the body for the guard's verdict when it lands.
 */
internal object PageGuard {
    fun privacy(@Suppress("UNUSED_PARAMETER") text: String): String = NotePageFormat.PRIVACY_LOCAL
}

/** Writes imported pages (privacy from [PageGuard]), indexes them, and announces counts only. */
internal fun NoteStore.importPages(context: Context, pages: List<NotePage>): PageImportCounts {
    val guarded = pages.map { it.copy(privacy = PageGuard.privacy(it.title + "\n" + it.body)) }
    val (counts, written) = synchronized(NoteStore) {
        val files = pageFiles(context)
        PageMerge.apply(files.all().associateBy { it.page.id }, guarded, files::write)
    }
    written.forEach { indexPage(context, it) }
    val result = counts.copy(private = written.count { it.privacy == NotePageFormat.PRIVACY_LOCAL })
    LumoBus.publish("notes.imported", "added" to "${result.added}", "updated" to "${result.updated}", "skipped" to "${result.skipped}", "private" to "${result.private}")
    return result
}
