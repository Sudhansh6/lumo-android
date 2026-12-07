package com.sudhansh6.lumo

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Invented Notion data for the sync tests: API-shaped blocks and an in-memory Notion. No network, no real notes. */
object NotionFakes {
    private var next = 0
    fun id(): String = "%08x-0000-4000-8000-%012x".format(0x7e57, ++next)

    fun text(content: String, bold: Boolean = false, link: String? = null): JsonObject = buildJsonObject {
        put("type", "text")
        put("text", buildJsonObject { put("content", content); if (link != null) put("link", buildJsonObject { put("url", link) }) })
        put("annotations", buildJsonObject { put("bold", bold) })
        put("plain_text", content)
    }

    fun pageMention(id: String, title: String): JsonObject = buildJsonObject {
        put("type", "mention")
        put("mention", buildJsonObject { put("type", "page"); put("page", buildJsonObject { put("id", id) }) })
        put("plain_text", title)
    }

    fun dateMention(date: String): JsonObject = buildJsonObject {
        put("type", "mention")
        put("mention", buildJsonObject { put("type", "date"); put("date", buildJsonObject { put("start", date) }) })
        put("plain_text", date)
    }

    fun node(type: String, rich: List<JsonObject> = emptyList(), children: List<NotionNode> = emptyList(), id: String = id(), extra: Map<String, JsonElement> = emptyMap()): NotionNode {
        val data = buildJsonObject {
            put("rich_text", JsonArray(rich))
            extra.forEach { (k, v) -> put(k, v) }
        }
        val json = buildJsonObject {
            put("object", "block"); put("id", id); put("type", type)
            put("has_children", children.isNotEmpty())
            put("last_edited_time", "2026-11-19T10:00:00.000Z")
            put(type, data)
        }
        return NotionNode(json, children)
    }

    fun para(text: String) = node("paragraph", if (text.isEmpty()) emptyList() else listOf(text(text)))

    /** What the API returns for a block we sent: ids, has_children and plain_text filled in. */
    fun apiLike(block: JsonObject, id: String, titles: (String) -> String? = { null }): NotionNode {
        val type = block.str("type")!!
        val data = block.obj(type) ?: JsonObject(emptyMap())
        val rich = (data["rich_text"] as? JsonArray)?.map { piece ->
            val o = piece as JsonObject
            val plain = when (o.str("type")) {
                "text" -> o.obj("text")?.str("content")
                "mention" -> o.obj("mention")?.let { m -> if (m.str("type") == "page") titles(m.obj("page")!!.str("id")!!) ?: "Untitled" else m.obj("date")?.str("start") }
                "equation" -> o.obj("equation")?.str("expression")
                else -> ""
            }.orEmpty()
            JsonObject(o + ("plain_text" to JsonPrimitive(plain)))
        }
        val children = (data["children"] as? JsonArray)?.map { apiLike(it as JsonObject, id()) }.orEmpty()
        val cleaned = JsonObject((data - "children") + (if (rich != null) mapOf("rich_text" to JsonArray(rich)) else emptyMap()))
        val json = buildJsonObject {
            put("object", "block"); put("id", id); put("type", type); put("has_children", children.isNotEmpty())
            put("last_edited_time", "2026-11-19T10:05:00.000Z")
            put(type, cleaned)
        }
        return NotionNode(json, children)
    }

    /** An in-memory Notion: blocks per parent in order; [failAfter] writes then fails (offline). */
    class Fake : NotionWriter {
        val children = LinkedHashMap<String, MutableList<NotionNode>>()
        var failAfter = Int.MAX_VALUE
        var writes = 0

        private fun tick() { if (writes >= failAfter) throw java.io.IOException("offline"); writes++ }

        override fun append(parent: String, blocks: List<JsonObject>, position: NotionPosition): List<String> {
            tick()
            val list = children.getOrPut(parent) { mutableListOf() }
            val made = blocks.map { apiLike(it, id()) }
            val at = when (position) {
                NotionPosition.Start -> 0
                NotionPosition.End -> list.size
                is NotionPosition.After -> list.indexOfFirst { it.id == position.id }.let { if (it < 0) error("no block ${position.id}") else it + 1 }
            }
            list.addAll(at, made)
            made.forEach { node -> if (node.children.isNotEmpty()) children[node.id] = node.children.toMutableList() }
            return made.map { it.id }
        }

        override fun update(id: String, payload: JsonObject) {
            tick()
            for (list in children.values) {
                val index = list.indexOfFirst { it.id == id }
                if (index < 0) continue
                val old = list[index]
                val type = payload.keys.single()
                require(type == old.type) { "type change via update" }
                val rebuilt = apiLike(buildJsonObject { put("object", "block"); put("type", type); put(type, payload.obj(type)!!) }, id)
                list[index] = NotionNode(rebuilt.json, old.children)
                return
            }
            error("no block $id")
        }

        override fun delete(id: String) {
            tick()
            children.values.forEach { list -> list.removeAll { it.id == id } }
        }

        /** A parent's current blocks, with their children, as the sync would fetch them. */
        fun tree(parent: String): List<NotionNode> = children[parent].orEmpty().map { NotionNode(it.json, tree(it.id)) }

        fun seed(parent: String, nodes: List<NotionNode>) { children[parent] = nodes.toMutableList(); nodes.forEach { if (it.children.isNotEmpty()) seed(it.id, it.children) } }
    }

    fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(pairs.toMap())
    fun arr(vararg items: JsonElement) = buildJsonArray { items.forEach { add(it) } }
}
