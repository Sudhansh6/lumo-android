package com.sudhansh6.lumo

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.doubleOrNull
import java.io.InputStream

/**
 * A chat assistant's official data export (ChatGPT: Settings › Data controls › Export → a zip with
 * conversations.json) as Notes pages: one Space for the export, one page per conversation with its visible
 * transcript (the branch that was last shown). Streamed one conversation at a time, so a large export never sits
 * in memory whole. Pure apart from the stream; LOCAL_ONLY like every import.
 */
internal object ChatExport {
    const val FILE = "conversations.json"
    const val SPACE_TITLE = "ChatGPT"
    private const val MAX_BODY = 200_000
    private const val MAX_CONVERSATIONS = 5_000
    private val json = Json { ignoreUnknownKeys = true }

    fun isExport(path: String) = path.substringAfterLast('/').equals(FILE, ignoreCase = true)

    fun spaceId() = "p-" + NotePageFormat.sha32("chat-export:space:" + SPACE_TITLE.lowercase())

    @OptIn(ExperimentalSerializationApi::class)
    fun pages(input: InputStream, now: Long): List<NotePage> {
        val pages = mutableListOf(NotePage(spaceId(), SPACE_TITLE, null, 0, spaceId(), "", now, "import", NotePageFormat.PRIVACY_LOCAL))
        json.decodeToSequence<JsonElement>(input, DecodeSequenceMode.ARRAY_WRAPPED).take(MAX_CONVERSATIONS).forEach { element ->
            (element as? JsonObject)?.let { page(it, now) }?.let(pages::add)
        }
        return pages
    }

    fun page(conversation: JsonObject, now: Long): NotePage? {
        val id = conversation.str("conversation_id") ?: conversation.str("id") ?: return null
        val turns = transcript(conversation)
        if (turns.isEmpty()) return null
        val title = conversation.str("title")?.trim()?.takeIf(String::isNotEmpty) ?: turns.first().second.lineSequence().first().take(80)
        val created = conversation.num("create_time")
        val updated = conversation.num("update_time") ?: created
        val body = buildString {
            created?.let { append("_").append(java.time.Instant.ofEpochMilli((it * 1000).toLong()).toString().take(10)).append("_\n\n") }
            turns.forEach { (role, text) -> append("**").append(role).append(":** ").append(text.trim()).append("\n\n") }
        }.take(MAX_BODY)
        val updatedAt = updated?.let { (it * 1000).toLong() } ?: now
        return NotePage(
            id = "p-" + NotePageFormat.sha32("chat-export:$id"), title = title.take(120), parent = spaceId(),
            // Newest conversations first.
            order = -(updatedAt / 1000).toInt(), space = spaceId(), body = body.trimEnd() + "\n",
            updatedAt = updatedAt, source = "import", privacy = NotePageFormat.PRIVACY_LOCAL,
        )
    }

    /** (speaker, text) from the root to current_node, skipping system, tool and hidden messages. */
    fun transcript(conversation: JsonObject): List<Pair<String, String>> {
        val mapping = conversation["mapping"] as? JsonObject ?: return emptyList()
        var node = conversation.str("current_node") ?: mapping.entries.lastOrNull()?.key
        val chain = ArrayList<JsonObject>()
        val seen = HashSet<String>()
        while (node != null && seen.add(node) && seen.size < 10_000) {
            val entry = mapping[node] as? JsonObject ?: break
            (entry["message"] as? JsonObject)?.let(chain::add)
            node = entry.str("parent")
        }
        return chain.asReversed().mapNotNull { message ->
            val role = (message["author"] as? JsonObject)?.str("role") ?: return@mapNotNull null
            val hidden = ((message["metadata"] as? JsonObject)?.get("is_visually_hidden_from_conversation") as? JsonPrimitive)?.content == "true"
            if (hidden || role !in setOf("user", "assistant")) return@mapNotNull null
            val text = text(message["content"] as? JsonObject).trim()
            if (text.isEmpty()) null else (if (role == "user") "You" else SPACE_TITLE) to text
        }
    }

    private fun text(content: JsonObject?): String {
        content ?: return ""
        val parts = content["parts"] as? JsonArray
        return when {
            parts != null -> parts.joinToString("\n") { part ->
                when (part) {
                    is JsonPrimitive -> if (part.isString) part.content else ""
                    is JsonObject -> if (part.str("content_type")?.contains("image") == true) "[image]" else part.str("text").orEmpty()
                    else -> ""
                }
            }
            else -> content.str("text").orEmpty()
        }
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.num(key: String) = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
}
