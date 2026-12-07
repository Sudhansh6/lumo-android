package com.sudhansh6.lumo

/**
 * Notion-style blocks in a note body (a journal day or a page), and the split of a body into editable
 * text runs between structural blocks.
 *
 * Structural blocks span whole lines and are rendered, not edited as text: media embeds, images, file
 * chips, page chips, tables, toggles and code blocks. Everything else (paragraphs, headings, lists,
 * to-dos, quotes, callouts, dividers, inline links and equations) lives in editable runs and is
 * styled in place. A text edit only ever replaces one run, and typed lines that would open a
 * structural block are neutralized (trailing space), so editing can never create, drop or corrupt one.
 */
sealed interface NoteBlock {
    data class Media(val embed: JournalEmbed) : NoteBlock
    data class Image(val alt: String, val path: String) : NoteBlock
    data class FileLink(val name: String, val path: String) : NoteBlock
    data class PageLink(val title: String, val id: String) : NoteBlock
    /** Row 0 is the header; the separator row is dropped. */
    data class Table(val rows: List<List<String>>) : NoteBlock
    /** [lines] is the raw inner body (may hold any block, including nested toggles). */
    data class Toggle(val summary: String, val lines: List<String>) : NoteBlock
    data class Code(val language: String, val text: String) : NoteBlock
}

/** A structural block occupying source lines [start, end). [key] is stable while its lines don't change. */
data class BlockSpan(val start: Int, val end: Int, val block: NoteBlock, val key: String)

sealed interface BodyPart {
    /** An editable run; [afterKey] is the key of the block above it (null = top of the body). */
    data class Text(val afterKey: String?, val text: String, val lineStart: Int, val lineCount: Int) : BodyPart
    data class Block(val span: BlockSpan) : BodyPart
}

object NoteBody {
    private val image = Regex("^!\\[([^\\]]*)]\\((media/[^)]*[^)\\s])\\)$")
    private val file = Regex("^\\[([^\\]]+)]\\((media/[^)]*[^)\\s])\\)$")
    private val pageLink = Regex("^\\[([^\\]]+)]\\((?:lumo-page:|lumo://page/)(p-[0-9a-z-]{1,64})\\)$")
    private val fence = Regex("^```([A-Za-z0-9_+.#-]*)$")
    private val tableRow = Regex("^\\|.*\\|$")
    private val tableSeparator = Regex("^\\|(\\s*:?-{1,}:?\\s*\\|)+$")
    private val detailsOpen = Regex("^<details>(?:<summary>(.*)</summary>)?$")
    private val summaryLine = Regex("^<summary>(.*)</summary>$")
    private const val DETAILS_CLOSE = "</details>"

    /** Body lines without the newline that terminates the body (not a line the user wrote). */
    fun lines(body: String): List<String> {
        val lines = JournalParser.splitLines(body)
        return if (lines.size > 1 && lines.last().isEmpty()) lines.dropLast(1) else lines
    }

    /** Structural blocks, top to bottom. An unclosed fence or toggle is plain text, never a block. */
    fun spans(lines: List<String>): List<BlockSpan> {
        val spans = ArrayList<BlockSpan>()
        var index = 0
        while (index < lines.size) {
            val span = blockAt(lines, index, spans.size)
            if (span != null) { spans += span; index = span.end } else index++
        }
        return spans
    }

