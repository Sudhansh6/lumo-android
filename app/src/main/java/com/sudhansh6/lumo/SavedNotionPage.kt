package com.sudhansh6.lumo

import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A single, read-only snapshot; never a Journal or NoteStore page. */
internal class WorkPage(val id: String, val body: String, val title: String? = null)

internal sealed interface WorkState {
    data object Disconnected : WorkState
    data object Locked : WorkState
    data object Disabled : WorkState
    data object NotLoaded : WorkState
    data object NeedsTitle : WorkState
    data object NotFound : WorkState
    data object Mismatch : WorkState
    data object AccessLost : WorkState
    data object Failed : WorkState
    class Ambiguous(val ids: List<String>) : WorkState
    class Saved(val page: WorkPage, val offline: Boolean = false) : WorkState
}

internal object SavedNotionPage {
    const val MAX_BYTES = 512 * 1024

    /** AtomicFile may fail to commit without throwing. A receipt describes the reloaded copy, not the input. */
    inline fun commit(page: WorkPage, save: (WorkPage) -> Unit, reload: () -> WorkPage?): WorkState {
        save(page)
        val stored = reload() ?: return WorkState.Failed
        return if (stored.id == page.id && stored.body == page.body && stored.title == page.title) WorkState.Saved(stored) else WorkState.Failed
    }
    private val separators = Regex("[\\p{Z}\\s\\p{Pd}]+")
    // Trim whitespace, not punctuation. A trailing dash isn't part of the requested title.
    private fun normalize(s: String) = separators.replace(s.trim().lowercase(Locale.ROOT), " ")
    fun cleanTitle(s: String?) = s?.trim()?.takeIf { title ->
        title.isNotEmpty() && title.length <= 200 && title.none(Char::isISOControl)
    }
    fun matches(s: String, expected: String) = normalize(s) == normalize(expected)
    private const val UUID_PATTERN = "(?:[0-9a-fA-F]{32}|[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12})"
    private val uuid = Regex(UUID_PATTERN)
    fun id(s: String?): String? = s?.takeIf(uuid::matches)?.replace("-", "")?.lowercase(Locale.ROOT)
    private val fileTitle = Regex("^(.+?)(?: ($UUID_PATTERN))?\\.md$", RegexOption.IGNORE_CASE)

    /** Check metadata before opening the user's one chosen stream; the first heading must agree too. */
    fun importFile(name: String, documentKey: String, pinned: String?, expected: String? = null, open: () -> InputStream): WorkState {
        val match = fileTitle.matchEntire(name) ?: return WorkState.Mismatch
        val title = cleanTitle(match.groupValues[1]) ?: return WorkState.Mismatch
        if (expected != null && !matches(title, expected)) return WorkState.Mismatch
        val key = "file:" + (id(match.groupValues[2]) ?: documentKey)
        if (pinned != null && pinned != key) return WorkState.Mismatch
        val bytes = open().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                require(n > 0 && out.size() + n <= MAX_BYTES)
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            .removePrefix("\uFEFF").replace("\r\n", "\n").trimStart('\n')
        val heading = text.substringBefore('\n')
        if ('\u0000' in text || !heading.startsWith("# ") || !matches(heading.drop(2), title)) return WorkState.Mismatch
        return WorkState.Saved(WorkPage(key, text.substringAfter('\n', "").trim(), title))
    }
}

/** Only a filtered title search, page metadata, and that page's own text blocks. No generic sync, linked
 * pages, child pages, synced blocks, media downloads or writes. Search never asks for an unfiltered list. */
internal class SavedNotionPull(private val client: NotionClient) {
    private fun pageTitle(page: JsonObject) =
        SavedNotionPage.cleanTitle(NotionSyncEngine.title(page)).takeIf {
            page.str("object") == "page" && !page.bool("archived") && !page.bool("in_trash")
        }

    fun load(previous: WorkPage?, selected: String? = null, requestedTitle: String? = null): WorkState = try {
        pull(previous, selected, requestedTitle)
    } catch (e: NotionException) {
        when (e.status) {
            401, 403 -> WorkState.AccessLost
            404, 410 -> WorkState.Mismatch
            0 -> previous?.let { WorkState.Saved(it, offline = true) } ?: WorkState.Failed
            else -> WorkState.Failed
        }
    } catch (_: WrongParent) { WorkState.Mismatch }
      catch (_: RuntimeException) { WorkState.Failed } // malformed/incomplete response: no partial pin

