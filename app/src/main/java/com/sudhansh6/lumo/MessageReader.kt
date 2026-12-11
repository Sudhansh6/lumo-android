package com.sudhansh6.lumo

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Editable, read-only predicate over an existing message reader's evidence. It may only narrow Reply eligibility. */
@Serializable
data class MessageReader(val incomingMarker: String, val outgoingMarker: String = "") {
    fun validated(): MessageReader = apply {
        // One exact class or semantic marker. No descendant queries, selectors based on text, or executable code.
        require(marker.matches(incomingMarker))
        require(outgoingMarker.isEmpty() || marker.matches(outgoingMarker) && outgoingMarker != incomingMarker)
    }

    companion object {
        private val marker = Regex("""(?:\.[A-Za-z_][A-Za-z0-9_-]{0,39}|\[(?:data-testid|data-icon|data-message-direction)="[A-Za-z0-9_-]{1,40}"\])""")
    }
}

internal object MessageReaders {
    private val json = Json { encodeDefaults = true }

    fun encode(reader: MessageReader?): String = reader?.let { json.encodeToString(MessageReader.serializer(), it.validated()) }.orEmpty()
    fun decode(wire: String): MessageReader? = wire.takeIf { it.length in 2..220 }?.let {
        runCatching { json.decodeFromString(MessageReader.serializer(), it).validated() }.getOrNull()
    }
    fun revision(reader: MessageReader?): String = if (reader == null) "" else WebHash.short(encode(reader))
    fun script(reader: MessageReader?): String = if (reader == null) "" else "LUMO_HINTS.messageReader = ${encode(reader)};\n"
    fun forSource(config: UiConfig, id: String, url: String): MessageReader? =
        config.messageReaders[id]?.takeIf { id == WebSourceIds.forUrl(url) && WebMessages.listUrl(url) }

    fun reconcile(context: Context, config: UiConfig) {
        WebSources.all(context).filter(WebMessages::authorized).forEach { source ->
            val revision = revision(forSource(config, source.id, source.url))
            if (source.messageReaderRevision != revision) ConnectorScheduler.syncAuthoredReader(context, source.id)
        }
    }

    fun matches(item: WebContextItem, reader: MessageReader?): Boolean = item.messageReaderRevision == revision(reader)
}

internal class MessageReaderPreview(private val find: (String) -> WebSource?) : AskPreview {
    override val tool = AiTool("preview_message_reader", "Preview a read-only Reply evidence rule for an existing messaging source.",
        Json.parseToJsonElement("""{"type":"object","required":["source","incomingMarker"],"additionalProperties":false,"properties":{
          "source":{"type":"string"},"incomingMarker":{"type":"string"},"outgoingMarker":{"type":"string"}
        }}""") as JsonObject)
    override val instructions = """
        To repair outgoing or ambiguous Reply suggestions from an existing web messaging source, preview_message_reader
        can require a structural marker on the actual incoming preview, and optionally veto a known outgoing marker.
        Only use observed or user-provided markers, never guess. Allowed selectors are a single class or an exact
        data-testid, data-icon, or data-message-direction marker. No page reads occur during this tool call; if there
        is no evidence, explain that capture is unavailable. A chat's unread count alone is not sender evidence.
        This can only narrow existing Reply eligibility. It cannot access threads, sign in, send, or install a script.
        Say it is proposed, not tested or active, until review and Apply.
    """.trimIndent()

    override fun reply(args: JsonObject, config: UiConfig): AskProtocol.Reply {
        val refused = AskProtocol.Reply("I couldn't verify that message reader proposal. Nothing changed.", null)
        return try {
            require(args.keys.all { it in setOf("source", "incomingMarker", "outgoingMarker") })
            val source = find(args.string("source").trim()) ?: return refused
            if (!WebMessages.authorized(source) || !WebMessages.listUrl(source.url)) return refused
            val reader = MessageReader(args.string("incomingMarker"), args.string("outgoingMarker")).validated()
            if (config.messageReaders[source.id] == reader) return AskProtocol.Reply("This reader rule is already saved.", null)
            val next = UiConfigValidator.normalize(config.copy(messageReaders = config.messageReaders + (source.id to reader)))
            AskProtocol.Reply("Review the Reply rule for ${source.title.ifBlank { "this source" }}. After Apply, only a freshly matched incoming preview can qualify.", null,
                buildJsonObject {
                    put("summary", "Require incoming preview evidence before showing Reply")
                    put("patch", JsonArray(listOf(buildJsonObject {
                        put("op", "replace"); put("path", "/messageReaders")
                        put("value", InterfacePatch.encode(next).getValue("messageReaders"))
                    })))
                })
        } catch (_: IllegalArgumentException) { refused }
    }

    companion object {
        fun forPhone(context: Context) = MessageReaderPreview { requested ->
            if (requested.isBlank()) null else WebSources.all(context).singleOrNull {
                WebMessages.authorized(it) &&
                    (it.title.equals(requested, ignoreCase = true) || it.url == WebUrls.normalize(requested))
            }
        }
    }
}
