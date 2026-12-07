package com.sudhansh6.lumo

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate

/*
 * Notion block ↔ Lumo Markdown, one Notion block per Lumo segment (a line, a list item with its indented
 * children, a toggle, a code fence, a table). Pure: the sync (NotionSync) fetches, downloads and writes.
 *
 * Lumo forms: paragraph = text ("" = an empty paragraph), "# "/"## "/"### " headings, "[] "/"[x] " to-dos,
 * "- " bullets, "1. " numbers, "> " quote, "> 💡 "/"> [!callout] " callout, ``` code, "---" divider,
 * <details><summary>…</summary> toggles, [Title](lumo-page:p-…) pages, ![caption](media/notion/…) images,
 * [name](media/notion/…) files. A line ending in two spaces continues the same block (Notion's soft line break);
 * children are indented two spaces. Anything else from Notion renders read-only and is never pushed or deleted.
 */

/** A fetched block and, for types that hold content, its fetched children. */
data class NotionNode(val json: JsonObject, val children: List<NotionNode> = emptyList()) {
    val id: String get() = json.str("id").orEmpty()
    val type: String get() = json.str("type").orEmpty()
    val hasChildren: Boolean get() = json.bool("has_children")
    val data: JsonObject get() = json.obj(type) ?: JsonObject(emptyMap())
    val lastEdited: String get() = json.str("last_edited_time").orEmpty()
}

/** One rendered block: its Lumo Markdown; [readOnly] blocks are Notion's to change. */
data class NotionItem(val id: String, val type: String, val md: String, val readOnly: Boolean = false)

object NotionIds {
    fun hex(id: String): String = id.replace("-", "").lowercase()
    fun dashed(id: String): String = hex(id).let { if (it.length != 32) it else "${it.substring(0, 8)}-${it.substring(8, 12)}-${it.substring(12, 16)}-${it.substring(16, 20)}-${it.substring(20)}" }
    /** The Lumo page id the Notion import (and sync) gives a Notion page. */
    fun lumoPage(notionId: String): String = "p-" + hex(notionId)
    /** Only structural Notion ids identify legacy duplicates; titles are never an identity. */
    fun fromLumo(id: String): String? = id.takeIf { it.startsWith("p-") }?.removePrefix("p-")?.let(::hex)
        ?.takeIf { it.length == 32 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    fun url(id: String): String = "https://www.notion.so/" + hex(id)
}

/** Rich text ↔ inline Markdown: bold, links, page/date/user mentions, equations, soft line breaks. */
object NotionText {
    const val SOFT_BREAK = "  \n"

    fun plain(rich: List<JsonObject>): String = rich.joinToString("") { it.str("plain_text").orEmpty() }

    fun toMd(rich: List<JsonObject>, lumoId: (String) -> String = NotionIds::lumoPage): String =
        rich.joinToString("") { piece(it, lumoId) }.replace("\n", SOFT_BREAK)

    private fun piece(item: JsonObject, lumoId: (String) -> String): String = when (item.str("type")) {
        "text" -> {
            val text = item.obj("text")
            val content = text?.str("content").orEmpty()
            val url = text?.obj("link")?.str("url")
            val linked = when {
                url == null || content.isEmpty() -> content
                internalPage(url) != null -> "[${linkText(content)}](${PageLinks.SCHEME}${lumoId(internalPage(url)!!)})"
                else -> "[${linkText(content)}]($url)"
            }
            if (item.obj("annotations")?.bool("bold") == true) bold(linked) else linked
        }
        "mention" -> {
            val mention = item.obj("mention")
            when (mention?.str("type")) {
                "page" -> "[${linkText(item.str("plain_text").orEmpty().ifBlank { "Untitled" })}](${PageLinks.SCHEME}${lumoId(mention.obj("page")?.str("id").orEmpty())})"
                "date" -> mention.obj("date")?.str("start")?.take(10).orEmpty()
                else -> item.str("plain_text").orEmpty()
            }
        }
        "equation" -> "$" + item.obj("equation")?.str("expression").orEmpty() + "$"
        else -> item.str("plain_text").orEmpty()
    }

    private fun bold(text: String): String {
        val core = text.trim()
        if (core.isEmpty()) return text
        val lead = text.substring(0, text.indexOf(core))
        return lead + "**" + core + "**" + text.substring(lead.length + core.length)
    }

    private fun linkText(text: String) = text.replace('[', '(').replace(']', ')').replace("\n", " ")

