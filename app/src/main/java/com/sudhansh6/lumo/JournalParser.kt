package com.sudhansh6.lumo

import java.time.LocalDate

enum class JournalStyle { HEADING, HUMAN_DATE, BULLET, NUMBER, CHECKBOX, BOLD, RULE, QUOTE, CALLOUT, LINK, EQUATION, LIST, BLANK }
/** [depth]: heading level, or list nesting depth for LIST. [url]: the target of a LINK. */
data class JournalStyleRange(val start: Int, val end: Int, val style: JournalStyle, val depth: Int = 0, val url: String? = null)
data class JournalReplacement(val start: Int, val end: Int, val display: String)
data class JournalRenderedText(val text: String, val originalToTransformed: IntArray, val transformedToOriginal: IntArray, val styles: List<JournalStyleRange>, val embeds: List<JournalEmbedPosition>)
data class JournalEdit(val text: String, val selectionStart: Int, val selectionEnd: Int = selectionStart)

object JournalParser {
    private val dateHeading = Regex("(?m)^@(\\d{4}-\\d{2}-\\d{2})$")
    private val headingLine = Regex("^@\\d{4}-\\d{2}-\\d{2}$")
    private val embedLine = Regex("^!\\[(voice|video)]\\(((?:voice|video)/[^)]+)\\)$")
    private val bold = Regex("\\*\\*(.+?)\\*\\*")
    private val bullet = Regex("^([ \\t]*)([-*])\\s+.*$")
    private val number = Regex("^([ \\t]*)([0-9]+)\\.\\s+.*$")
    private val checkbox = Regex("^([ \\t]*)(\\[[ xX]?])\\s+.*$")
    private const val ZERO_WIDTH = "\u200B"
    private val headingPrefix = Regex("^(#{1,3}) ")
    private const val CALLOUT_TAG = "> [!callout] "
    private const val PAGE_GLYPH = "\uD83D\uDCC4\u2009"
    private val inlineLink = Regex("(?<!!)\\[([^\\]\\n]+)]\\(([^)\\s]+)\\)")
    private val equation = Regex("(?<![\\\\$])\\$(?! )([^$\\n]+?)(?<! )\\$(?!\\d)")
    private val listLine = Regex("^([ \\t]*)(?:[-*]|[0-9]+\\.|\\[[ xX]?])\\s")

    /** One inline mark: the markup it hides and the style it applies, in original offsets. */
    private class InlineMark(val start: Int, val end: Int, val replacements: List<JournalReplacement>, val style: JournalStyleRange)

    /** Bold, links and equations in one line; overlapping matches keep the earliest. */
    private fun inlineMarks(line: String, offset: Int): List<InlineMark> {
        fun hidden(start: Int, end: Int) = JournalReplacement(start, end, ZERO_WIDTH.repeat(end - start))
        val marks = ArrayList<InlineMark>()
        bold.findAll(line).forEach { m ->
            val s = offset + m.range.first; val e = offset + m.range.last + 1
            marks += InlineMark(s, e, listOf(hidden(s, s + 2), hidden(e - 2, e)), JournalStyleRange(s + 2, e - 2, JournalStyle.BOLD))
        }
        inlineLink.findAll(line).forEach { m ->
            val s = offset + m.range.first; val e = offset + m.range.last + 1
            val textEnd = s + 1 + m.groupValues[1].length
            val url = m.groupValues[2]
            // A page link reads as a page chip: the "[" shows as a page glyph.
            val open = if (NoteBody.pageId(url) != null) JournalReplacement(s, s + 1, PAGE_GLYPH) else hidden(s, s + 1)
            marks += InlineMark(s, e, listOf(open, hidden(textEnd, e)), JournalStyleRange(if (open.display == PAGE_GLYPH) s else s + 1, textEnd, JournalStyle.LINK, url = url))
        }
        if (LinkPreviews.isBareUrlLine(line)) {
            marks += InlineMark(offset, offset + line.length, emptyList(), JournalStyleRange(offset, offset + line.length, JournalStyle.LINK, url = line))
        }
        equation.findAll(line).forEach { m ->
            val s = offset + m.range.first; val e = offset + m.range.last + 1
            marks += InlineMark(s, e, listOf(hidden(s, s + 1), hidden(e - 1, e)), JournalStyleRange(s + 1, e - 1, JournalStyle.EQUATION))
        }
        val accepted = ArrayList<InlineMark>()
        marks.sortedBy { it.start }.forEach { mark -> if (accepted.none { mark.start < it.end && it.start < mark.end }) accepted += mark }
        return accepted
    }

