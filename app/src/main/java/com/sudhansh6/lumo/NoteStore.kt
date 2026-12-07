package com.sudhansh6.lumo

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Compatibility projection used by ContextStore and IndexSearch; authored text lives in journal.md. */
@Serializable
data class JournalBlock(
    val id: String = UUID.randomUUID().toString(),
    val kind: NoteKind = NoteKind.TEXT,
    val text: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val mediaPath: String? = null
) {
    val searchableText: String
        get() = listOfNotNull(text.takeIf(String::isNotBlank), mediaPath?.substringAfterLast('/')).joinToString(" ")
}

@Serializable
data class NoteIndexEntry(val type: String, val path: String, val createdAt: String, val id: String? = null)

/** Separate authored paragraphs without trimming text, structural lines or media transcripts already on disk. */
internal fun appendedNoteBody(body: String, content: String) = body + when {
    body.isEmpty() || body.endsWith("\n\n") -> ""
    body.endsWith('\n') -> "\n"
    else -> "\n\n"
} + content

object NoteStore {
    private val json = Json { ignoreUnknownKeys = true }
    private const val BACKUP_DIR = "journal-migration-backup"
    private const val JOURNAL_FILE = "journal.md"

    /** Capture and transcript assets are separate from the single editable Markdown document. */
    fun save(context: Context, type: String, file: File) {
        val kind = if (type.equals("video", true)) NoteKind.VIDEO else NoteKind.VOICE
        val relative = file.relativeTo(context.filesDir).invariantSeparatorsPath
        val id = safeId(file.nameWithoutExtension)
        synchronized(this) {
            val document = readJournalLocked(context, LocalDate.now())
            val createdAt = file.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
            val block = JournalBlock(id, kind, createdAt = createdAt, updatedAt = System.currentTimeMillis(), mediaPath = relative)
            writeBlock(context, block) // Chat C reads this small capture record when handling note.saved.
            recordIndex(context, type, relative, id)
            val embed = JournalEmbed.fromLegacy(kind, relative)
            if (embed != null) writeJournal(context, document.appendEmbed(LocalDate.now(), embed))
            SearchIndex.upsert(context, block)
            journalBlock(context, LocalDate.now())?.let { SearchIndex.upsert(context, it) }
        }
        LumoBus.publish("note.saved", "id" to id, "kind" to kind.name, "path" to relative)
    }

    /** One-time migration: preserve the old JSON pages, then make journal.md canonical. */
    fun readJournal(context: Context, today: LocalDate = LocalDate.now()): Journal = synchronized(this) {
        readJournalLocked(context, today, fresh = true)
    }

    /** NOTE-5: every journal day, newest first, without its text (for paging the feed and the month list). */
    fun journalDays(context: Context, today: LocalDate = LocalDate.now()): List<JournalDayInfo> = synchronized(this) {
        JournalDays.index(readJournalLocked(context, today))
    }

    /** NOTE-5: one page of the journal: only [dates]' sections, read from the cached document. */
    fun readDays(context: Context, dates: Set<LocalDate>, today: LocalDate = LocalDate.now()): Journal = synchronized(this) {
        readJournalLocked(context, today).only(dates)
    }

    fun ensureToday(context: Context, today: LocalDate = LocalDate.now()): Journal = synchronized(this) {
        val current = readJournalLocked(context, today, fresh = true)
        val updated = current.ensureToday(today)
        if (updated != current) writeJournal(context, updated)
        runCatching { LumoLog.record(LogEvent.NOTES_JOURNAL, count = updated.embeds().size) }
        updated
    }

    /** Merges imported journal days by date (idempotent); returns how many days changed. Media lines are untouched. */
    fun mergeJournal(context: Context, incoming: Journal): Int = synchronized(this) {
        val current = readJournalLocked(context, LocalDate.now())
        val (updated, changed) = JournalImport.merge(current, incoming)
        if (changed == 0) return 0
        writeJournal(context, updated)
        incoming.sections.map { it.date }.distinct().forEach { date -> journalBlock(context, date)?.let { SearchIndex.upsert(context, it) } }
        runCatching { LumoLog.record(LogEvent.NOTES_JOURNAL, count = changed) }
        LumoBus.publish("note.edited", "path" to "pages/$JOURNAL_FILE", "date" to LocalDate.now().toString())
        changed
    }