    /** Notion's own page links ("/<hex>" or notion.so/…-<hex>): the page id, else null. */
    private fun internalPage(url: String): String? {
        val path = when {
            url.startsWith("/") -> url
            url.startsWith("https://www.notion.so/") || url.startsWith("https://notion.so/") -> url.substringAfter("notion.so")
            else -> return null
        }.substringBefore('?').substringBefore('#')
        return Regex("([0-9a-f]{32})$").find(path.replace("-", ""))?.groupValues?.get(1)
    }

    /** Lumo inline Markdown → Notion rich text. [notionPage] maps a Lumo page id to its Notion page (null = not in Notion). */
    fun toRich(md: String, notionPage: (String) -> String?): JsonArray {
        val text = md.replace(SOFT_BREAK, "\n")
        val out = ArrayList<JsonElement>()
        var at = 0
        fun plainUpTo(end: Int) { if (end > at) out += texts(text.substring(at, end), bold = false, link = null) }
        for (match in token.findAll(text)) {
            plainUpTo(match.range.first)
            val g = match.groups
            when {
                g[2] != null -> {
                    val notion = notionPage(g[2]!!.value)
                    out += if (notion != null) listOf(buildJsonObject {
                        put("type", "mention")
                        put("mention", buildJsonObject { put("type", "page"); put("page", buildJsonObject { put("id", NotionIds.dashed(notion)) }) })
                    }) else texts(g[1]!!.value, bold = false, link = null)
                }
                g[4] != null -> out += texts(g[3]!!.value, bold = false, link = g[4]!!.value)
                g[5] != null -> out += texts(g[5]!!.value, bold = true, link = null)
                g[6] != null -> out += buildJsonObject { put("type", "equation"); put("equation", buildJsonObject { put("expression", g[6]!!.value) }) }
                g[7] != null -> out += buildJsonObject {
                    put("type", "mention")
                    put("mention", buildJsonObject { put("type", "date"); put("date", buildJsonObject { put("start", g[7]!!.value) }) })
                }
            }
            at = match.range.last + 1
        }
        plainUpTo(text.length)
        return JsonArray(out)
    }

    /** Plain text in ≤ 2000-character pieces (Notion's per-object limit). */
    fun plainRich(text: String): JsonArray = JsonArray(texts(text, bold = false, link = null))

    private fun texts(content: String, bold: Boolean, link: String?): List<JsonObject> = content.chunked(2000).map { chunk ->
        buildJsonObject {
            put("type", "text")
            put("text", buildJsonObject {
                put("content", chunk)
                if (link != null) put("link", buildJsonObject { put("url", link) })
            })
            if (bold) put("annotations", buildJsonObject { put("bold", true) })
        }
    }

    private val token = Regex(
        """\[([^\]]*)]\((?:lumo-page:|lumo://page/)(p-[0-9a-z-]{1,64})\)""" +
            """|\[([^\]]*)]\(((?:https?|mailto):[^)\s]+)\)""" +
            """|\*\*(\S(?:.*?\S)?)\*\*""" +
            """|\$(\S(?:[^$\n]*?\S)?)\$(?!\d)""" +
            """|(?<![\w-])(\d{4}-\d{2}-\d{2})(?![\w-])"""
    )
}

/** What rendering and building need from the sync: titles, ids, local media, the journal's day headings. */
class NotionContext(
    val title: (notionId: String) -> String? = { null },
    /** Notion page → Lumo page id (the import's p-<hex> unless the mapping says otherwise). */
    val lumoId: (notionId: String) -> String = NotionIds::lumoPage,
    /** Lumo page id → its Notion page, or null when it isn't in Notion. */
    val notionId: (lumoId: String) -> String? = { null },
    /** An image/file block → its local `media/notion/…` path (downloaded now: Notion's URLs expire), or null. */
    val media: (NotionNode) -> String? = { null },
    /** A journal day heading for "@date" lines: the month page's heading style; null outside the journal. */
    val dayHeading: ((LocalDate, String?) -> JsonObject)? = null,
)

object NotionBlocks {
    /** Block types Lumo edits; everything else is read-only. */
    val supported = setOf(
        "paragraph", "heading_1", "heading_2", "heading_3", "to_do", "bulleted_list_item", "numbered_list_item",
        "toggle", "quote", "callout", "code", "divider", "child_page", "link_to_page", "image", "file", "pdf", "video", "audio"
    )
    /** Types whose children the sync fetches (content Lumo shows). */
    val withChildren = setOf(
        "paragraph", "to_do", "bulleted_list_item", "numbered_list_item", "toggle", "quote", "callout",
        "heading_1", "heading_2", "heading_3", "column_list", "column", "synced_block", "table"
    )
    private val textTypes = setOf("paragraph", "heading_1", "heading_2", "heading_3", "to_do", "bulleted_list_item", "numbered_list_item", "quote", "callout", "toggle")
    private val childCapable = setOf("paragraph", "to_do", "bulleted_list_item", "numbered_list_item", "toggle", "quote", "callout")