    private fun startsWithEmoji(line: String, at: Int): Boolean {
        if (at >= line.length) return false
        val code = line.codePointAt(at)
        return code >= 0x1F000 || code in 0x2600..0x27BF || code in 0x2B00..0x2BFF
    }

    private fun indentWidth(indent: String) = indent.sumOf { if (it == '\t') 4L else 1L }.toInt()

    /** The run's nesting step: its smallest list indent (Notion exports 4 spaces, Lumo's editor 2). */
    private fun listIndentUnit(lines: List<String>): Int =
        lines.mapNotNull { listLine.find(it)?.groupValues?.get(1)?.let(::indentWidth)?.takeIf { w -> w > 0 } }.minOrNull() ?: 2

    fun parse(source: String): Journal {
        val headings = dateHeading.findAll(source).mapNotNull { match ->
            runCatching { match to LocalDate.parse(match.groupValues[1]) }.getOrNull()
        }.toList()
        if (headings.isEmpty()) return Journal(preamble = source)
        val first = headings.first().first.range.first
        val sections = headings.mapIndexed { index, pair ->
            val match = pair.first
            val date = pair.second
            val lineEnd = match.range.last + 1
            val headingHasNewline = source.getOrNull(lineEnd) == '\n'
            val bodyStart = lineEnd + if (headingHasNewline) 1 else 0
            val nextStart = headings.getOrNull(index + 1)?.first?.range?.first ?: source.length
            val between = source.substring(bodyStart.coerceAtMost(nextStart), nextStart)
            val separator = if (index < headings.lastIndex) when {
                between.endsWith("\n\n") -> "\n\n"
                between.endsWith('\n') -> "\n"
                else -> ""
            } else ""
            val body = if (separator.isEmpty()) between else between.dropLast(separator.length)
            JournalSection(date, body, headingHasNewline, separator)
        }
        return Journal(source.substring(0, first), sections)
    }

    fun parseEmbed(line: String): JournalEmbed? {
        val match = embedLine.matchEntire(line) ?: return null
        val kind = NoteKind.entries.firstOrNull { it.label == match.groupValues[1] && it != NoteKind.TEXT } ?: return null
        if (match.groupValues[1] != match.groupValues[2].substringBefore('/')) return null
        return JournalEmbed(kind, match.groupValues[2])
    }

    fun embeds(body: String): List<JournalEmbedPosition> {
        val result = ArrayList<JournalEmbedPosition>()
        var offset = 0
        splitLines(body).forEach { line ->
            parseEmbed(line)?.let { result += JournalEmbedPosition(LocalDate.MIN, it, offset) }
            offset += line.length + 1
        }
        return result
    }

    /**
     * A typed line that would parse as structure (a media line or a date heading) gets a trailing
     * space so it stays plain text; the text survives and the document structure can't change.
     */
    fun asPlainLine(line: String): String =
        if (parseEmbed(line) != null || headingLine.matches(line)) "$line " else line

    // ---- Editing helpers for the text run (pure; offsets are clamped so no input can throw). ----

    private val linePrefix = Regex("^([ \\t]*)(- |\\* |\\[[ xX]?] |\\d+\\. |# )?")
    private val checkboxLine = Regex("^([ \\t]*)((?:- )?)\\[( |x|X)?] ")
    /** GFM to-do, as Notion exports it: "- [ ] task". */
    private val gfmCheckbox = Regex("^([ \\t]*)- (\\[[ xX]?])\\s+.*$")

