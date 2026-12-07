package com.sudhansh6.lumo

/** A page's lazy layout units, not its storage format. IDs belong to occurrences, not media paths or text hashes. */
internal data class PageBodyRow(
    val id: Int,
    val text: String,
    val prefix: String,
    val block: NoteBlock? = null,
    val verbatim: Boolean = false,
    val insertionPoint: Boolean = false,
) {
    val editable get() = block == null && !verbatim
    // Only links the renderer can open suppress the corresponding child-navigation row.
    val linkedIds: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        when {
            block is NoteBlock.PageLink -> setOf(block.id)
            editable || block is NoteBlock.Toggle || block is NoteBlock.Table -> NotesHierarchy.linkedIds(text)
            else -> emptySet()
        }
    }
}

internal class PageBodyDocument private constructor(
    val rows: List<PageBodyRow>, private val terminator: String, private val nextId: Int,
) {
    val linkedIds by lazy(LazyThreadSafetyMode.PUBLICATION) { rows.flatMapTo(hashSetOf()) { it.linkedIds } }
    val body by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildString {
            for (row in rows) if (!row.insertionPoint || row.text.isNotEmpty()) append(row.prefix).append(row.text)
            append(terminator)
        }
    }

    /** Only the edited row changes. A large paste adds rows without reflowing unrelated fields or touching blocks. */
    fun edit(id: Int, input: JournalEdit): Pair<PageBodyDocument, JournalEdit> {
        val text = input.text
        val at = rows.indexOfFirst { it.id == id && it.editable }
        if (at < 0 || rows[at].text == text) return this to input
        val row = rows[at]
        // Neutralize newly typed block markers, not existing unrelated markdown that happens to resemble one.
        val old = row.text.split('\n'); val new = text.split('\n')
        var first = 0; var tail = 0
        while (first < minOf(old.size, new.size) && old[first] == new[first]) first++
        while (tail < minOf(old.size, new.size) - first && old[old.lastIndex-tail] == new[new.lastIndex-tail]) tail++
        var start = input.selectionStart; var end = input.selectionEnd; var offset = 0
        val updated = new.mapIndexed { i, line ->
            val clean = if (i in first until new.size - tail) NoteBody.asPlainLine(line) else line
            offset += line.length
            if (offset < input.selectionStart) start += clean.length - line.length
            if (offset < input.selectionEnd) end += clean.length - line.length
            offset++
            clean
        }.joinToString("\n")
        val pieces = pieces(updated, row.prefix)
        val starts = IntArray(pieces.size)
        for (i in 1 until pieces.size) starts[i] = starts[i-1] + pieces[i-1].second.length + pieces[i].first.length
        val focus = starts.indexOfLast { it <= end }.coerceAtLeast(0)
        var fresh = nextId
        val replacement = pieces.mapIndexed { i, (prefix, part) ->
            PageBodyRow(if (i == focus) id else fresh++, part, prefix, insertionPoint = row.insertionPoint && pieces.size == 1)
        }
        val part = pieces[focus].second
        val field = JournalEdit(part, (start - starts[focus]).coerceIn(0, part.length), (end - starts[focus]).coerceIn(0, part.length))
        return PageBodyDocument(rows.toMutableList().apply { removeAt(at); addAll(at, replacement) }, terminator, fresh) to field
    }

    companion object {
        // Both dimensions matter: a pasted paragraph can be one arbitrarily long line.
        internal const val MAX_CHARS = 2048
        internal const val MAX_LINES = 32

        fun parse(body: String): PageBodyDocument {
            val rawLines = NoteBody.lines(body)
            val lines = if ("\r\n" in body) rawLines.map { it.removeSuffix("\r") } else rawLines
            val parts = NoteBody.parts(lines)
            val rows = ArrayList<PageBodyRow>()
            parts.forEachIndexed { index, part ->
                when (part) {
                    is BodyPart.Text -> if (part.lineCount > 0 || index == parts.lastIndex) {
                        val raw = if (lines === rawLines) part.text else rawLines.subList(part.lineStart, part.lineStart + part.lineCount).joinToString("\n")
                        for ((prefix, text) in pieces(raw, if (part.lineStart > 0) "\n" else "")) {
                            rows += PageBodyRow(rows.size, text, prefix, insertionPoint = part.lineCount == 0)
                        }
                    }
                    is BodyPart.Block -> {
                        val span = part.span
                        val raw = rawLines.subList(span.start, span.end).joinToString("\n")
                        val prefix = if (span.start > 0) "\n" else ""
                        // A giant grid, toggle or code block mustn't become an unbounded composable either.
                        // Show its complete Markdown in bounded reading rows, with its source still protected.
                        if ((span.block is NoteBlock.Table || span.block is NoteBlock.Toggle || span.block is NoteBlock.Code) &&
                            (raw.length > MAX_CHARS || span.end - span.start > MAX_LINES)) {
                            for ((before, text) in pieces(raw, prefix)) rows += PageBodyRow(rows.size, text, before, verbatim = true)
                        } else rows += PageBodyRow(rows.size, raw, prefix, block = span.block)
                    }
                }
            }
            return PageBodyDocument(rows, if (body.endsWith('\n')) "\n" else "", rows.size)
        }

        /** Split at complete lines when possible; otherwise soft-split without adding a source newline. */
        private fun pieces(text: String, firstPrefix: String): List<Pair<String, String>> = buildList {
            var start = 0; var prefix = firstPrefix
            while (true) {
                val cap = start + minOf(MAX_CHARS, text.length - start)
                var end = start; var lastBreak = -1; var lines = 1
                while (end < cap) {
                    if (text[end] == '\n') {
                        lastBreak = end
                        if (lines == MAX_LINES) break
                        lines++
                    }
                    end++
                }
                if (end == text.length) { add(prefix to text.substring(start)); break }
                if (lastBreak >= start) end = lastBreak
                else if (text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) end--
                add(prefix to text.substring(start, end))
                prefix = if (text[end] == '\n') "\n" else ""
                start = end + prefix.length
            }
        }
    }
}