    // --- Pull: Notion → Lumo ---

    /** A container's children as items, numbering list runs the way Notion shows them. */
    fun render(nodes: List<NotionNode>, ctx: NotionContext): List<NotionItem> {
        var ordinal = 0
        return nodes.map { node ->
            ordinal = if (node.type == "numbered_list_item") ordinal + 1 else 0
            val (md, readOnly) = renderNode(node, ordinal, ctx)
            NotionItem(node.id, node.type, md, readOnly)
        }
    }

    private fun lines(nodes: List<NotionNode>, ctx: NotionContext): List<String> = render(nodes, ctx).flatMap { it.md.split("\n") }

    fun renderNode(node: NotionNode, ordinal: Int, ctx: NotionContext): Pair<String, Boolean> {
        val d = node.data
        val text = NotionText.toMd(d.array("rich_text"), ctx.lumoId)
        val head = when (node.type) {
            "paragraph" -> text
            "heading_1" -> "# $text"
            "heading_2" -> "## $text"
            "heading_3" -> "### $text"
            "to_do" -> (if (d.bool("checked")) "[x] " else "[] ") + text
            "bulleted_list_item" -> "- $text"
            "numbered_list_item" -> "$ordinal. $text"
            "quote" -> "> $text"
            "callout" -> "> " + (d.obj("icon")?.takeIf { it.str("type") == "emoji" }?.str("emoji")?.let { "$it " } ?: "[!callout] ") + text
            "toggle" -> return listOf("<details><summary>$text</summary>").plus(lines(node.children, ctx)).plus("</details>").joinToString("\n") to false
            "code" -> return (listOf("```" + language(d.str("language"))) + NotionText.plain(d.array("rich_text")).split("\n") + "```").joinToString("\n") to false
            "divider" -> "---"
            // A page is structure, not an editable text block. Removing a preview must never trash its page.
            "child_page" -> return "[${title(d.str("title"))}](${PageLinks.SCHEME}${ctx.lumoId(node.id)})" to true
            "link_to_page" -> d.str("page_id")?.let { "[${title(ctx.title(it))}](${PageLinks.SCHEME}${ctx.lumoId(it)})" } ?: return unsupported(node, ctx)
            "image" -> ctx.media(node)?.let { "![${caption(d)}]($it)" } ?: return unsupported(node, ctx)
            "file", "pdf", "video", "audio" -> ctx.media(node)?.let { "[${caption(d).ifBlank { d.str("name") ?: node.type }}]($it)" } ?: return unsupported(node, ctx)
            else -> return unsupported(node, ctx)
        }
        val children = if (node.type in childCapable || node.type.startsWith("heading_")) lines(node.children, ctx).map { "  $it" } else emptyList()
        return (listOf(head) + children).joinToString("\n") to false
    }

    /** Read-only: shown (columns and synced blocks keep their text, tables their cells), never pushed or deleted. */
    private fun unsupported(node: NotionNode, ctx: NotionContext): Pair<String, Boolean> {
        val label = node.type.replace('_', ' ')
        val md = when (node.type) {
            "table" -> table(node).ifEmpty { "[⧉ Notion table](${NotionIds.url(node.id)})" }
            "column_list", "synced_block" -> {
                val inner = node.children.flatMap { child -> if (child.type == "column") lines(child.children, ctx) else lines(listOf(child), ctx) }
                if (inner.isEmpty()) "[⧉ Notion $label](${NotionIds.url(node.id)})"
                else (listOf("<details><summary>⧉ Notion $label · edit in Notion</summary>") + inner + "</details>").joinToString("\n")
            }
            "bookmark", "embed", "link_preview" -> "[⧉ Notion $label](${node.data.str("url") ?: NotionIds.url(node.id)})"
            else -> "[⧉ Notion $label](${NotionIds.url(node.id)})"
        }
        return md to true
    }

    private fun table(node: NotionNode): String {
        val rows = node.children.filter { it.type == "table_row" }.map { row ->
            row.data["cells"].let { cells -> (cells as? JsonArray)?.map { cell -> (cell as? JsonArray)?.mapNotNull { it as? JsonObject }?.let(NotionText::plain).orEmpty() }.orEmpty() }
                .map { it.replace("|", "/").replace("\n", " ").trim() }
        }
        if (rows.isEmpty()) return ""
        val width = rows.maxOf { it.size }.coerceAtLeast(1)
        fun line(cells: List<String>) = "| " + (0 until width).joinToString(" | ") { cells.getOrElse(it) { "" } } + " |"
        return (listOf(line(rows.first()), "|" + (0 until width).joinToString("|") { " --- " } + "|") + rows.drop(1).map(::line)).joinToString("\n")
    }

