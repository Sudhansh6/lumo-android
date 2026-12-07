package com.sudhansh6.lumo

/** Small, allocation-light markdown parser for the shortcuts supported in the journal. */
enum class MarkdownBlockKind { HEADING, BULLET, TODO, QUOTE, PARAGRAPH }

data class MarkdownLine(
    val raw: String,
    val kind: MarkdownBlockKind,
    val prefixLength: Int,
    val content: String
)

data class MarkdownRange(val start: Int, val end: Int)

object MarkdownParser {
    private val boldPattern = Regex("\\*\\*(.+?)\\*\\*")

    fun parseLine(raw: String): MarkdownLine {
        val trimmed = raw.trimStart()
        val indent = raw.length - trimmed.length
        val (kind, prefix) = when {
            trimmed.startsWith("# ") -> MarkdownBlockKind.HEADING to 2
            trimmed.startsWith("- [] ") -> MarkdownBlockKind.TODO to 5
            trimmed.startsWith("- [ ] ") -> MarkdownBlockKind.TODO to 6
            trimmed.startsWith("[] ") -> MarkdownBlockKind.TODO to 3
            trimmed.startsWith("[ ] ") -> MarkdownBlockKind.TODO to 4
            trimmed.startsWith("- ") -> MarkdownBlockKind.BULLET to 2
            trimmed.startsWith("> ") -> MarkdownBlockKind.QUOTE to 2
            else -> MarkdownBlockKind.PARAGRAPH to 0
        }
        val prefixLength = indent + prefix
        return MarkdownLine(raw, kind, prefixLength, raw.drop(prefixLength.coerceAtMost(raw.length)))
    }

    fun parse(text: String): List<MarkdownLine> = text.split('\n').map(::parseLine)

    /** Bold content ranges, retaining the source markers so caret offsets never shift. */
    fun boldRanges(text: String): List<MarkdownRange> = boldPattern.findAll(text)
        .mapNotNull { match ->
            val group = match.groups[1] ?: return@mapNotNull null
            MarkdownRange(group.range.first, group.range.last + 1)
        }
        .toList()
}

/** Block model of a hierarchical page (docs/INTERFACE.md "Hierarchical pages and Spaces"). */
sealed class PageBlock {
    data class Heading(val level: Int, val text: String) : PageBlock()
    data class Todo(val checked: Boolean, val text: String, val indent: Int) : PageBlock()
    data class Bullet(val text: String, val indent: Int) : PageBlock()
    data class Numbered(val number: Int, val text: String, val indent: Int) : PageBlock()
    data class Quote(val text: String) : PageBlock()
    data class Callout(val text: String) : PageBlock()
    data class Code(val language: String, val text: String) : PageBlock()
    data class Toggle(val title: String, val children: List<PageBlock>) : PageBlock()
    data object Divider : PageBlock()
    data class Image(val path: String, val alt: String) : PageBlock()
    data class FileLink(val path: String, val name: String) : PageBlock()
    data class PageLink(val id: String, val title: String) : PageBlock()
    data class Table(val rows: List<List<String>>) : PageBlock()
    data class Paragraph(val text: String) : PageBlock()
}

/** Parses the stored page dialect into blocks. Pure; safe on any input. */
object PageMarkdown {
    const val PAGE_SCHEME = "lumo://page/"
    private val heading = Regex("^(#{1,3})\\s+(.*)$")
    private val todo = Regex("^[-*]\\s+\\[([ xX])]\\s?(.*)$")
    private val bullet = Regex("^[-*]\\s+(.*)$")
    private val numbered = Regex("^(\\d{1,4})[.)]\\s+(.*)$")
    private val image = Regex("^!\\[([^]]*)]\\(([^)]+)\\)$")
    private val link = Regex("^\\[([^]]+)]\\(([^)]+)\\)$")
    private val summary = Regex("^<summary>(.*?)</summary>(.*)$")
    private val divider = Regex("^(-{3,}|\\*{3,}|_{3,})$")
    private const val CALLOUT = "> [!callout] "

    fun pageLink(id: String) = "$PAGE_SCHEME$id"

    fun blocks(body: String): List<PageBlock> = parse(body.replace("\r\n", "\n").split('\n'), 0).first

    /** Parses from [start] until the end or an unmatched `</details>`; returns the blocks and the next index. */
    private fun parse(lines: List<String>, start: Int, depth: Int = 0): Pair<List<PageBlock>, Int> {
        val out = mutableListOf<PageBlock>()
        var i = start
        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trim()
            val indent = (raw.length - raw.trimStart().length) / 2
            when {
                line.isEmpty() -> i++
                line == "</details>" -> return out to i + 1
                line.startsWith("<details") && depth < 8 -> {
                    var j = i + 1
                    var title = ""
                    var inline = ""
                    while (j < lines.size && lines[j].isBlank()) j++
                    summary.find(lines.getOrNull(j)?.trim().orEmpty())?.let { title = it.groupValues[1].trim(); inline = it.groupValues[2].trim(); j++ }
                    val (children, next) = parse(lines, j, depth + 1)
                    out += PageBlock.Toggle(title, (if (inline.isNotEmpty()) listOf(PageBlock.Paragraph(inline)) else emptyList()) + children)
                    i = next
                }
                line.startsWith("```") -> {
                    val language = line.removePrefix("```").trim()
                    val code = mutableListOf<String>()
                    var j = i + 1
                    while (j < lines.size && !lines[j].trim().startsWith("```")) code += lines[j++]
                    out += PageBlock.Code(language, code.joinToString("\n"))
                    i = j + 1
                }
                line.startsWith("|") -> {
                    val rows = mutableListOf<List<String>>()
                    var j = i
                    while (j < lines.size && lines[j].trim().startsWith("|")) {
                        val cells = lines[j].trim().trim('|').split('|').map(String::trim)
                        if (!cells.all { it.matches(Regex(":?-{3,}:?")) }) rows += cells
                        j++
                    }
                    out += PageBlock.Table(rows)
                    i = j
                }
                else -> { out += lineBlock(line, indent); i++ }
            }
        }
        return out to i
    }

    private fun lineBlock(line: String, indent: Int): PageBlock {
        heading.find(line)?.let { return PageBlock.Heading(it.groupValues[1].length, it.groupValues[2].trim()) }
        if (divider.matches(line)) return PageBlock.Divider
        if (line.startsWith(CALLOUT.trimEnd())) return PageBlock.Callout(line.removePrefix(CALLOUT.trimEnd()).trim())
        if (line.startsWith(">")) return PageBlock.Quote(line.removePrefix(">").trim())
        todo.find(line)?.let { return PageBlock.Todo(it.groupValues[1].isNotBlank(), it.groupValues[2], indent) }
        bullet.find(line)?.let { return PageBlock.Bullet(it.groupValues[1], indent) }
        numbered.find(line)?.let { return PageBlock.Numbered(it.groupValues[1].toInt(), it.groupValues[2], indent) }
        image.find(line)?.let { return PageBlock.Image(it.groupValues[2], it.groupValues[1]) }
        link.find(line)?.let { match ->
            val target = match.groupValues[2]
            if (target.startsWith(PAGE_SCHEME)) return PageBlock.PageLink(target.removePrefix(PAGE_SCHEME), match.groupValues[1])
            if (target.startsWith("media/")) return PageBlock.FileLink(target, match.groupValues[1])
        }
        return PageBlock.Paragraph(line)
    }
}
