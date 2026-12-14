package com.sudhansh6.lumo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class PreviewDirection {
    @SerialName("unknown") UNKNOWN,
    // Older readers could mistake message text for the unread count; retain those rows for Search only.
    @SerialName("incoming") LEGACY_INFERRED,
    @SerialName("incoming-badge-v2") INCOMING,
    @SerialName("outgoing") OUTGOING;

    companion object {
        internal fun fromReader(value: String) = when (value) {
            "incoming-badge-v2" -> INCOMING
            "outgoing" -> OUTGOING
            else -> UNKNOWN
        }
    }
}

@Serializable
enum class ChatListScope {
    @SerialName("unknown") UNKNOWN,
    @SerialName("active") ACTIVE,
    @SerialName("archived") ARCHIVED;

    companion object {
        internal fun fromReader(value: String?) = when (value) {
            "active" -> ACTIVE
            "archived" -> ARCHIVED
            else -> UNKNOWN
        }
    }
}

/** One readable item from a web source (a page, a section of it, or one of its links). Stored encrypted. */
@Serializable
data class WebContextItem(
    val source: String,
    val thread: String,
    val from: String,
    val preview: String,
    val ts: Long,
    val unread: Int,
    val url: String,
    /** Only a messages site's chat-list reader can establish direction. Stored under the original WhatsApp key names. Older saved rows default to unknown. */
    @SerialName("whatsAppDirection") val previewDirection: PreviewDirection = PreviewDirection.UNKNOWN,
    @SerialName("whatsAppSender") val previewSender: String = "",
    /** Membership in the last observed active list, not an attribute inferred from retained history. */
    @SerialName("whatsAppListScope") val listScope: ChatListScope = ChatListScope.UNKNOWN,
    /** Source-provided time for the latest message; [ts] can be a search/index observation time. */
    val sourceMessageAt: Long? = null,
    val messageReaderRevision: String = "",
    /** A dated record from an approved reader; observation time is never a substitute for Home. */
    val sourceRecordAt: Long? = null,
)

/** Pure bounds for stored web items. ContextStore/WebItemFiles own the I/O and encryption. */
object WebContextWriter {
    const val MAX_ITEMS = 200

    fun normalize(items: List<WebContextItem>, cap: Int = MAX_ITEMS): List<WebContextItem> = items.asSequence()
        .filter { it.source.isNotBlank() && it.thread.isNotBlank() && it.preview.isNotBlank() }
        .map { item ->
            item.copy(
                from = item.from.replace(Regex("\\s+"), " ").trim().take(180),
                preview = item.preview.replace(Regex("\\s+"), " ").trim().take(WebReadable.ITEM_TEXT),
                unread = item.unread.coerceAtLeast(0),
                url = WebUrls.normalize(item.url).orEmpty()
            )
        }
        .distinctBy { it.thread }
        .take(cap.coerceAtLeast(0))
        .toList()
}