    private fun pull(previous: WorkPage?, selected: String?, requestedTitle: String?): WorkState {
        val title = SavedNotionPage.cleanTitle(requestedTitle)
        if (previous == null && title == null) return WorkState.NeedsTitle
        if (previous != null && title != null && previous.title?.equals(title, ignoreCase = true) != true) return WorkState.Mismatch
        val id = if (previous != null) {
            // A saved page refreshes only by its stable id; never silently switch to a namesake.
            if (selected != null && selected != previous.id) return WorkState.Mismatch
            SavedNotionPage.id(previous.id) ?: return WorkState.Mismatch
        } else {
            val ids = linkedSetOf<String>()
            enumerate { cursor ->
                // Use the full title, not a workspace-wide word search. Notion may still return substring
                // hits: discard those locally. Count all exact matches before looking up any body.
                client.call("POST", "/v1/search", buildJsonObject {
                    put("query", requireNotNull(title)); put("filter", buildJsonObject { put("property", "object"); put("value", "page") })
                    put("page_size", 100); cursor?.let { put("start_cursor", it) }
                }).also { result -> entries(result).filter { pageTitle(it)?.equals(title, ignoreCase = true) == true }.forEach {
                    ids += requireNotNull(SavedNotionPage.id(it.str("id")))
                } }
            }
            when {
                selected != null -> selected.takeIf { it in ids } ?: return WorkState.Mismatch
                ids.isEmpty() -> return WorkState.NotFound
                ids.size > 1 -> return WorkState.Ambiguous(ids.sorted())
                else -> ids.single()
            }
        }
        fun verifiedTitle() = client.page(id).takeIf { SavedNotionPage.id(it.str("id")) == id }?.let(::pageTitle)
        val expected = previous?.title ?: title
        val found = verifiedTitle() ?: return WorkState.Mismatch
        if (expected != null && !found.equals(expected, ignoreCase = true)) return WorkState.Mismatch
        val body = body(id)
        if (verifiedTitle()?.equals(found, ignoreCase = true) != true) return WorkState.Mismatch
        return WorkState.Saved(WorkPage(id, body, found))
    }

    private fun entries(result: JsonObject): List<JsonObject> = (result["results"] as JsonArray).map { it as JsonObject }

    private fun enumerate(fetch: (String?) -> JsonObject) {
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val result = fetch(cursor)
            val more = requireNotNull((result["has_more"] as? JsonPrimitive)?.booleanOrNull)
            if (!more) return
            cursor = requireNotNull(result.str("next_cursor"))
            // Treat cursors as opaque, bounded data, never a URL or query fragment.
            require(cursor.isNotEmpty() && cursor.length <= 256 && seen.add(cursor) && seen.size < 100)
        } while (true)
    }

    private fun body(pageId: String): String {
        val text = StringBuilder()
        var blocks = 0
        val visited = mutableSetOf<String>()
        fun walk(parent: String, depth: Int) {
            require(depth <= 24 && visited.add(parent))
            enumerate { cursor ->
                val suffix = cursor?.let { "&start_cursor=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
                client.call("GET", "/v1/blocks/$parent/children?page_size=100$suffix").also { result ->
                    for (block in entries(result)) {
                        require(++blocks <= 4000)
                        val owner = requireNotNull(block.obj("parent"))
                        val ownerType = requireNotNull(owner.str("type"))
                        require(block.str("object") == "block")
                        if (ownerType !in setOf("page_id", "block_id") || SavedNotionPage.id(owner.str(ownerType)) != parent) throw WrongParent()
                        if (block.bool("archived") || block.bool("in_trash")) continue
                        val node = NotionNode(block)
                        val rich = NotionText.plain(node.data.array("rich_text"))
                        val line = when (node.type) {
                            "bulleted_list_item" -> "• $rich"
                            "numbered_list_item" -> "– $rich"
                            "to_do" -> (if (node.data.bool("checked")) "☑ " else "☐ ") + rich
                            "paragraph", "heading_1", "heading_2", "heading_3", "toggle", "code", "quote", "callout" -> rich
                            "table_row" -> (node.data["cells"] as? JsonArray)?.joinToString(" | ") { cell ->
                                NotionText.plain((cell as JsonArray).map { it as JsonObject })
                            }
                            else -> null
                        }
                        if (line != null) text.append("  ".repeat(depth)).appendLine(line)
                        require(text.length <= SavedNotionPage.MAX_BYTES)
                        if (node.hasChildren && node.type in localContainers) walk(requireNotNull(SavedNotionPage.id(node.id)), depth + 1)
                    }
                }
            }
        }
        walk(pageId, 0)
        return text.toString().trim().also { require(it.toByteArray().size <= SavedNotionPage.MAX_BYTES) }
    }

    private class WrongParent : RuntimeException()

    private companion object {
        val localContainers = setOf("paragraph", "heading_1", "heading_2", "heading_3", "bulleted_list_item",
            "numbered_list_item", "to_do", "toggle", "quote", "callout", "column_list", "column", "table")
    }
}