    /** Removes a previous journal import (verbatim text only); returns how many days changed. */
    fun unmergeJournal(context: Context, incoming: Journal): Int = synchronized(this) {
        val current = readJournalLocked(context, LocalDate.now())
        val (updated, changed) = JournalImport.unmerge(current, incoming)
        if (changed == 0) return 0
        writeJournal(context, updated)
        incoming.sections.map { it.date }.distinct().forEach { date ->
            val block = journalBlock(context, date)
            if (block != null) SearchIndex.upsert(context, block) else SearchIndex.delete(context, dayId(date))
        }
        runCatching { LumoLog.record(LogEvent.NOTES_JOURNAL, count = changed) }
        LumoBus.publish("note.edited", "path" to "pages/$JOURNAL_FILE", "date" to LocalDate.now().toString())
        changed
    }

    /** docs/RULES.md "Real data": removes the "[Test] …" lines device tests typed (TestDataReceiver off). Text lines only. */
    fun removeTestLines(context: Context): Int = synchronized(this) {
        val current = readJournalLocked(context, LocalDate.now())
        val updated = TestData.withoutTestLines(current)
        if (updated == current) return 0
        if (updated.embeds().map { it.embed } != current.embeds().map { it.embed } || updated.structure() != current.structure()) {
            runCatching { LumoLog.record(LogEvent.NOTES_WRITE_REFUSED, count = updated.embeds().size) }
            return 0
        }
        writeJournal(context, updated)
        val changed = updated.sections.filter { day -> current.sections.firstOrNull { it.date == day.date } != day }.map { it.date }
        changed.forEach { day -> journalBlock(context, day)?.let { SearchIndex.upsert(context, it) } ?: SearchIndex.delete(context, dayId(day)) }
        runCatching { LumoLog.record(LogEvent.NOTES_JOURNAL, count = changed.size) }
        LumoBus.publish("note.edited", "path" to "pages/$JOURNAL_FILE", "date" to LocalDate.now().toString())
        changed.size
    }

    /** Saves one date's text run against the latest document, preserving concurrent media appends. */
    fun saveTextRun(context: Context, date: LocalDate, afterEmbedPath: String?, @LogContent text: String): Journal = synchronized(this) {
        val current = readJournalLocked(context, date)
        val updated = current.replaceTextRun(date, afterEmbedPath, text)
        // Media and other structural lines (images, tables, toggles, code, page links) are never owned by
        // typing: refuse any text write that would change them.
        if (updated.embeds().map { it.embed } != current.embeds().map { it.embed } || updated.structure() != current.structure()) {
            runCatching { LumoLog.record(LogEvent.NOTES_WRITE_REFUSED, count = updated.embeds().size) }
            return current
        }
        if (updated != current) {
            writeJournal(context, updated)
            SpeechVocabulary.learn(context, date, afterEmbedPath, current, updated)
            journalBlock(context, date)?.let { SearchIndex.upsert(context, it) }
            val before = current.sections.firstOrNull { it.date == date }?.body.orEmpty()
            val after = updated.sections.firstOrNull { it.date == date }?.body.orEmpty()
            val oldLines = before.lineSequence().map(String::trim).toHashSet()
            val additions = after.lineSequence().map(String::trim).filter { it.isNotEmpty() && it !in oldLines }.take(24).joinToString("\n").take(4_000)
            // Only the in-process event carries new lines; the event history and episodes omit them.
            LumoBus.publish("note.edited", "path" to "pages/$JOURNAL_FILE", "date" to date.toString(), "mindDelta" to additions)
        }
        updated
    }

    /**
     * NOTE-3: [date]'s lines that are just a date become @date markers, moving the text below them to that day.
     * Never changes media or blocks; returns the document (unchanged when there was nothing to promote).
     */
    fun promoteDates(context: Context, date: LocalDate, today: LocalDate = LocalDate.now()): Journal = synchronized(this) {
        val current = readJournalLocked(context, today)
        val updated = current.promoteDates(date, today)
        if (updated == current) return current
        if (updated.embeds().map { it.embed }.sortedBy { it.path } != current.embeds().map { it.embed }.sortedBy { it.path } ||
            updated.structure().flatMap { it.second }.sorted() != current.structure().flatMap { it.second }.sorted()) {
            runCatching { LumoLog.record(LogEvent.NOTES_WRITE_REFUSED, count = updated.embeds().size) }
            return current
        }
        writeJournal(context, updated)
        val changed = updated.sections.map { it.date }.toSet() + current.sections.map { it.date }
        changed.filter { day -> updated.sections.firstOrNull { it.date == day } != current.sections.firstOrNull { it.date == day } }
            .forEach { day -> journalBlock(context, day)?.let { SearchIndex.upsert(context, it) } ?: SearchIndex.delete(context, dayId(day)) }
        LumoBus.publish("note.edited", "path" to "pages/$JOURNAL_FILE", "date" to date.toString())
        updated
    }