    private fun blockAt(lines: List<String>, index: Int, ordinal: Int): BlockSpan? {
        val line = lines[index]
        fun span(end: Int, block: NoteBlock, key: String = "b$ordinal:${line.hashCode().toUInt().toString(36)}") = BlockSpan(index, end, block, key)
        JournalParser.parseEmbed(line)?.let { return span(index + 1, NoteBlock.Media(it), it.path) }
        image.matchEntire(line)?.let { return span(index + 1, NoteBlock.Image(it.groupValues[1], it.groupValues[2])) }
        pageLink.matchEntire(line)?.let { return span(index + 1, NoteBlock.PageLink(it.groupValues[1], it.groupValues[2])) }
        file.matchEntire(line)?.let { return span(index + 1, NoteBlock.FileLink(it.groupValues[1], it.groupValues[2])) }
        fence.matchEntire(line)?.let { match ->
            val close = (index + 1 until lines.size).firstOrNull { lines[it] == "```" } ?: return null
            return span(close + 1, NoteBlock.Code(match.groupValues[1], lines.subList(index + 1, close).joinToString("\n")))
        }
        detailsOpen.matchEntire(line)?.let { match ->
            var depth = 1
            var close = -1
            for (i in index + 1 until lines.size) {
                if (detailsOpen.matches(lines[i])) depth++
                if (lines[i] == DETAILS_CLOSE && --depth == 0) { close = i; break }
            }
            if (close < 0) return null
            var inner = lines.subList(index + 1, close)
            var summary = match.groups[1]?.value
            if (summary == null) {
                summary = inner.firstOrNull()?.let(summaryLine::matchEntire)?.groupValues?.get(1)
                if (summary != null) inner = inner.drop(1)
            }
            return span(close + 1, NoteBlock.Toggle(summary.orEmpty().trim(), inner))
        }
        if (tableRow.matches(line) && lines.getOrNull(index + 1)?.let(tableSeparator::matches) == true) {
            var end = index + 2
            while (end < lines.size && tableRow.matches(lines[end])) end++
            val rows = (listOf(line) + lines.subList(index + 2, end)).map(::cells)
            return span(end, NoteBlock.Table(rows))
        }
        return null
    }

    /** GFM row cells: split on '|' not escaped as "\|", outer pipes dropped, cells trimmed. */
    fun cells(row: String): List<String> {
        val inner = row.removePrefix("|").removeSuffix("|")
        val cells = ArrayList<String>()
        val current = StringBuilder()
        var i = 0
        while (i < inner.length) {
            val c = inner[i]
            when {
                c == '\\' && inner.getOrNull(i + 1) == '|' -> { current.append('|'); i++ }
                c == '|' -> { cells += current.toString().trim(); current.clear() }
                else -> current.append(c)
            }
            i++
        }
        cells += current.toString().trim()
        return cells
    }

    fun parts(body: String): List<BodyPart> = parts(lines(body))

    fun parts(lines: List<String>): List<BodyPart> {
        val parts = ArrayList<BodyPart>()
        var runStart = 0
        var after: String? = null
        spans(lines).forEach { span ->
            parts += text(lines, runStart, span.start, after)
            parts += BodyPart.Block(span)
            after = span.key
            runStart = span.end
        }
        parts += text(lines, runStart, lines.size, after)
        return parts
    }

    private fun text(lines: List<String>, start: Int, end: Int, after: String?) =
        BodyPart.Text(after, if (start < end) lines.subList(start, end).joinToString("\n") else "", start, end - start)

    /** The structural lines of a body, in order: what a text edit must never change. */
    fun structure(body: String): List<String> {
        val lines = lines(body)
        return spans(lines).map { lines.subList(it.start, it.end).joinToString("\n") }
    }

    /**
     * Replaces the run below [afterKey] with [text]; the rest of [body] (every block line) is kept
     * byte for byte. Returns [body] unchanged when there is no such run.
     */
    fun replaceRun(body: String, afterKey: String?, text: String): String {
        val all = JournalParser.splitLines(body).toMutableList()
        val run = parts(body).filterIsInstance<BodyPart.Text>().firstOrNull { it.afterKey == afterKey } ?: return body
        // An empty edit of an empty gap between two blocks stays empty (no new blank line).
        val replacement = if (text.isEmpty() && run.lineCount == 0) emptyList() else JournalParser.splitLines(text).map(::asPlainLine)
        all.subList(run.lineStart, run.lineStart + run.lineCount).clear()
        all.addAll(run.lineStart, replacement)
        return all.joinToString("\n")
    }

    /** A typed line that would open a structural block (or a date heading) gets a trailing space. */
    fun asPlainLine(line: String): String = if (opensStructure(line)) "$line " else line

    fun opensStructure(line: String): Boolean =
        JournalParser.asPlainLine(line) != line || image.matches(line) || file.matches(line) || pageLink.matches(line) ||
            fence.matches(line) || detailsOpen.matches(line) || line == DETAILS_CLOSE || summaryLine.matches(line) || tableRow.matches(line)

    /** "lumo-page:p-…" or "lumo://page/p-…" → the page id. */
    fun pageId(url: String): String? =
        Regex("^(?:lumo-page:|lumo://page/)(p-[0-9a-z-]{1,64})$").matchEntire(url)?.groupValues?.get(1)
}
