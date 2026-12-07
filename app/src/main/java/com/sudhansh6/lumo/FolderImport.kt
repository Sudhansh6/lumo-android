package com.sudhansh6.lumo

/**
 * Generic folder-tree import: Markdown / CSV / text files plus media, from any zip or shared files, into
 * hierarchical NoteStore pages and Spaces. Works for any tool's export (Notion's "Markdown & CSV" export,
 * an Obsidian vault, a plain folder): nothing here is specific to one app. Pure and JVM-testable.
 *
 * Rules: a trailing " <32 hex>" on a file or folder name is treated as a stable id and removed from the title.
 * "X.md" and folder "X/" are one page (the folder holds its children). "X.csv" is a table page whose rows link
 * to same-named child pages in "X/". Top-level pages with children become Spaces; top-level leaves are grouped
 * under one Space named [ImportInput.looseSpaceTitle].
 */
internal data class ImportFile(val path: String, val text: String?)

internal data class ImportInput(
    val files: List<ImportFile>,
    val looseSpaceTitle: String,
    /** Copies a media file into notes media; returns its notes-relative path ("media/…"), or null. */
    val storeMedia: (path: String) -> String?,
)

internal object FolderImport {
    private val idSuffix = Regex("^(.*?)\\s+([0-9a-fA-F]{32})$")
    private val link = Regex("(!?)\\[([^\\]]*)]\\(([^)]+?)\\)")
    private val external = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val textExtensions = setOf("md", "markdown", "txt", "csv")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "gif", "webp", "heic", "bmp", "svg")

    fun isText(path: String) = extension(path) in textExtensions

    fun looseSpaceId(title: String) = "p-" + NotePageFormat.sha32("loose:" + title.lowercase())

    /** "Trip plan 0123…ef" -> ("Trip plan", "0123…ef"). */
    fun splitId(name: String): Pair<String, String?> =
        idSuffix.find(name)?.let { it.groupValues[1].trim() to it.groupValues[2].lowercase() } ?: (name.trim() to null)

    private class Node(val key: String) {
        var markdown: String? = null
        var csv: String? = null
        var csvIsAll = false
        val media = mutableListOf<String>()
        val children = mutableListOf<Node>()
        var parent: Node? = null
        lateinit var id: String
        lateinit var title: String
    }

    fun pages(input: ImportInput, now: Long = System.currentTimeMillis()): List<NotePage> {
        val files = stripWrappers(input.files.mapNotNull { file -> normalize(file.path).takeIf(::wanted)?.let { file.copy(path = it) } })
        val nodes = linkedMapOf<String, Node>()
        fun node(key: String): Node = nodes.getOrPut(key) { Node(key) }
        val mediaPaths = mutableSetOf<String>()
        files.forEach { file ->
            val ext = extension(file.path)
            val stem = file.path.substringBeforeLast('.')
            when {
                ext == "csv" -> {
                    val all = stem.endsWith("_all")
                    val target = node(stem.removeSuffix("_all"))
                    if (target.csv == null || (all && !target.csvIsAll)) { target.csv = file.text.orEmpty(); target.csvIsAll = all }
                }
                ext in textExtensions -> node(stem).let { it.markdown = (it.markdown?.let { m -> m + "\n\n" }).orEmpty() + file.text.orEmpty() }
                else -> mediaPaths += file.path
            }
        }
        // Folders holding imported content are pages too.
        (files.map { it.path }).forEach { path ->
            var dir = parentOf(path)
            while (dir.isNotEmpty()) { node(dir); dir = parentOf(dir) }
        }
        nodes.values.forEach { n ->
            var dir = parentOf(n.key)
            while (dir.isNotEmpty() && nodes[dir] == null) dir = parentOf(dir)
            n.parent = nodes[dir]
            n.parent?.children?.add(n)
            val (title, hex) = splitId(n.key.substringAfterLast('/'))
            n.title = title.ifBlank { "Untitled" }
            n.id = "p-" + (hex ?: NotePageFormat.sha32(n.key.split('/').joinToString("/") { splitId(it).first.lowercase() }))
        }
        // Top-level leaves share one loose Space.
        val loose = Node("\u0000loose").apply { id = looseSpaceId(input.looseSpaceTitle); title = input.looseSpaceTitle }
        nodes.values.filter { it.parent == null && it.children.isEmpty() }.forEach { it.parent = loose; loose.children += it }
        val byPath = mutableMapOf<String, Node>()
        nodes.values.forEach { n -> byPath[n.key] = n }
        // Media not referenced by any link is listed on its folder's page.
        val referenced = mutableSetOf<String>()
        val stored = mutableMapOf<String, String?>()
        fun media(path: String) = stored.getOrPut(path) { input.storeMedia(path) }

        val bodies = mutableMapOf<Node, String>()
        val linkOrder = mutableMapOf<Node, MutableList<String>>()
        nodes.values.forEach { n ->
            val order = mutableListOf<String>()
            val parts = mutableListOf<String>()
            n.markdown?.let { md ->
                val (h1, rest) = leadingTitle(md, n.title)
                if (h1 != null) n.title = h1
                parts += convert(rest, parentOf(n.key), { target ->
                    val resolved = resolve(parentOf(n.key), target)
                    val page = byPath[resolved.substringBeforeLast('.').removeSuffix("_all")]?.takeIf { isText(resolved) }
                    when {
                        page != null -> { order += page.id; Resolved.Page(page.id) }
                        resolved in mediaPaths -> { referenced += resolved; media(resolved)?.let(Resolved::Media) }
                        else -> null
                    }
                })
            }
            n.csv?.let { text ->
                val rows = csv(text)
                rows.drop(1).forEach { row -> n.children.firstOrNull { it.title == row.firstOrNull()?.trim() }?.let { order += it.id } }
                parts += table(rows) { name -> n.children.firstOrNull { it.title == name }?.id }
            }
            linkOrder[n] = order
            bodies[n] = parts.joinToString("\n").trim('\n')
        }
        mediaPaths.filterNot(referenced::contains).forEach { path ->
            var dir = parentOf(path)
            while (dir.isNotEmpty() && nodes[dir] == null) dir = parentOf(dir)
            val owner = nodes[dir] ?: loose
            val storedPath = media(path) ?: return@forEach
            val name = path.substringAfterLast('/')
            val line = if (extension(path) in imageExtensions) "![${name}]($storedPath)" else "[$name]($storedPath)"
            bodies[owner] = listOf(bodies[owner].orEmpty(), line).filter(String::isNotEmpty).joinToString("\n")
        }

        val all = nodes.values + listOfNotNull(loose.takeIf { it.children.isNotEmpty() || !bodies[it].isNullOrEmpty() })
        fun spaceOf(n: Node): Node { var cur = n; var hops = 0; while (cur.parent != null && hops++ < 64) cur = cur.parent!!; return cur }
        return all.map { n ->
            val siblings = n.parent?.children ?: all.filter { it.parent == null }
            val linked = n.parent?.let { linkOrder[it] }.orEmpty()
            val position = linked.indexOf(n.id).takeIf { it >= 0 }
                ?: (linked.size + siblings.sortedBy { it.title.lowercase() }.indexOf(n))
            NotePage(
                id = n.id, title = n.title, parent = n.parent?.id, order = position, space = spaceOf(n).id,
                body = bodies[n].orEmpty().let { if (it.isEmpty()) "" else it + "\n" }, updatedAt = now,
                source = "import", privacy = NotePageFormat.PRIVACY_LOCAL,
            )
        }
    }

    private sealed class Resolved {
        data class Page(val id: String) : Resolved()
        data class Media(val path: String) : Resolved()
    }

    /** Uses a first "# Title" as the page title when it matches the file name (exports repeat it, sometimes untruncated). */
    private fun leadingTitle(md: String, fileTitle: String): Pair<String?, String> {
        val lines = md.replace("\r\n", "\n").split('\n')
        val first = lines.indexOfFirst(String::isNotBlank)
        if (first < 0 || !lines[first].startsWith("# ")) return null to md
        val h1 = lines[first].removePrefix("# ").trim()
        val prefix = fileTitle.take(12).lowercase()
        if (!h1.lowercase().startsWith(prefix)) return null to md
        return h1 to (lines.take(first) + lines.drop(first + 1)).joinToString("\n")
    }

    private fun convert(md: String, dir: String, resolver: (String) -> Resolved?): String {
        val lines = md.replace("\r\n", "\n").split('\n')
        val out = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            if (lines[i].trim() == "<aside>") {
                // HTML <aside> blocks (callouts) become one "> [!callout]" line.
                val parts = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size && lines[j].trim() != "</aside>") { lines[j].trim().takeIf(String::isNotEmpty)?.let(parts::add); j++ }
                out += "> [!callout] " + links(parts.joinToString(" "), resolver)
                i = j + 1
            } else { out += links(lines[i], resolver); i++ }
        }
        return out.joinToString("\n")
    }

    private fun links(line: String, resolver: (String) -> Resolved?): String = link.replace(line) { match ->
        val (bang, text, rawTarget) = match.destructured
        val target = rawTarget.trim().removeSurrounding("<", ">")
        if (external.containsMatchIn(target) || target.startsWith("#")) return@replace match.value
        when (val resolved = resolver(percentDecode(target.substringBefore('#')))) {
            is Resolved.Page -> "[$text](${PageMarkdown.pageLink(resolved.id)})"
            is Resolved.Media -> "$bang[$text](${resolved.path})"
            null -> text // not in this import: keep the words, drop the dead link
        }
    }

    /** RFC 4180 CSV. */
    fun csv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = if (text.startsWith("\uFEFF")) 1 else 0
        fun endRow() { row += cell.toString(); cell.clear(); if (row.any(String::isNotEmpty)) rows += row; row = mutableListOf() }
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                c == '"' -> quoted = !quoted
                !quoted && c == ',' -> { row += cell.toString(); cell.clear() }
                !quoted && (c == '\n' || c == '\r') -> { if (c == '\r' && text.getOrNull(i + 1) == '\n') i++; endRow() }
                else -> cell.append(c)
            }
            i++
        }
        endRow()
        return rows
    }

    private fun table(rows: List<List<String>>, rowPage: (String) -> String?): String {
        if (rows.isEmpty()) return ""
        val width = rows.maxOf { it.size }
        return buildString {
            rows.forEachIndexed { index, raw ->
                val cells = (raw + List(width - raw.size) { "" }).mapIndexed { column, value ->
                    val text = value.replace('\n', ' ').replace("|", "\\|").trim()
                    val id = if (index > 0 && column == 0) rowPage(value.trim()) else null
                    if (id != null) "[$text](${PageMarkdown.pageLink(id)})" else text
                }
                append("| ").append(cells.joinToString(" | ")).append(" |\n")
                if (index == 0) append("|").append(List(width) { " --- " }.joinToString("|")).append("|\n")
            }
        }.trimEnd('\n')
    }

    /** Drops one wrapper folder at a time while it is the only root entry and is not itself a page. */
    private fun stripWrappers(files: List<ImportFile>): List<ImportFile> {
        var current = files
        repeat(4) {
            val roots = current.map { it.path.substringBefore('/') }.toSet()
            roots.singleOrNull() ?: return current
            if (current.any { !it.path.contains('/') }) return current
            current = current.map { it.copy(path = it.path.substringAfter('/')) }
        }
        return current
    }

    private fun wanted(path: String): Boolean {
        val parts = path.split('/')
        return path.isNotEmpty() && parts.none { it.startsWith(".") || it == "__MACOSX" } && !path.endsWith("/")
    }

    private fun extension(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    private fun parentOf(path: String) = path.substringBeforeLast('/', "")

    fun normalize(path: String) = resolve("", path.replace('\\', '/'))

    private fun resolve(dir: String, relative: String): String {
        val parts = ArrayDeque<String>()
        (if (relative.startsWith("/")) relative else "$dir/$relative").split('/').forEach { part ->
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(part)
            }
        }
        return parts.joinToString("/")
    }

    private fun percentDecode(value: String): String {
        if (!value.contains('%')) return value
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val hex = if (value[i] == '%' && i + 2 < value.length) value.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) { bytes.write(hex); i += 3 } else { bytes.write(value[i].toString().toByteArray()); i++ }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }
}