    /** Append text only after a visible user confirmation, through the journal's structural edit guard. */
    internal fun appendConfirmedText(context: Context, @LogContent text: String): Boolean = synchronized(this) {
        if (text.isBlank()) return@synchronized false
        val date = LocalDate.now()
        val current = readJournalLocked(context, date).ensureToday(date)
        val tail = current.parts(date).filterIsInstance<JournalPart.Text>().lastOrNull() ?: return@synchronized false
        val combined = listOf(tail.text.trimEnd(), text.trim()).filter(String::isNotBlank).joinToString("\n\n")
        val updated = current.replaceTextRun(date, tail.afterEmbedPath, combined + "\n")
        if (updated == current || updated.structure() != current.structure()) return@synchronized false
        writeJournal(context, updated)
        journalBlock(context, date)?.let { SearchIndex.upsert(context, it) }
        LumoBus.publish("note.edited", "path" to "pages/$JOURNAL_FILE", "date" to date.toString())
        true
    }

    /** A read-only review never materializes today. Bypass the editor cache for compare-and-append and receipt checks. */
    internal fun reviewedDay(context: Context, date: LocalDate): String = synchronized(this) {
        val file = journalFile(context)
        val sections = if (file.exists()) Journal.parse(file.readText()).sections.filter { it.date == date } else emptyList()
        check(sections.size <= 1)
        sections.firstOrNull()?.body.orEmpty().let { if (it == "\n") "" else it }
    }

    /** Append bytes after the complete reviewed day, never replacing a text run or trimming existing whitespace. */
    internal fun appendReviewedDay(context: Context, date: LocalDate, before: String, @LogContent content: String,
                                   index: (Context, JournalBlock) -> Unit = SearchIndex::upsert): Boolean = synchronized(this) {
        if (date != LocalDate.now() || content.isBlank() || content.lineSequence().any(NoteBody::opensStructure)) return false
        val file = journalFile(context)
        val journal = if (file.exists()) Journal.parse(file.readText()).ensureToday(date) else readJournalLocked(context, date)
        val section = journal.sections.singleOrNull { it.date == date } ?: return false
        val body = section.body.let { if (it == "\n") "" else it }
        if (NotePageFormat.sha(body) != before) return false
        val next = journal.copy(sections = journal.sections.map { if (it !== section) it else it.copy(body = appendedNoteBody(body, content)) })
        if (next.structure() != journal.structure()) return false
        writeJournal(context, next)
        journalBlock(context, date)?.let { index(context, it) }
        // No model-backed note.edited or Notes sync trigger for an Ask-local write.
        FocusRuntime.invalidateEvidence("notes")
        true
    }

    internal fun appendTalk(context: Context, title: String, @LogContent summary: List<String>, @LogContent transcript: String): Boolean =
        appendConfirmedText(context, (listOf(title) + summary + listOf("", transcript)).joinToString("\n"))

    /** Resolves transcript.ready by its path because producers do not always include an ID. */
    fun transcriptReady(context: Context, path: String, @LogContent text: String): Journal = synchronized(this) {
        val mediaName = JournalParser.mediaName(path)
        val previous = readBlockFile(context, safeId(mediaName))?.text
        val current = readJournalLocked(context, LocalDate.now())
        val sidecar = current.embeds().firstOrNull { JournalParser.mediaName(it.embed.path) == mediaName }
            ?.let { resolveMedia(context, it.embed) }
            ?.let { File(it.parentFile, "${it.nameWithoutExtension}.txt") }
        val transcript = sidecar?.takeIf(File::isFile)?.let { runCatching { it.readText() }.getOrNull() } ?: text
        val updated = current.insertTranscript(path, transcript, previous)
        if (updated != current) writeJournal(context, updated)
        readBlockFile(context, safeId(mediaName))?.let { block ->
            if (block.text != transcript) {
                val indexed = block.copy(text = transcript, updatedAt = System.currentTimeMillis())
                SearchIndex.upsert(context, indexed)
                writeBlock(context, indexed)
            }
        }
        updated.sections.forEach { section -> journalBlock(context, section.date)?.let { SearchIndex.upsert(context, it) } }
        updated
    }