    /** The "/query" right before a collapsed caret when the slash starts a word; null closes the menu. */
    fun slashQuery(edit: JournalEdit): String? {
        if (edit.selectionStart != edit.selectionEnd) return null
        val caret = edit.selectionStart.coerceIn(0, edit.text.length)
        val before = edit.text.substring(0, caret)
        val slash = before.lastIndexOf('/')
        if (slash < 0 || (slash > 0 && !before[slash - 1].isWhitespace())) return null
        val query = before.substring(slash + 1)
        return query.takeIf { it.length <= 20 && it.none(Char::isWhitespace) }
    }

    /** Removes the "/query" token before the caret (no-op when there is none). */
    fun withoutSlashToken(edit: JournalEdit): JournalEdit {
        val query = slashQuery(edit) ?: return edit
        val caret = edit.selectionStart.coerceIn(0, edit.text.length)
        val start = caret - query.length - 1
        return JournalEdit(edit.text.removeRange(start, caret), start)
    }

    /** [start, end) of the line holding [offset]. */
    fun lineBounds(text: String, offset: Int): IntRange {
        val at = offset.coerceIn(0, text.length)
        val start = if (at == 0) 0 else text.lastIndexOf('\n', at - 1) + 1
        val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
        return start until end
    }

    /** Sets the caret line's block prefix (bullet, to-do, number, heading, or "" for text); toggling the same kind removes it. */
    fun withLinePrefix(edit: JournalEdit, prefix: String, toggle: Boolean): JournalEdit {
        val caret = edit.selectionStart.coerceIn(0, edit.text.length)
        val bounds = lineBounds(edit.text, caret)
        val lineEnd = bounds.last + 1
        val line = edit.text.substring(bounds.first, lineEnd)
        val match = linePrefix.find(line)
        val indent = match?.groupValues?.get(1).orEmpty()
        val existing = match?.groupValues?.get(2).orEmpty()
        val sameKind = existing.isNotEmpty() && prefix.isNotEmpty() && kindOf(existing) == kindOf(prefix)
        val replaced = indent + (if (toggle && sameKind) "" else prefix) + line.substring(indent.length + existing.length)
        val delta = replaced.length - line.length
        val cursor = (caret + delta).coerceIn(bounds.first + indent.length, bounds.first + replaced.length)
        return JournalEdit(edit.text.replaceRange(bounds.first, lineEnd, replaced), cursor)
    }

    private fun kindOf(prefix: String): Char = when {
        prefix.first().isDigit() -> '1'
        prefix.first() == '*' -> '-'
        else -> prefix.first()
    }

    fun insertText(edit: JournalEdit, insertion: String): JournalEdit {
        val start = minOf(edit.selectionStart, edit.selectionEnd).coerceIn(0, edit.text.length)
        val end = maxOf(edit.selectionStart, edit.selectionEnd).coerceIn(0, edit.text.length)
        return JournalEdit(edit.text.replaceRange(start, end, insertion), start + insertion.length)
    }

    /** Puts [line] on its own line at the caret: replaces a blank caret line, else goes below it. */
    fun insertLine(edit: JournalEdit, line: String): JournalEdit {
        val bounds = lineBounds(edit.text, edit.selectionStart)
        val lineEnd = bounds.last + 1
        return if (edit.text.substring(bounds.first, lineEnd).isBlank()) {
            JournalEdit(edit.text.replaceRange(bounds.first, lineEnd, "$line\n"), bounds.first + line.length + 1)
        } else {
            JournalEdit(edit.text.replaceRange(lineEnd, lineEnd, "\n$line\n"), lineEnd + line.length + 2)
        }
    }