    private fun title(value: String?) = value.orEmpty().replace('[', '(').replace(']', ')').replace("\n", " ").trim().ifEmpty { "Untitled" }
    private fun caption(d: JsonObject) = NotionText.plain(d.array("caption")).replace('[', '(').replace(']', ')').replace("\n", " ")

    /** Notion's language name as a fence tag ("plain text" → "plain-text"). */
    fun language(name: String?): String = name.orEmpty().replace(' ', '-').filter { it.isLetterOrDigit() || it in "_+.#-" }
    private fun notionLanguage(tag: String): String = tag.replace('-', ' ').ifBlank { "plain text" }.let { if (it in languages) it else "plain text" }
    private val languages = setOf(
        "abap", "arduino", "bash", "basic", "c", "clojure", "coffeescript", "c++", "c#", "css", "dart", "diff", "docker", "elixir", "elm",
        "erlang", "flow", "fortran", "f#", "gherkin", "glsl", "go", "graphql", "groovy", "haskell", "html", "java", "javascript", "json",
        "julia", "kotlin", "latex", "less", "lisp", "livescript", "lua", "makefile", "markdown", "markup", "matlab", "mermaid", "nix",
        "objective-c", "ocaml", "pascal", "perl", "php", "plain text", "powershell", "prolog", "protobuf", "python", "r", "reason", "ruby",
        "rust", "sass", "scala", "scheme", "scss", "shell", "sql", "swift", "typescript", "vb.net", "verilog", "vhdl", "visual basic",
        "webassembly", "xml", "yaml"
    )

    // --- Lumo segments ---

    private val fenceOpen = Regex("^```[A-Za-z0-9_+.#-]*$")
    private val tableRow = Regex("^\\|.*\\|$")

    /** A body as segments, one per Notion block. Joining them with "\n" gives the body back. */
    fun segments(body: String): List<String> {
        if (body.isEmpty()) return emptyList()
        val lines = body.removeSuffix("\n").split("\n")
        val out = ArrayList<String>()
        var i = 0
        while (i < lines.size) {
            val start = i
            val line = lines[i]
            when {
                fenceOpen.matches(line) -> { i++; while (i < lines.size && lines[i] != "```") i++; i = minOf(i + 1, lines.size) }
                line.startsWith("<details>") -> {
                    var depth = 0
                    while (i < lines.size) {
                        if (lines[i].startsWith("<details>")) depth++
                        if (lines[i] == "</details>") depth--
                        i++
                        if (depth == 0) break
                    }
                }
                tableRow.matches(line) -> while (i < lines.size && tableRow.matches(lines[i])) i++
                else -> {
                    i++
                    while (i < lines.size && (lines[i - 1].endsWith("  ") || lines[i].startsWith("  ") || lines[i].startsWith("\t"))) i++
                }
            }
            out += lines.subList(start, i).joinToString("\n")
        }
        return out
    }

    // --- Push: Lumo → Notion ---

    private val pageLine = Regex("""^\[([^\]]*)]\((?:lumo-page:|lumo://page/)(p-[0-9a-z-]{1,64})\)$""")
    /** Media on the phone (Notion's downloaded files, Lumo's voice/video/images): stays local. */
    private val localLine = Regex("""^!?\[[^\]]*]\((?!https?:|mailto:|lumo-page:|lumo://)[^)\s]+\)$""")
    private val dayLine = Regex("""^@(\d{4}-\d{2}-\d{2})$""")
    private val summary = Regex("^<details>(?:<summary>(.*)</summary>)?$")
    private val numbered = Regex("^\\d+[.)] ")

    /** Whether Notion can hold [md] (else it stays on the phone, never pushed). */
    fun pushable(md: String, ctx: NotionContext): Boolean = blocks(md, ctx).isNotEmpty()