    /** The one delete path for a captured note: journal line + transcript, media file, sidecars, index and search rows. */
    fun deleteMedia(context: Context, embed: JournalEmbed): Journal = synchronized(this) {
        val mediaName = JournalParser.mediaName(embed.path)
        val current = readJournalLocked(context, LocalDate.now())
        val updated = current.removeEmbed(embed.path)
        if (updated != current) writeJournal(context, updated)
        SpeechVocabulary.forget(context, embed.path)
        resolveMedia(context, embed)?.let { media ->
            media.delete()
            File(media.parentFile, "${media.nameWithoutExtension}.txt").delete()
            SpeechTranscript.metadataFor(media).delete()
            TranscriptionStateStore.sidecar(media).delete()
        }
        val id = safeId(mediaName)
        blockFile(context, id).delete()
        val index = File(context.filesDir, "notes/index.jsonl")
        if (index.isFile) {
            val kept = index.readLines().filterNot { line -> line.contains("\"id\":\"$id\"") || line.contains(embed.path) }
            index.writeText(if (kept.isEmpty()) "" else kept.joinToString("\n", postfix = "\n"))
        }
        SearchIndex.delete(context, "note:$id")
        updated.sections.forEach { section -> journalBlock(context, section.date)?.let { SearchIndex.upsert(context, it) } }
        LumoBus.publish("note.deleted", "path" to embed.path)
        updated
    }

    fun resolveMedia(context: Context, embed: JournalEmbed): File? = runCatching {
        val root = File(context.filesDir, "notes").canonicalFile
        val file = File(root, embed.path).canonicalFile
        file.takeIf { it.path.startsWith(root.path + File.separator) }
    }.getOrNull()

    /** Search/context read model derived from journal.md; no text block JSON is authoritative. */
    fun all(context: Context): List<JournalBlock> = synchronized(this) {
        val journal = readJournalLocked(context, LocalDate.now())
        val zone = ZoneId.systemDefault()
        val days = journal.sections.mapNotNull { section ->
            val text = NoteText.plain(section.body)
            val mediaExists = JournalParser.embeds(section.body).isNotEmpty()
            if (text.isBlank() && !mediaExists) return@mapNotNull null
            JournalBlock(
                id = dayId(section.date), kind = NoteKind.TEXT, text = text,
                createdAt = section.date.atStartOfDay(zone).toInstant().toEpochMilli(),
                updatedAt = journalFile(context).lastModified(), mediaPath = null
            )
        }
        val media = journal.embeds().map { positioned ->
            val relative = "notes/${positioned.embed.path}"
            val file = resolveMedia(context, positioned.embed)
            val id = safeId(file?.nameWithoutExtension ?: JournalParser.mediaName(positioned.embed.path))
            val metadata = readBlockFile(context, id)
            JournalBlock(
                id = id, kind = positioned.embed.kind, text = "",
                createdAt = metadata?.createdAt ?: positioned.date.atStartOfDay(zone).toInstant().toEpochMilli(),
                updatedAt = metadata?.updatedAt ?: file?.lastModified() ?: 0L,
                mediaPath = relative
            )
        }
        (days + media).sortedWith(compareBy<JournalBlock> { it.createdAt }.thenBy { it.id })
    }

    fun loadBlock(context: Context, id: String): JournalBlock? =
        readBlockFile(context, id) ?: all(context).firstOrNull { it.id == id }

