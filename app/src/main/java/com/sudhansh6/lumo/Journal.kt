package com.sudhansh6.lumo

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Canonical, free-form notes document. Markdown is the persisted representation. */
data class Journal(val preamble: String = "", val sections: List<JournalSection> = emptyList()) {
    fun serialize(): String = buildString {
        append(preamble)
        sections.forEachIndexed { index, section ->
            append('@').append(section.date)
            // A heading is always its own line: text typed into a day can never merge into it.
            if (section.headingHasNewline || section.body.isNotEmpty()) append('\n')
            append(section.body)
            append(section.separatorAfter)
            if (index < sections.lastIndex && !endsWith('\n')) append('\n')
        }
    }

    fun ensureToday(today: LocalDate): Journal {
        val existing = sections.indexOfLast { it.date == today }
        if (existing >= 0) {
            val section = sections[existing]
            // A day with nothing written is exactly one empty line, so stray blank lines never hide the hint.
            val normalized = section.copy(headingHasNewline = true, body = if (section.body.isBlank()) "\n" else section.body)
            return if (section == normalized) this else replaceSection(existing, normalized)
        }
        val next = JournalSection(today, body = "\n", headingHasNewline = true)
        if (sections.isEmpty()) {
            val separator = when {
                preamble.isEmpty() || preamble.endsWith("\n\n") -> ""
                preamble.endsWith('\n') -> "\n"
                else -> "\n\n"
            }
            return copy(preamble = preamble + separator, sections = listOf(next))
        }
        val last = sections.last()
        val separator = last.separatorAfter.ifEmpty { if (last.body.isEmpty() || last.body.endsWith('\n')) "\n" else "\n\n" }
        return copy(sections = sections.dropLast(1) + last.copy(separatorAfter = separator) + next)
    }

    fun appendEmbed(date: LocalDate, embed: JournalEmbed): Journal {
        if (sections.any { section -> JournalParser.embeds(section.body).any { it.embed.path == embed.path } }) return ensureToday(date)
        val document = ensureToday(date)
        val index = document.sections.indexOfLast { it.date == date }
        val section = document.sections[index]
        val between = when {
            section.body.isEmpty() || section.body.endsWith('\n') -> ""
            else -> "\n\n"
        }
        return document.replaceSection(index, section.copy(body = section.body + between + embed.markdown + "\n"))
    }

    /** Add a ready transcript directly below its media line. */
    fun insertTranscript(path: String, transcript: String, previousTranscript: String? = null): Journal {
        val text = transcript.trim('\n', '\r', ' ')
        if (text.isBlank()) return this
        val mediaName = JournalParser.mediaName(path)
        sections.forEachIndexed { sectionIndex, section ->
            val lines = JournalParser.splitLines(section.body).toMutableList()
            val lineIndex = lines.indexOfFirst { line ->
                JournalEmbed.parse(line)?.let { JournalParser.mediaName(it.path) == mediaName } == true
            }
            if (lineIndex < 0) return@forEachIndexed
            val start = lineIndex + 1
            var end = start
            while (end < lines.size && lines[end].isNotBlank()) end++
            val existing = lines.subList(start, end).toList()
            val transcriptLines = JournalParser.splitLines(text)
            if (existing == transcriptLines) return this
            val previous = previousTranscript?.trim('\n', '\r', ' ')?.takeIf { it.isNotBlank() }?.let(JournalParser::splitLines)
            if (existing.isNotEmpty() && existing != previous) return this
            lines.subList(start, end).clear()
            if (lines.getOrNull(start).orEmpty().isBlank() && start < lines.size) lines.removeAt(start)
            lines.addAll(start, transcriptLines)
            val after = start + transcriptLines.size
            if (after < lines.size && lines[after].isNotBlank()) lines.add(after, "")
            else if (after == lines.size) lines.add("")
            return replaceSection(sectionIndex, section.copy(body = lines.joinToString("\n")))
        }
        return this
    }

    /** Remove a media line and the transcript lines directly below it (up to the next blank line). */
    fun removeEmbed(path: String): Journal {
        val mediaName = JournalParser.mediaName(path)
        sections.forEachIndexed { sectionIndex, section ->
            val lines = JournalParser.splitLines(section.body).toMutableList()
            val lineIndex = lines.indexOfFirst { line ->
                JournalEmbed.parse(line)?.let { JournalParser.mediaName(it.path) == mediaName } == true
            }
            if (lineIndex < 0) return@forEachIndexed
            var end = lineIndex + 1
            while (end < lines.size && lines[end].isNotBlank() && JournalEmbed.parse(lines[end]) == null) end++
            lines.subList(lineIndex, end).clear()
            // Collapse the blank line that separated the removed block from its neighbours.
            if (lineIndex < lines.size && lines[lineIndex].isBlank() && (lineIndex == 0 || lines[lineIndex - 1].isBlank())) lines.removeAt(lineIndex)
            return replaceSection(sectionIndex, section.copy(body = lines.joinToString("\n")))
        }
        return this
    }

    /** One day as editable text runs between structural blocks (media, images, tables, toggles, ...). */
    fun parts(date: LocalDate): List<JournalPart> {
        val section = sections.firstOrNull { it.date == date } ?: return emptyList()
        return NoteBody.parts(section.body).map { part ->
            when (part) {
                is BodyPart.Text -> JournalPart.Text(date, part.afterKey, part.text, part.lineStart, part.lineCount)
                is BodyPart.Block -> (part.span.block as? NoteBlock.Media)?.let { JournalPart.Media(it.embed, part.span.start) }
                    ?: JournalPart.Block(part.span)
            }
        }
    }

