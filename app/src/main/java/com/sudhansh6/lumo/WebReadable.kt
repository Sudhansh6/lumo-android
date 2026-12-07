package com.sudhansh6.lumo

import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Generic readable-content extraction for any web page (no per-site code). The WebView returns the rendered HTML
 * (after the site's own scripts ran); this pure Kotlin code finds the main content with a Readability-style score
 * (text length, commas, link density, class/id hints), then emits the title, a publish date, sections split at
 * headings (paragraphs, lists and table rows as text lines) and the content's links. JVM-tested on fixture HTML.
 */
internal object WebReadable {
    data class Section(val heading: String, val text: String, val ts: Long?)
    data class Link(val text: String, val url: String)
    data class Page(val title: String, val published: Long?, val text: String, val sections: List<Section>, val links: List<Link>)

    private const val MAX_SECTIONS = 40
    private const val MAX_LINKS = 40
    private const val MAX_TEXT = 20_000
    const val ITEM_TEXT = 2_000
    private val skipTags = setOf(
        "script", "style", "noscript", "template", "svg", "iframe", "nav", "aside",
        "button", "select", "input", "textarea", "canvas", "object", "embed", "dialog", "head", "img", "picture", "video", "audio",
    )
    private val skipRoles = setOf("navigation", "banner", "contentinfo", "complementary", "dialog", "search", "menu", "menubar", "alert")
    private val unlikely = Regex("comment|sidebar|footer|masthead|\\bnav|menu|cookie|consent|banner|advert|\\bads?\\b|sponsor|promo|share|social|related|subscribe|newsletter|popup|modal|breadcrumb|pagination|skip-link", RegexOption.IGNORE_CASE)
    private val likely = Regex("article|content|main|post|entry|story|body|text|blog|prose|markdown", RegexOption.IGNORE_CASE)
    private val blockTags = setOf(
        "address", "article", "blockquote", "dd", "details", "div", "dl", "dt", "fieldset", "figcaption", "figure", "h1", "h2", "h3",
        "h4", "h5", "h6", "hr", "li", "main", "ol", "p", "pre", "section", "summary", "table", "tbody", "thead", "tfoot", "tr", "td", "th", "ul",
        "header", "footer", "nav", "aside", "form", "body",
    )
    private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val paragraphTags = setOf("p", "pre", "blockquote", "dd", "dt", "figcaption", "summary", "address")
    private val dateMetas = listOf(
        "article:published_time", "og:published_time", "datepublished", "date", "pubdate", "publishdate", "publish-date",
        "dc.date", "dc.date.issued", "dcterms.date", "dcterms.created", "article:modified_time", "og:updated_time", "last-modified",
    )
    private val ldDate = Regex("\"(?:datePublished|dateCreated|dateModified)\"\\s*:\\s*\"([^\"]{8,40})\"")

    fun extract(html: String, pageUrl: String, fallbackTitle: String = ""): Page {
        val root = HtmlTree.parse(html)
        val metas = HashMap<String, String>()
        var docTitle = ""
        var ldJson = ""
        root.walk { node ->
            when (node.tag) {
                "meta" -> {
                    val key = (node.attrs["property"] ?: node.attrs["name"] ?: node.attrs["itemprop"] ?: node.attrs["http-equiv"])?.lowercase()
                    val content = node.attrs["content"]
                    if (key != null && content != null && key !in metas) metas[key] = content.trim()
                }
                "title" -> if (docTitle.isEmpty()) docTitle = node.text()
                "script" -> if (node.attrs["type"]?.contains("ld+json", true) == true) ldJson += node.text()
            }
            true
        }
        val body = root.find { it.tag == "body" } ?: root
        val content = mainContent(body)
        val blocks = mutableListOf<Block>()
        content.forEach { render(it, blocks) }

        val h1 = blocks.filterIsInstance<Block.Heading>().firstOrNull { it.level == 1 }?.text
        val title = listOf(metas["og:title"], h1, docTitle, fallbackTitle, host(pageUrl))
            .firstOrNull { !it.isNullOrBlank() }?.clean()?.take(180) ?: "Untitled"
        val published = dateMetas.firstNotNullOfOrNull { metas[it]?.let(::parseDate) }
            ?: ldDate.find(ldJson)?.groupValues?.get(1)?.let(::parseDate)
            ?: blocks.firstNotNullOfOrNull { (it as? Block.Time)?.ts }
            ?: content.firstNotNullOfOrNull { root -> root.find { it.tag == "time" && it.attrs["datetime"] != null }?.attrs?.get("datetime")?.let(::parseDate) }

        val sections = mutableListOf<Section>()
        var heading = title
        var lines = mutableListOf<String>()
        var ts: Long? = null
        fun flush() {
            val text = lines.joinToString("\n").trim()
            if (text.isNotEmpty() && sections.size < MAX_SECTIONS) sections += Section(heading, text.take(4_000), ts)
            lines = mutableListOf(); ts = null
        }
        blocks.forEach { block ->
            when (block) {
                is Block.Heading -> if (block.level == 1 && block.text == h1 && sections.isEmpty() && lines.isEmpty()) Unit else { flush(); heading = block.text }
                is Block.Line -> lines += block.text
                is Block.Time -> if (ts == null) ts = block.ts
            }
        }
        flush()
        val text = sections.joinToString("\n\n") { it.text }.take(MAX_TEXT)
        return Page(title, published, text, sections, links(content, pageUrl))
    }

    /**
     * One item for the page, one per later section, one per content link. Item ts is left 0: WebDiff stamps when
     * Lumo first saw each version. The page's own date, if any, is kept in the text ("2026-11-12 · …").
     */
    fun items(sourceId: String, page: Page, pageUrl: String): List<WebContextItem> = buildList {
        fun dated(ts: Long?, text: String) = if (ts == null) text else "${java.time.Instant.ofEpochMilli(ts).toString().take(10)} · $text"
        add(WebContextItem(sourceId, "page", page.title, dated(page.published, page.text.ifBlank { page.title }).take(ITEM_TEXT), 0L, 0, pageUrl))
        val seen = HashMap<String, Int>()
        page.sections.drop(1).forEach { section ->
            val n = seen.merge(section.heading.lowercase(), 1, Int::plus)!!
            val key = section.heading.lowercase() + if (n > 1) "#$n" else ""
            add(WebContextItem(sourceId, "s:" + WebHash.short(key), "${page.title} · ${section.heading}".take(180), dated(section.ts, section.text).take(ITEM_TEXT), 0L, 0, pageUrl))
        }
        page.links.forEach { link -> add(WebContextItem(sourceId, "l:" + WebHash.short(link.url), link.text.take(180), link.text.take(800), 0L, 0, link.url)) }
    }

    private sealed class Block {
        data class Heading(val level: Int, val text: String) : Block()
        data class Line(val text: String) : Block()
        data class Time(val ts: Long) : Block()
    }

    private fun skip(node: HtmlNode): Boolean {
        if (node.tag in skipTags) return true
        // Site chrome, but an article's own header (title, byline, date) and footer are content.
        if (node.tag == "header" || node.tag == "footer") {
            var up = node.parent
            while (up != null && up.tag != "article" && up.tag != "main") up = up.parent
            if (up == null) return true
        }
        val a = node.attrs
        if ("hidden" in a || a["aria-hidden"] == "true" || a["role"]?.lowercase()?.let { it in skipRoles } == true) return true
        if (a["style"]?.replace(" ", "")?.contains("display:none", true) == true) return true
        val hint = "${a["class"].orEmpty()} ${a["id"].orEmpty()}"
        return node.tag != "body" && node.tag != "main" && node.tag != "article" && unlikely.containsMatchIn(hint) && !likely.containsMatchIn(hint)
    }

    /** The highest-scoring container plus strong siblings (Readability's candidate selection, simplified). */
    private fun mainContent(body: HtmlNode): List<HtmlNode> {
        val scores = HashMap<HtmlNode, Double>()
        fun score(node: HtmlNode) {
            if (skip(node)) return
            val paragraphLike = node.tag in paragraphTags || node.tag == "li" || node.tag == "td" ||
                (node.tag == "div" && node.children.none { it is HtmlNode && it.tag in blockTags })
            if (paragraphLike) {
                val text = visibleText(node)
                if (text.length >= 25) {
                    val points = 1.0 + text.count { it == ',' } + minOf(text.length / 100, 3)
                    node.parent?.let { scores[it] = (scores[it] ?: weight(it)) + points }
                    node.parent?.parent?.let { scores[it] = (scores[it] ?: weight(it)) + points / 2 }
                }
            }
            node.children.forEach { if (it is HtmlNode) score(it) }
        }
        score(body)
        val ranked = scores.mapValues { (node, s) -> s * (1 - linkDensity(node)) }
        val top = ranked.maxByOrNull { it.value }?.key
            ?: return listOf(body.find { it.tag == "main" || it.tag == "article" || it.attrs["role"] == "main" } ?: body)
        val topScore = ranked.getValue(top)
        val parent = top.parent ?: return listOf(top)
        val threshold = maxOf(10.0, topScore * 0.2)
        return parent.children.filterIsInstance<HtmlNode>().filter { sibling ->
            sibling === top || (ranked[sibling] ?: 0.0) >= threshold ||
                (sibling.tag == "header" && (parent.tag == "article" || parent.tag == "main")) ||
                (sibling.tag == "p" && visibleText(sibling).length > 80 && linkDensity(sibling) < 0.25)
        }
    }

    private fun weight(node: HtmlNode): Double {
        val hint = "${node.attrs["class"].orEmpty()} ${node.attrs["id"].orEmpty()}"
        var w = when (node.tag) { "article", "main" -> 10.0; "div", "section" -> 5.0; "pre", "td", "blockquote" -> 3.0; "ol", "ul", "dl", "form" -> -3.0; else -> 0.0 }
        if (likely.containsMatchIn(hint)) w += 25
        if (unlikely.containsMatchIn(hint)) w -= 25
        return w
    }

    private fun linkDensity(node: HtmlNode): Double {
        val total = visibleText(node).length
        if (total == 0) return 1.0
        var linked = 0
        node.walk { if (it.tag == "a") { linked += visibleText(it).length; false } else !skip(it) }
        return linked.toDouble() / total
    }

    private fun render(node: HtmlNode, out: MutableList<Block>) {
        if (skip(node)) return
        when {
            node.tag in headings -> visibleText(node).takeIf(String::isNotBlank)?.let { out += Block.Heading(node.tag[1].digitToInt(), it.take(180)) }
            node.tag == "table" -> node.walk { row ->
                if (row.tag == "tr") {
                    val cells = row.children.filterIsInstance<HtmlNode>().filter { it.tag == "td" || it.tag == "th" }.map { visibleText(it) }
                    if (cells.any(String::isNotBlank)) out += Block.Line(cells.joinToString(" | "))
                    false
                } else !skip(row)
            }
            node.tag == "li" -> {
                val own = visibleText(node, exclude = setOf("ul", "ol"))
                if (own.isNotBlank()) out += Block.Line("• $own")
                node.children.forEach { child -> if (child is HtmlNode && (child.tag == "ul" || child.tag == "ol")) render(child, out) }
            }
            node.tag == "time" -> {
                node.attrs["datetime"]?.let(::parseDate)?.let { out += Block.Time(it) }
                visibleText(node).takeIf(String::isNotBlank)?.let { out += Block.Line(it) }
            }
            node.tag in paragraphTags || node.children.none { it is HtmlNode && it.tag in blockTags } -> {
                node.walk { if (it.tag == "time") { it.attrs["datetime"]?.let(::parseDate)?.let { ts -> out += Block.Time(ts) }; false } else true }
                val text = visibleText(node)
                if (text.isNotBlank()) out += Block.Line(text)
            }
            else -> {
                val inline = StringBuilder()
                fun flushInline() { inline.toString().clean().takeIf(String::isNotBlank)?.let { out += Block.Line(it) }; inline.clear() }
                node.children.forEach { child ->
                    when {
                        child is String -> inline.append(child)
                        child is HtmlNode && child.tag !in blockTags && !skip(child) -> inline.append(' ').append(visibleText(child)).append(' ')
                        child is HtmlNode -> { flushInline(); render(child, out) }
                    }
                }
                flushInline()
            }
        }
    }

    private fun links(content: List<HtmlNode>, pageUrl: String): List<Link> {
        val base = runCatching { URI(pageUrl) }.getOrNull()
        val page = WebUrls.normalize(pageUrl)
        val out = LinkedHashMap<String, Link>()
        content.forEach { root ->
            root.walk { node ->
                if (skip(node)) return@walk false
                if (node.tag == "a") {
                    val href = node.attrs["href"]?.trim().orEmpty()
                    val text = visibleText(node).take(180)
                    val url = runCatching { base?.resolve(href.replace(" ", "%20"))?.toString() }.getOrNull()?.let(WebUrls::normalize)
                    if (url != null && url != page && text.length >= 2 && out.size < MAX_LINKS) out.putIfAbsent(url, Link(text, url))
                    false
                } else true
            }
        }
        return out.values.toList()
    }

    private fun visibleText(node: HtmlNode, exclude: Set<String> = emptySet()): String {
        val sb = StringBuilder()
        fun collect(n: HtmlNode) {
            n.children.forEach { child ->
                when (child) {
                    is String -> sb.append(child)
                    is HtmlNode -> when {
                        child.tag == "br" -> sb.append('\n')
                        child.tag in exclude || skip(child) -> Unit
                        else -> { if (child.tag in blockTags) sb.append(' '); collect(child); if (child.tag in blockTags) sb.append(' ') }
                    }
                }
            }
        }
        collect(node)
        return sb.toString().clean()
    }

    private fun String.clean() = replace(Regex("[ \\t\\u00A0\\r\\n]+"), " ").trim()

    private fun host(url: String) = runCatching { URI(url).host }.getOrNull().orEmpty()

    fun parseDate(value: String): Long? {
        val v = value.trim()
        return runCatching { Instant.parse(v).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(v).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(v.replace(Regex("([+-]\\d{2})(\\d{2})$"), "$1:$2")).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(v.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }
}

/** A small tolerant HTML tree (void elements, raw-text elements, implied end tags, entities). Not a validator. */
internal class HtmlNode(val tag: String, val attrs: Map<String, String>, val parent: HtmlNode?) {
    val children = mutableListOf<Any>() // HtmlNode or String

    /** Depth-first; [visit] returns false to skip a node's children. */
    fun walk(visit: (HtmlNode) -> Boolean) {
        val stack = ArrayDeque<HtmlNode>()
        stack.addLast(this)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            if (!visit(node)) continue
            for (i in node.children.indices.reversed()) (node.children[i] as? HtmlNode)?.let(stack::addLast)
        }
    }

    fun find(predicate: (HtmlNode) -> Boolean): HtmlNode? {
        var found: HtmlNode? = null
        walk { if (found == null && predicate(it)) { found = it; false } else found == null }
        return found
    }

    fun text(): String = buildString { walk { node -> node.children.forEach { if (it is String) append(it) }; true } }.trim()
}

internal object HtmlTree {
    private val voidTags = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr", "param")
    private val rawTags = setOf("script", "style", "title", "textarea", "noscript")
    private val closesParagraph = setOf(
        "p", "div", "ul", "ol", "dl", "table", "h1", "h2", "h3", "h4", "h5", "h6", "pre", "blockquote", "section", "article",
        "aside", "header", "footer", "nav", "main", "figure", "form", "hr", "address", "details",
    )
    private val attr = Regex("([^\\s=/>\"']+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?")
    private const val MAX_DEPTH = 256

    fun parse(html: String): HtmlNode {
        val root = HtmlNode("#root", emptyMap(), null)
        var current = root
        var depth = 0
        var i = 0
        val n = html.length
        fun up(to: HtmlNode) { var d = 0; var c: HtmlNode? = current; while (c != null && c !== to) { c = c.parent; d++ }; current = to; depth -= d }
        while (i < n) {
            val lt = html.indexOf('<', i)
            if (lt < 0) { current.children += decode(html.substring(i)); break }
            if (lt > i) current.children += decode(html.substring(i, lt))
            when {
                html.startsWith("<!--", lt) -> i = html.indexOf("-->", lt + 4).let { if (it < 0) n else it + 3 }
                html.startsWith("</", lt) -> {
                    val end = html.indexOf('>', lt).let { if (it < 0) n else it }
                    val name = html.substring(lt + 2, end).trim().lowercase().takeWhile { it.isLetterOrDigit() || it == '-' }
                    var match: HtmlNode? = current
                    while (match != null && match.tag != name) match = match.parent
                    match?.parent?.let(::up)
                    i = end + 1
                }
                html.startsWith("<!", lt) || html.startsWith("<?", lt) -> i = html.indexOf('>', lt).let { if (it < 0) n else it + 1 }
                else -> {
                    val nameEnd = (lt + 1 until n).firstOrNull { !(html[it].isLetterOrDigit() || html[it] == '-' || html[it] == ':') } ?: n
                    val name = html.substring(lt + 1, nameEnd).lowercase()
                    if (name.isEmpty()) { current.children += "<"; i = lt + 1; continue }
                    val gt = tagEnd(html, nameEnd)
                    val inner = html.substring(nameEnd, gt)
                    val selfClosing = inner.trimEnd().endsWith("/")
                    val attrs = HashMap<String, String>()
                    attr.findAll(inner.trimEnd('/')).forEach { m ->
                        val key = m.groupValues[1].lowercase()
                        if (key !in attrs) attrs[key] = decode(m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: "")
                    }
                    // Implied end tags.
                    if (name in closesParagraph && current.tag == "p") current.parent?.let(::up)
                    if (name == "li" && current.tag == "li") current.parent?.let(::up)
                    if ((name == "td" || name == "th" || name == "tr") && (current.tag == "td" || current.tag == "th")) current.parent?.let(::up)
                    if (name == "tr" && current.tag == "tr") current.parent?.let(::up)
                    if ((name == "dt" || name == "dd") && (current.tag == "dt" || current.tag == "dd")) current.parent?.let(::up)
                    if (name == "option" && current.tag == "option") current.parent?.let(::up)
                    val node = HtmlNode(name, attrs, current)
                    current.children += node
                    i = minOf(gt + 1, n)
                    if (name in rawTags && !selfClosing) {
                        val close = html.indexOf("</$name", i, ignoreCase = true).let { if (it < 0) n else it }
                        val text = html.substring(i, close)
                        node.children += if (name == "script" || name == "style") text else decode(text)
                        i = html.indexOf('>', close).let { if (it < 0) n else it + 1 }
                    } else if (name !in voidTags && !selfClosing && depth < MAX_DEPTH) {
                        current = node
                        depth++
                    }
                }
            }
        }
        return root
    }

    private fun tagEnd(html: String, from: Int): Int {
        var quote = '\u0000'
        for (j in from until html.length) {
            val c = html[j]
            if (quote != '\u0000') { if (c == quote) quote = '\u0000' }
            else if (c == '"' || c == '\'') quote = c
            else if (c == '>') return j
        }
        return html.length
    }

    private val entity = Regex("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});")
    private val named = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "mdash" to "—", "ndash" to "–",
        "hellip" to "…", "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“", "copy" to "©", "reg" to "®", "trade" to "™",
        "middot" to "·", "bull" to "•", "laquo" to "«", "raquo" to "»", "euro" to "€", "pound" to "£", "times" to "×",
    )

    fun decode(text: String): String = if ('&' !in text) text else entity.replace(text) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") -> e.substring(2).toIntOrNull(16)?.let(::codePoint)
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let(::codePoint)
            else -> named[e]
        } ?: m.value
    }

    private fun codePoint(cp: Int): String? = if (cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF) String(Character.toChars(cp)) else null
}