    /** Existing callers use this as an end-of-document cursor target, not a persisted block. */
    fun ensureDraft(context: Context): JournalBlock {
        val date = LocalDate.now()
        val journal = ensureToday(context, date)
        return journalBlock(context, date) ?: JournalBlock(id = dayId(date), createdAt = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), updatedAt = journalFile(context).lastModified())
    }

    /** Kept source-compatible until the block-card screen is removed. */
    fun saveText(context: Context, id: String, text: String) {
        val date = id.removePrefix("journal-").let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        val current = readJournal(context, date)
        val section = current.sections.firstOrNull { it.date == date } ?: return
        val firstRun = current.parts(date).filterIsInstance<JournalPart.Text>().firstOrNull() ?: return
        if (section.body != text) saveTextRun(context, date, firstRun.afterEmbedPath, text)
    }

    /**
     * NOTE-5: the parsed journal, reused while journal.md is unchanged (size + mtime) so a typing save or a feed
     * page doesn't re-parse the whole document and re-read every transcript sidecar. Every write refreshes it.
     */
    private class Cached(val path: String, val size: Long, val modified: Long, val journal: Journal)
    @Volatile private var cache: Cached? = null

    private fun cached(file: File): Journal? =
        cache?.takeIf { it.path == file.path && it.size == file.length() && it.modified == file.lastModified() }?.journal

    private fun remember(file: File, journal: Journal) { cache = Cached(file.path, file.length(), file.lastModified(), journal) }

    /** [fresh] re-reads the file and folds in transcript sidecars (opening Notes, captures); otherwise the cache serves. */
    private fun readJournalLocked(context: Context, today: LocalDate, fresh: Boolean = false): Journal {
        val file = ensureJournalFile(context, today)
        if (!fresh) cached(file)?.let { current ->
            val updated = current.ensureToday(today)
            if (updated != current) writeJournal(context, updated)
            return updated
        }
        var journal = Journal.parse(file.readText())
        JournalParser.embeds(journal.sections.joinToString("\n") { it.body }).forEach { positioned ->
            val media = resolveMedia(context, positioned.embed) ?: return@forEach
            val transcript = File(media.parentFile, "${media.nameWithoutExtension}.txt")
            if (transcript.isFile) {
                val content = SpeechLanguages.withoutSoundTags(runCatching { transcript.readText() }.getOrDefault(""))
                val id = safeId(media.nameWithoutExtension)
                val previous = readBlockFile(context, id)
                journal = journal.insertTranscript(media.name, content, previous?.text)
                if (previous != null && previous.text != content) {
                    writeBlock(context, previous.copy(text = content, updatedAt = System.currentTimeMillis()))
                }
            }
        }
        val updated = journal.ensureToday(today)
        if (updated != Journal.parse(file.readText())) writeJournal(context, updated)
        else remember(file, updated)
        return updated
    }

    private fun ensureJournalFile(context: Context, today: LocalDate): File {
        val pages = pagesDirectory(context).apply { mkdirs() }
        val journal = File(pages, JOURNAL_FILE)
        if (journal.isFile) return journal
        synchronized(this) {
            if (journal.isFile) return journal
            importLegacyCaptures(context)
            val legacyFiles = pages.listFiles { file -> file.isFile && file.extension == "json" }.orEmpty().toList()
            val legacyBlocks = legacyFiles.mapNotNull { file ->
                runCatching { file to json.decodeFromString<JournalBlock>(file.readText()) }.getOrNull()
            }
            val entries = legacyBlocks.map { (file, block) ->
                val mediaPath = block.mediaPath
                val transcript = if (mediaPath != null && block.text.isBlank()) {
                    val media = File(context.filesDir, mediaPath)
                    File(media.parentFile, "${media.nameWithoutExtension}.txt").takeIf(File::isFile)?.let { runCatching { it.readText() }.getOrDefault("") }.orEmpty()
                } else block.text
                JournalMigrationEntry(block.id, block.createdAt, transcript, block.kind.takeIf { it != NoteKind.TEXT }, mediaPath)
            }.toMutableList()
            val knownPaths = entries.mapNotNullTo(HashSet()) { it.path }
            readLegacyIndex(context).forEach { entry ->
                val kind = when (entry.type.lowercase()) { "voice" -> NoteKind.VOICE; "video" -> NoteKind.VIDEO; else -> return@forEach }
                if (entry.path in knownPaths) return@forEach
                val media = File(context.filesDir, entry.path)
                if (!media.isFile) return@forEach
                val transcript = File(media.parentFile, "${media.nameWithoutExtension}.txt").takeIf(File::isFile)?.let { runCatching { it.readText() }.getOrDefault("") }.orEmpty()
                entries += JournalMigrationEntry(entry.id ?: media.nameWithoutExtension, media.lastModified(), transcript, kind, entry.path)
            }
            backupLegacyFiles(context, legacyFiles)
            val migrated = Journal.migrate(entries, ZoneId.systemDefault(), today)
            writeJournal(context, migrated)
            legacyBlocks.filter { it.second.kind == NoteKind.TEXT }.forEach { it.first.delete() }
            removeLegacyTextIndex(context)
            return journal
        }
    }

    private fun importLegacyCaptures(context: Context) {
        readLegacyIndex(context).forEach { entry ->
            val kind = when (entry.type.lowercase()) { "voice" -> NoteKind.VOICE; "video" -> NoteKind.VIDEO; else -> return@forEach }
            val media = File(context.filesDir, entry.path)
            if (!media.isFile) return@forEach
            val id = safeId(entry.id ?: media.nameWithoutExtension)
            if (blockFile(context, id).isFile) return@forEach
            val createdAt = runCatching { Instant.parse(entry.createdAt).toEpochMilli() }.getOrDefault(media.lastModified())
            writeBlock(context, JournalBlock(id, kind, createdAt = createdAt, updatedAt = createdAt, mediaPath = entry.path))
        }
    }

    private fun backupLegacyFiles(context: Context, files: List<File>) {
        val backup = File(pagesDirectory(context), BACKUP_DIR).apply { mkdirs() }
        files.forEach { it.copyTo(File(backup, it.name), overwrite = true) }
        val index = File(context.filesDir, "notes/index.jsonl")
        if (index.isFile) index.copyTo(File(backup, "notes-index.jsonl"), overwrite = true)
    }

    private fun removeLegacyTextIndex(context: Context) {
        val index = File(context.filesDir, "notes/index.jsonl")
        if (!index.isFile) return
        val retained = readLegacyIndex(context).filterNot { it.type.equals("text", true) && it.path.startsWith("pages/") && it.path.endsWith(".json") }
        index.writeText(retained.joinToString(separator = "\n", postfix = if (retained.isEmpty()) "" else "\n") { json.encodeToString(it) })
    }

    private fun readLegacyIndex(context: Context): List<NoteIndexEntry> {
        val index = File(context.filesDir, "notes/index.jsonl")
        if (!index.isFile) return emptyList()
        return index.useLines { lines -> lines.mapNotNull { runCatching { json.decodeFromString<NoteIndexEntry>(it) }.getOrNull() }.toList() }
    }

    /**
     * Once per index version: re-index every journal day and page as plain text (rows written before
     * NoteText held Markdown, which Search and Ask showed raw).
     */
    fun reindexPlainOnce(context: Context) {
        val marker = File(context.filesDir, "search/plain-index-v1")
        if (marker.isFile) return
        val journal = synchronized(this) { readJournalLocked(context, LocalDate.now()) }
        journal.sections.map { it.date }.distinct().forEach { date ->
            val block = journalBlock(context, date)
            if (block != null) SearchIndex.upsert(context, block) else SearchIndex.delete(context, dayId(date))
        }
        spaces(context).forEach { space -> pages(context, space.id).forEach { indexPage(context, it) } }
        marker.parentFile?.mkdirs()
        marker.writeText("1")
    }

    /** Read without creating today, migrating records, or modifying the journal. */
    @Synchronized
    internal fun existingJournal(context: Context): Journal? {
        val file = journalFile(context).takeIf(File::isFile) ?: return null
        return cached(file) ?: Journal.parse(file.readText())
    }

    private fun journalBlock(context: Context, date: LocalDate): JournalBlock? {
        val section = existingJournal(context)?.sections?.firstOrNull { it.date == date } ?: return null
        // Plain text (NoteText): search snippets and Ask context never show Markdown.
        val text = NoteText.plain(section.body)
        if (text.isBlank()) return null
        val start = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return JournalBlock(dayId(date), NoteKind.TEXT, text, start, journalFile(context).lastModified(), null)
    }

    private fun readBlockFile(context: Context, id: String): JournalBlock? {
        val file = blockFile(context, id)
        return if (file.isFile) runCatching { json.decodeFromString<JournalBlock>(file.readText()) }.getOrNull() else null
    }

    private fun recordIndex(context: Context, type: String, path: String, id: String) {
        val index = File(context.filesDir, "notes/index.jsonl").apply { parentFile?.mkdirs() }
        index.appendText(json.encodeToString(NoteIndexEntry(type, path, Instant.now().toString(), id)) + "\n")
    }

    private fun writeBlock(context: Context, block: JournalBlock) {
        val file = blockFile(context, block.id)
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(block))
    }

    private fun writeJournal(context: Context, journal: Journal) {
        val file = journalFile(context)
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        val text = journal.serialize()
        temporary.writeText(text)
        try {
            java.nio.file.Files.move(temporary.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            java.nio.file.Files.move(temporary.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        // The cache holds what a re-read would parse, so it can never drift from the file.
        remember(file, Journal.parse(text))
    }

    /** Count-only diagnostics (no content): document shape and media files on disk. */
    private fun dayId(date: LocalDate) = "journal-$date"
    private fun pagesDirectory(context: Context) = File(context.filesDir, "pages")
    private fun journalFile(context: Context) = File(pagesDirectory(context), JOURNAL_FILE)
    private fun blockFile(context: Context, id: String) = File(pagesDirectory(context), "${safeId(id)}.json")
    private fun safeId(value: String): String = value.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }.take(120).ifBlank { UUID.randomUUID().toString() }
}
