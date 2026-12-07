package com.sudhansh6.lumo

/**
 * Plain text from note Markdown, for anything that shows or matches note text outside the editor:
 * Search snippets and titles, the search index, Ask context. One helper so every surface agrees.
 * Links keep their text (page links their title), markup and HTML-ish toggle tags go, media lines go.
 */
object NoteText {
    private val fence = Regex("^```.*$")
    private val rule = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$") // ---, * * *, ___: a divider, not text
    private val tableSeparator = Regex("^\\|(\\s*:?-{1,}:?\\s*\\|)+$")
    private val tableRow = Regex("^\\|(.*)\\|$")
    private val heading = Regex("^#{1,6}\\s+")
    private val quote = Regex("^>\\s?(\\[!callout]\\s*)?")
    private val todo = Regex("^([ \\t]*)(?:[-*]\\s+)?\\[[ xX]?](?:\\s+|$)")
    // An empty item ("- " is trimmed to "-" first) is a marker with nothing after it: no text either (QA Q39).
    private val bullet = Regex("^([ \\t]*)[-*+](?:\\s+|$)")
    private val image = Regex("!\\[([^\\]]*)]\\([^)]*\\)")
    private val link = Regex("\\[([^\\]]*)]\\([^)]*\\)")
    private val wikiLink = Regex("\\[\\[([^\\]|]+)(?:\\|([^\\]]+))?]]")
    private val strayPageRef = Regex("\\(?(?:lumo-page:|lumo://page/)p-[0-9a-z-]+\\)?")
    private val tags = Regex("</?(?:details|summary|br|p|div|span|u|b|i|em|strong)\\s*/?>", RegexOption.IGNORE_CASE)
    private val boldItalic = Regex("(\\*\\*\\*|___)(.+?)\\1")
    private val bold = Regex("(\\*\\*|__)(.+?)\\1")
    private val italicStar = Regex("(?<![*\\w])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![*\\w])")
    private val italicUnderscore = Regex("(?<![_\\w])_(?!\\s)(.+?)(?<!\\s)_(?![_\\w])")
    private val strike = Regex("~~(.+?)~~")
    private val code = Regex("`([^`]*)`")
    private val equation = Regex("(?<![\\\\$])\\$(?! )([^$\\n]+?)(?<! )\\$(?!\\d)")

    fun plain(markdown: String): String {
        val out = ArrayList<String>()
        markdown.replace("\r\n", "\n").split('\n').forEach { raw ->
            if (JournalParser.parseEmbed(raw) != null) return@forEach // media lines have their own rows
            if (fence.matches(raw) || tableSeparator.matches(raw) || rule.matches(raw)) return@forEach
            var line = raw
            tableRow.matchEntire(line)?.let { row -> line = NoteBody.cells(line).filter(String::isNotBlank).joinToString(" · ") }
            line = line.replace(tags, " ").trim()
            line = heading.replace(line, "")
            line = quote.replace(line, "")
            line = todo.replace(line, "$1")
            line = bullet.replace(line, "$1")
            line = inline(line).trim()
            out += line
        }
        // Collapse blank runs left by removed markup into single paragraph breaks.
        return out.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").replace(Regex("[ \\t]{2,}"), " ").trim()
    }

    /**
     * A page's one-line excerpt for its inline preview: the first non-blank plain line of its text,
     * skipping structural blocks (child page links, tables, toggles, media).
     */
    fun excerpt(body: String, max: Int = 140): String {
        val text = NoteBody.parts(body).filterIsInstance<BodyPart.Text>().joinToString("\n") { it.text }
        return plain(text).lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() }?.take(max).orEmpty()
    }

    /** Inline markup only (one line): links → text, emphasis/code/equation markers dropped. */
    fun inline(text: String): String {
        var line = text
        line = image.replace(line) { it.groupValues[1] }
        line = link.replace(line) { it.groupValues[1] }
        line = wikiLink.replace(line) { it.groupValues[2].ifBlank { it.groupValues[1] } }
        line = strayPageRef.replace(line, "")
        line = boldItalic.replace(line) { it.groupValues[2] }
        line = bold.replace(line) { it.groupValues[2] }
        line = italicStar.replace(line) { it.groupValues[1] }
        line = italicUnderscore.replace(line) { it.groupValues[1] }
        line = strike.replace(line) { it.groupValues[1] }
        line = code.replace(line) { it.groupValues[1] }
        line = equation.replace(line) { it.groupValues[1] }
        return line
    }
}