    /** Ticks or unticks the to-do box under [offset]; null when the offset isn't on a box. */
    fun toggledCheckbox(text: String, offset: Int): String? {
        val bounds = lineBounds(text, offset)
        val line = text.substring(bounds.first, bounds.last + 1)
        val match = checkboxLine.find(line) ?: return null
        val gfm = match.groupValues[2].isNotEmpty()
        val boxStart = bounds.first + match.groupValues[1].length + match.groupValues[2].length
        val boxEnd = bounds.first + match.range.last
        if (offset !in boxStart..boxEnd) return null
        val checked = match.groupValues[3].equals("x", ignoreCase = true)
        // GFM boxes keep GFM form ("[ ]"), Lumo's own keep "[]".
        return text.replaceRange(boxStart, boxEnd + 1, if (checked) (if (gfm) "[ ] " else "[] ") else "[x] ")
    }

    fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return listOf("")
        val result = ArrayList<String>()
        var start = 0
        text.forEachIndexed { index, char ->
            if (char == '\n') {
                result += text.substring(start, index)
                start = index + 1
            }
        }
        result += text.substring(start)
        return result
    }

    fun mediaName(path: String): String = path.substringAfterLast('/').removeSuffix(".txt").substringBeforeLast('.')

    fun continueListOnEnter(oldText: String, newText: String, cursor: Int): JournalEdit? {
        val newline = cursor - 1
        if (newline < 0 || newText.getOrNull(newline) != '\n' || newText.length != oldText.length + 1) return null
        if (oldText.substring(0, newline) != newText.substring(0, newline) || oldText.substring(newline) != newText.substring(newline + 1)) return null
        val lineStart = oldText.lastIndexOf('\n', newline - 1) + 1
        val line = oldText.substring(lineStart, newline)
        val bulletMatch = bullet.matchEntire(line)
        val numberMatch = number.matchEntire(line)
        val checkboxMatch = checkbox.matchEntire(line)
        val prefix: String
        val empty: Boolean
        when {
            bulletMatch != null -> {
                val indent = bulletMatch.groupValues[1]
                val marker = bulletMatch.groupValues[2]
                prefix = indent + marker + " "
                empty = line.substring(indent.length + marker.length).trim().isEmpty()
            }
            numberMatch != null -> {
                val indent = numberMatch.groupValues[1]
                val value = numberMatch.groupValues[2].toIntOrNull() ?: return null
                val markerEnd = line.indexOf('.') + 1
                prefix = "$indent${value + 1}. "
                empty = line.substring(markerEnd).trim().isEmpty()
            }
            checkboxMatch != null -> {
                val indent = checkboxMatch.groupValues[1]
                val marker = checkboxMatch.groupValues[2]
                prefix = "$indent[] "
                empty = line.substring(indent.length + marker.length).trim().isEmpty()
            }
            else -> return null
        }
        if (empty) return JournalEdit(newText.removeRange(lineStart, newline + 1), lineStart)
        val text = newText.substring(0, cursor) + prefix + newText.substring(cursor)
        return JournalEdit(text, cursor + prefix.length)
    }

    fun indent(text: String, selectionStart: Int, selectionEnd: Int, direction: Int): JournalEdit {
        if (direction == 0 || text.isEmpty()) return JournalEdit(text, selectionStart, selectionEnd)
        val start = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val end = maxOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val firstLine = text.lastIndexOf('\n', start - 1) + 1
        val lastProbe = if (end > start) end - 1 else start
        val lastLine = text.lastIndexOf('\n', lastProbe - 1) + 1
        val starts = ArrayList<Int>()
        starts += firstLine
        var next = text.indexOf('\n', firstLine).let { if (it < 0) text.length else it + 1 }
        while (next <= lastLine) {
            starts += next
            next = text.indexOf('\n', next).let { if (it < 0) text.length + 1 else it + 1 }
        }
        val changes = ArrayList<Pair<Int, Int>>()
        val output = StringBuilder(text)
        starts.asReversed().forEach { lineStart ->
            if (direction > 0) {
                output.insert(lineStart, "  ")
                changes += lineStart to 2
            } else {
                val remove = when {
                    text.startsWith("\t", lineStart) -> 1
                    text.startsWith("  ", lineStart) -> 2
                    text.startsWith(" ", lineStart) -> 1
                    else -> 0
                }
                if (remove > 0) {
                    output.delete(lineStart, lineStart + remove)
                    changes += lineStart to -remove
                }
            }
        }
        fun adjusted(position: Int): Int = (position + changes.filter { it.first <= position }.sumOf { it.second }).coerceIn(0, output.length)
        return JournalEdit(output.toString(), adjusted(selectionStart), adjusted(selectionEnd))
    }

    fun render(text: String): JournalRenderedText {
        val replacements = ArrayList<JournalReplacement>()
        val originalStyles = ArrayList<JournalStyleRange>()
        val embeds = ArrayList<JournalEmbedPosition>()
        val lines = splitLines(text)
        val unit = listIndentUnit(lines)
        var offset = 0
        lines.forEach { line ->
            val end = offset + line.length
            val embed = parseEmbed(line)
            if (embed != null) {
                replacements += JournalReplacement(offset, end, ZERO_WIDTH)
                embeds += JournalEmbedPosition(LocalDate.MIN, embed, offset)
            } else if (line.isEmpty()) {
                // A blank line is paragraph spacing (a short paragraph), not a full-height empty line.
                if (lines.size > 1) {
                    replacements += JournalReplacement(offset, offset, ZERO_WIDTH)
                    // Compose normalizes paragraphs in insertion order, not sorted order.
                    originalStyles += JournalStyleRange(offset, offset, JournalStyle.BLANK)
                }
            } else {
                val rule = Regex("^([ \\t]*)---[ \\t]*$").matchEntire(line)
                val heading = headingPrefix.find(line)
                val bulletMatch = bullet.matchEntire(line)
                val numberMatch = number.matchEntire(line)
                val checkboxMatch = checkbox.matchEntire(line)
                val gfmMatch = gfmCheckbox.matchEntire(line)
                fun hide(start: Int, length: Int) { if (length > 0) replacements += JournalReplacement(start, start + length, ZERO_WIDTH.repeat(length)) }
                fun list(indent: String) {
                    val depth = indentWidth(indent) / unit
                    hide(offset, indent.length)
                    originalStyles += JournalStyleRange(offset, end, JournalStyle.LIST, depth)
                }
                when {
                    rule != null -> {
                        val start = offset + rule.groupValues[1].length
                        replacements += JournalReplacement(start, start + 3, ZERO_WIDTH)
                        originalStyles += JournalStyleRange(start, end, JournalStyle.RULE)
                    }
                    heading != null -> {
                        val prefix = heading.value.length
                        hide(offset, prefix)
                        originalStyles += JournalStyleRange(offset, end, JournalStyle.HEADING, depth = heading.groupValues[1].length)
                    }
                    line.startsWith(CALLOUT_TAG) -> {
                        hide(offset, CALLOUT_TAG.length)
                        originalStyles += JournalStyleRange(offset, end, JournalStyle.CALLOUT)
                    }
                    line.startsWith("> ") && startsWithEmoji(line, 2) -> {
                        hide(offset, 2)
                        originalStyles += JournalStyleRange(offset, end, JournalStyle.CALLOUT)
                    }
                    line.startsWith("> ") -> {
                        hide(offset, 2)
                        originalStyles += JournalStyleRange(offset, end, JournalStyle.QUOTE)
                    }
                    gfmMatch != null -> {
                        val indent = gfmMatch.groupValues[1]
                        val start = offset + indent.length
                        val checked = gfmMatch.groupValues[2].contains('x', ignoreCase = true)
                        list(indent)
                        hide(start, 2)
                        replacements += JournalReplacement(start + 2, start + 2 + gfmMatch.groupValues[2].length, (if (checked) "\u2611" else "\u2610") + ZERO_WIDTH.repeat(gfmMatch.groupValues[2].length - 1))
                        originalStyles += JournalStyleRange(start + 2, start + 2 + gfmMatch.groupValues[2].length, JournalStyle.CHECKBOX)
                    }
                    bulletMatch != null -> {
                        val indent = bulletMatch.groupValues[1]
                        val start = offset + indent.length
                        val depth = indentWidth(indent) / unit
                        list(indent)
                        val glyph = when (depth) { 0 -> "•"; 1 -> "◦"; else -> "▪" }
                        replacements += JournalReplacement(start, start + 1, glyph)
                        originalStyles += JournalStyleRange(start, start + 1, JournalStyle.BULLET, depth)
                    }
                    numberMatch != null -> {
                        val start = offset + numberMatch.groupValues[1].length
                        list(numberMatch.groupValues[1])
                        originalStyles += JournalStyleRange(start, end, JournalStyle.NUMBER)
                    }
                    checkboxMatch != null -> {
                        val start = offset + checkboxMatch.groupValues[1].length
                        val checked = checkboxMatch.groupValues[2].contains('x', ignoreCase = true)
                        list(checkboxMatch.groupValues[1])
                        replacements += JournalReplacement(start, start + 2, if (checked) "☑$ZERO_WIDTH" else "☐$ZERO_WIDTH")
                        originalStyles += JournalStyleRange(start, start + 2, JournalStyle.CHECKBOX)
                    }
                    line.startsWith("@") -> originalStyles += JournalStyleRange(offset, end, JournalStyle.HUMAN_DATE)
                }
                inlineMarks(line, offset).forEach { mark ->
                    replacements += mark.replacements
                    originalStyles += mark.style
                }
            }
            offset = end + 1
        }
        val sorted = replacements.sortedBy { it.start }
        val transformedLength = text.length + sorted.sumOf { it.display.length - (it.end - it.start) }
        val transformed = StringBuilder(transformedLength)
        val originalToTransformed = IntArray(text.length + 1)
        val transformedToOriginal = IntArray(transformedLength + 1)
        var original = 0
        var replacementIndex = 0
        while (original < text.length) {
            val replacement = sorted.getOrNull(replacementIndex)?.takeIf { it.start == original }
            if (replacement != null && replacement.end == replacement.start) {
                // An insertion (blank-line spacer): display-only characters that all map back to `original`.
                for (step in 0..replacement.display.length) transformedToOriginal[transformed.length + step] = original
                transformed.append(replacement.display)
                replacementIndex++
            } else if (replacement != null) {
                val originalLength = replacement.end - replacement.start
                val displayLength = replacement.display.length
                val transformedStart = transformed.length
                for (step in 0..originalLength) originalToTransformed[original + step] = transformedStart + step * displayLength / originalLength
                for (step in 0..displayLength) transformedToOriginal[transformedStart + step] = original + step * originalLength / displayLength
                transformed.append(replacement.display)
                original = replacement.end
                replacementIndex++
            } else {
                originalToTransformed[original] = transformed.length
                transformedToOriginal[transformed.length] = original
                transformed.append(text[original])
                original++
            }
        }
        sorted.drop(replacementIndex).filter { it.start == text.length && it.end == it.start }.forEach { insertion ->
            for (step in 0..insertion.display.length) transformedToOriginal[transformed.length + step] = text.length
            transformed.append(insertion.display)
        }
        originalToTransformed[text.length] = transformed.length
        transformedToOriginal[transformed.length] = text.length
        val spans = originalStyles.mapNotNull { range ->
            val start = originalToTransformed[range.start.coerceIn(0, text.length)]
            val end = originalToTransformed[range.end.coerceIn(0, text.length)]
            // A blank line's display-only spacer is just before its newline (or EOF).
            if (range.style == JournalStyle.BLANK) range.copy(start = start - 1, end = start)
            else if (end > start) range.copy(start = start, end = end) else null
        }
        return JournalRenderedText(transformed.toString(), originalToTransformed, transformedToOriginal, spans, embeds)
    }
}