    /** Every structural line of every day, in order: what a text edit must never change. */
    fun structure(): List<Pair<LocalDate, List<String>>> = sections.map { it.date to NoteBody.structure(it.body) }

    /**
     * Replace one editable text run while preserving concurrent media appends in the same day. A run
     * only ever spans lines between media lines, and typed lines that look like structure (a media
     * line or a date heading) are neutralized, so typing can never add, drop or shadow media.
     */
    fun replaceTextRun(date: LocalDate, afterEmbedPath: String?, text: String): Journal {
        val sectionIndex = sections.indexOfFirst { it.date == date }
        // NOTE-3 (L): typing into a day without its @date marker yet creates the marker, never drops the text.
        if (sectionIndex < 0) return ensureToday(date).let { if (it.sections.any { s -> s.date == date }) it.replaceTextRun(date, afterEmbedPath, text) else it }
        val section = sections[sectionIndex]
        val body = NoteBody.replaceRun(section.body, afterEmbedPath, text)
        return if (body == section.body) this else replaceSection(sectionIndex, section.copy(body = body))
    }

    fun embeds(): List<JournalEmbedPosition> = sections.flatMap { section ->
        JournalParser.embeds(section.body).map { it.copy(date = section.date) }
    }

    private fun replaceSection(index: Int, section: JournalSection): Journal = copy(sections = sections.toMutableList().also { it[index] = section })

    companion object {
        fun parse(source: String): Journal = JournalParser.parse(source)

        fun migrate(entries: List<JournalMigrationEntry>, zone: ZoneId, today: LocalDate): Journal {
            val grouped = entries.asSequence()
                .filter { it.text.isNotBlank() || (it.kind != null && it.path != null) }
                .sortedWith(compareBy<JournalMigrationEntry> { it.createdAt }.thenBy { it.id })
                .groupBy { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }
                .toSortedMap()
            val sections = grouped.entries.mapIndexed { index, (date, dayEntries) ->
                var body = ""
                dayEntries.forEach { entry ->
                    val embed = entry.kind?.let { kind -> entry.path?.let { JournalEmbed.fromLegacy(kind, it) } }
                    val piece = if (embed != null) {
                        embed.markdown + if (entry.text.isBlank()) "" else "\n${entry.text.trimEnd('\n')}"
                    } else entry.text
                    if (piece.isNotEmpty()) {
                        if (body.isNotEmpty() && !body.endsWith("\n\n")) body += if (body.endsWith('\n')) "\n" else "\n\n"
                        body += piece
                    }
                }
                if (body.isNotEmpty() && !body.endsWith('\n')) body += '\n'
                val separator = if (index < grouped.size - 1) if (body.isEmpty() || body.endsWith('\n')) "\n" else "\n\n" else ""
                JournalSection(date, body, headingHasNewline = true, separatorAfter = separator)
            }
            val journal = Journal(sections = sections)
            return journal.ensureToday(today)
        }
    }
}

data class JournalSection(val date: LocalDate, val body: String, val headingHasNewline: Boolean = true, val separatorAfter: String = "")
enum class NoteKind(val label: String) { TEXT("text"), VOICE("voice"), VIDEO("video") }
data class JournalEmbed(val kind: NoteKind, val path: String) {
    val markdown: String get() = "![${kind.label}]($path)"
    companion object {
        fun parse(line: String): JournalEmbed? = JournalParser.parseEmbed(line)
        fun fromLegacy(kind: NoteKind, mediaPath: String): JournalEmbed? {
            val normalized = mediaPath.replace('\\', '/')
            val prefix = if (normalized.startsWith("notes/")) normalized.removePrefix("notes/") else normalized
            val expected = "${kind.label}/"
            val path = prefix.substringAfter(expected, "").takeIf { it.isNotBlank() } ?: return null
            return JournalEmbed(kind, "$expected$path")
        }
    }
}
data class JournalMigrationEntry(val id: String, val createdAt: Long, val text: String, val kind: NoteKind? = null, val path: String? = null)
/**
 * The text run after a media line with that media's transcript removed: the leading non-blank lines
 * (up to a blank line or another embed) and one separating blank, exactly what [Journal.removeEmbed]
 * deletes. Lets the Undo window hide a voice note's transcript with its block.
 */
internal fun withoutLeadingTranscript(run: String): String {
    val lines = JournalParser.splitLines(run)
    var end = 0
    while (end < lines.size && lines[end].isNotBlank() && JournalEmbed.parse(lines[end]) == null) end++
    if (end < lines.size && lines[end].isBlank()) end++
    return lines.drop(end).joinToString("\n")
}

sealed interface JournalPart { data class Text(val date: LocalDate, val afterEmbedPath: String?, val text: String, val lineStart: Int, val lineCount: Int) : JournalPart; data class Media(val embed: JournalEmbed, val lineIndex: Int) : JournalPart; data class Block(val span: BlockSpan) : JournalPart }
data class JournalEmbedPosition(val date: LocalDate, val embed: JournalEmbed, val startOffset: Int)