    /** [md] as Notion blocks to append (usually one; children a type can't hold follow as siblings). */
    fun blocks(md: String, ctx: NotionContext): List<JsonObject> {
        val lines = md.split("\n")
        val first = lines.first()
        dayLine.matchEntire(first)?.let { match ->
            val heading = ctx.dayHeading ?: return emptyList()
            val remainder = lines.getOrNull(1)?.removePrefix("## ")?.takeIf { lines.size == 2 }
            return listOf(heading(LocalDate.parse(match.groupValues[1]), remainder))
        }
        if (fenceOpen.matches(first) && lines.size >= 2 && lines.last() == "```") {
            val code = lines.subList(1, lines.size - 1).joinToString("\n")
            return listOf(block("code") { put("rich_text", NotionText.plainRich(code)); put("language", notionLanguage(first.removePrefix("```"))) })
        }
        summary.matchEntire(first)?.let { match ->
            if (lines.last() != "</details>" || first.contains("⧉ Notion")) return emptyList()
            val inner = lines.subList(1, lines.size - 1).joinToString("\n")
            val children = segments(inner).flatMap { blocks(it, ctx) }
            return listOf(block("toggle") { put("rich_text", NotionText.toRich(match.groupValues[1], ctx.notionId)); if (children.isNotEmpty()) put("children", JsonArray(children)) })
        }
        if (tableRow.matches(first) || localLine.matches(first) || first.contains("[⧉ Notion")) return emptyList()
        pageLine.matchEntire(first)?.let { match ->
            val notion = ctx.notionId(match.groupValues[2]) ?: return emptyList()
            return listOf(block("link_to_page") { put("type", "page_id"); put("page_id", NotionIds.dashed(notion)) })
        }
        var head = 1
        while (head < lines.size && lines[head - 1].endsWith("  ") && !lines[head].startsWith("  ")) head++
        val text = lines.subList(0, head).joinToString("\n")
        val childMd = lines.drop(head).joinToString("\n") { it.removePrefix("  ").removePrefix("\t") }
        val children = if (head < lines.size) segments(childMd).flatMap { blocks(it, ctx) } else emptyList()
        val (type, content, extra) = classify(text)
        if (type == "divider") return listOf(block("divider") {}) + children
        val main = block(type) {
            put("rich_text", NotionText.toRich(content, ctx.notionId))
            extra()
            if (children.isNotEmpty() && type in childCapable) put("children", JsonArray(children))
        }
        return if (type in childCapable) listOf(main) else listOf(main) + children
    }

    /** A PATCH body that turns block [oldType] into [md] in place, or null when it must be replaced (type or children change). */
    fun update(oldType: String, oldMd: String, md: String, ctx: NotionContext): JsonObject? {
        if (oldType !in textTypes || oldType == "toggle" || hasChildLines(oldMd) || hasChildLines(md)) return null
        val built = blocks(md, ctx).singleOrNull() ?: return null
        if (built.str("type") != oldType || built.obj(oldType)?.containsKey("children") == true) return null
        return buildJsonObject { put(oldType, built.obj(oldType)!!) }
    }

    private fun hasChildLines(md: String): Boolean {
        val lines = md.split("\n")
        return lines.indices.drop(1).any { lines[it].startsWith("  ") && !lines[it - 1].endsWith("  ") }
    }

    private fun classify(text: String): Triple<String, String, kotlinx.serialization.json.JsonObjectBuilder.() -> Unit> {
        fun t(type: String, content: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = Triple(type, content, extra)
        return when {
            text == "---" -> t("divider", "")
            text.startsWith("### ") -> t("heading_3", text.removePrefix("### "))
            text.startsWith("## ") -> t("heading_2", text.removePrefix("## "))
            text.startsWith("# ") -> t("heading_1", text.removePrefix("# "))
            text.startsWith("> [!callout] ") -> t("callout", text.removePrefix("> [!callout] "))
            text.startsWith("> ") -> {
                val rest = text.removePrefix("> ")
                val (icon, after) = NotePageTree.iconAndTitle(rest)
                if (icon != null && rest.startsWith("$icon ")) t("callout", after.removePrefix(" ")) {
                    put("icon", buildJsonObject { put("type", "emoji"); put("emoji", icon) })
                } else t("quote", rest)
            }
            Regex("^(- )?\\[[xX]] ").containsMatchIn(text) -> t("to_do", text.replaceFirst(Regex("^(- )?\\[[xX]] "), "")) { put("checked", true) }
            Regex("^(- )?\\[ ?] ").containsMatchIn(text) -> t("to_do", text.replaceFirst(Regex("^(- )?\\[ ?] "), "")) { put("checked", false) }
            text.startsWith("- ") || text.startsWith("* ") -> t("bulleted_list_item", text.substring(2))
            numbered.containsMatchIn(text) -> t("numbered_list_item", text.replaceFirst(numbered, ""))
            else -> t("paragraph", text)
        }
    }

    private fun block(type: String, data: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("object", "block")
        put("type", type)
        put(type, buildJsonObject(data))
    }
}
