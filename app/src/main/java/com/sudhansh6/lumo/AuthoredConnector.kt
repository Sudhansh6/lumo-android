package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.net.URI
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A bounded, read-only mapping for a website already enabled in Sources. No code or credentials. */
@Serializable
data class ConnectorFields(val row: String, val title: String, val link: String, val preview: String = "", val time: String = "") {
    fun validated(): ConnectorFields = apply {
        // Only a few simple, scoped selectors; no :has(), wildcards, attributes or CSS/script text.
        val atom = "[a-zA-Z][a-zA-Z0-9-]{0,23}|[.#][a-zA-Z_][a-zA-Z0-9_-]{0,31}"
        val compound = "(?:$atom)(?:[.#][a-zA-Z_][a-zA-Z0-9_-]{0,31}){0,1}"
        val selector = Regex("$compound(?: $compound){0,3}")
        require(listOf(row, title, link).all { it.length <= 96 && selector.matches(it) })
        require(listOf(preview, time).all { it.isEmpty() || it.length <= 96 && selector.matches(it) })
    }
}

@Serializable
data class AuthoredConnector(
    val primary: ConnectorFields, val fallback: ConnectorFields? = null, val publicLinkedAt: Long = 0,
) {
    fun validated(): AuthoredConnector = apply {
        primary.validated(); fallback?.validated()
        require(primary != fallback && publicLinkedAt >= 0 && (publicLinkedAt == 0L || fallback == null))
    }
}

internal object AuthoredConnectors {
    const val NO_MATCH = "Neither approved reader mapping matched this page."
    const val FALLBACK = "The fallback reader matched."
    private val json = Json { encodeDefaults = true }
    private val ABSOLUTE_DATE = Regex("""(?:^|[^0-9])20[0-9]{2}(?:[^0-9]|$)""")

    private val RECORD_TIME = Regex("""20[0-9]{2}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2}(?:\.[0-9]{1,9})?)?(?:Z|[+-][0-9]{2}:[0-9]{2})""")

    fun recordTime(value: String): Long? = value.takeIf(RECORD_TIME::matches)?.let {
        runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
    }

    fun encode(reader: AuthoredConnector?): String = reader?.let { json.encodeToString(AuthoredConnector.serializer(), it).let { wire ->
        if (it.publicLinkedAt == 0L) wire.replace(",\"publicLinkedAt\":0", "") else wire
    } }.orEmpty()
    fun decode(wire: String): AuthoredConnector? = wire.takeIf { it.length in 1..2_048 }?.let {
        runCatching { json.decodeFromString<AuthoredConnector>(it).validated() }.getOrNull()
    }
    fun revision(reader: AuthoredConnector?) = reader?.let { WebHash.short(encode(it)) }.orEmpty()

    fun eligible(url: String, profile: WebSiteProfile): Boolean =
        WebUrls.normalize(url) == url && WebUrls.permitsCapture(url) &&
            !profile.quotes && !profile.listMode && !profile.messages && !profile.openInLumo

    fun atSourceOrigin(source: String, address: String): Boolean =
        WebUrls.normalize(address)?.let { url -> WebUrls.permitsCapture(url) && WebUrls.origin(url) == WebUrls.origin(source) } == true

    /** Check evidence on device. Do not accept ambiguous or incomplete rows or follow external redirects. */
    fun items(sourceId: String, sourceUrl: String, rows: List<WebRow>, now: Long, zone: ZoneId, monthFirst: Boolean): List<WebContextItem>? {
        if (rows.size !in 1..50 || sourceId != WebSourceIds.forUrl(sourceUrl)) return null
        val items = rows.map { row ->
            val address = runCatching { URI(sourceUrl).resolve(row.href).toString() }.getOrNull()
                ?.takeIf { row.href.isNotBlank() && atSourceOrigin(sourceUrl, it) }?.let(WebUrls::normalize) ?: return null
            if (row.title.isBlank() || address == sourceUrl) return null
            val evidenceTime = recordTime(row.time)
            WebContextItem(sourceId, "r:" + WebHash.short(address), row.title.take(180), row.preview.ifBlank { row.title }.take(800),
                evidenceTime ?: row.time.takeIf { ABSOLUTE_DATE.containsMatchIn(it) }
                    ?.let { WebLists.parseTime(it, now, zone, monthFirst) } ?: 0L, 0, address,
                sourceRecordAt = evidenceTime)
        }
        return items.takeIf { it.map(WebContextItem::thread).distinct().size == it.size }
    }

    data class Verified(val records: List<WebContextItem>, val usedFallback: Boolean)

    fun verify(sourceId: String, sourceUrl: String, reader: AuthoredConnector, page: WebPageResult,
               now: Long, zone: ZoneId, monthFirst: Boolean): Verified? {
        if (page.loggedOut || !page.ready || !atSourceOrigin(sourceUrl, page.url)) return null
        val primary = items(sourceId, sourceUrl, page.rows, now, zone, monthFirst)
        if (primary != null) return Verified(primary, false)
        if (reader.fallback == null) return null
        return items(sourceId, sourceUrl, page.alternateRows, now, zone, monthFirst)?.let { Verified(it, true) }
    }

    fun homeItems(context: Context, config: UiConfig): List<Item> {
        if (config.authoredConnectors.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        return WebSources.all(context).flatMap { source ->
            val reader = config.authoredConnectors[source.id]
            if (reader == null || reader.publicLinkedAt > 0 && reader.publicLinkedAt != source.addedAt || source.state != WebSourceState.SYNCED || source.readerRevision != revision(reader)) emptyList()
            else ContextStore.webItems(context, source.id).asSequence()
                .mapNotNull { homeItem(source, it, now) }.take(50).toList()
        }
    }

    internal fun homeItem(source: WebSource, row: WebContextItem, now: Long): Item? {
        if (source.id != row.source || !row.thread.startsWith("r:") || !atSourceOrigin(source.url, row.url)) return null
        val at = row.sourceRecordAt?.takeIf { it in 1..now } ?: return null
        return Item(WebSourceIndex.id(row), "web", title = row.from, text = row.preview, at = at, facts = setOf("authored_record"))
    }

    private val recordId = Regex("^web:(w-[a-f0-9]{24}):[a-f0-9]{24}$")
    fun openSearch(context: Context, hit: SearchHit, onOpened: () -> Unit): Boolean {
        val sourceId = recordId.matchEntire(hit.id)?.groupValues?.get(1) ?: return false
        if (hit.source != WebSourceIndex.SOURCE || context.phoneLocked()) return false
        val app = context.applicationContext
        Thread {
            val source = WebSources.get(app, sourceId)
            val record = source?.let { ContextStore.webItems(app, it.id) }
                ?.singleOrNull { WebSourceIndex.id(it) == hit.id && it.url == hit.path }
            if (source == null || record == null || app.phoneLocked()) return@Thread
            if (record.thread.startsWith("r:")) {
                open(app, Item(hit.id, "web", title = record.from, text = record.preview, at = record.ts,
                    facts = setOf("authored_record")), onOpened)
            } else if (!UiConfigStore.shared(app.filesDir).state.value.config.authoredConnectors.containsKey(sourceId)) {
                WebSiteOpen.open(app, record.url, onOpened)
            }
        }.start()
        return true
    }

    fun open(context: Context, item: Item, onOpened: () -> Unit = {}): Boolean {
        val sourceId = recordId.matchEntire(item.id)?.groupValues?.get(1) ?: return false
        if (item.source != "web" || "authored_record" !in item.facts || context.phoneLocked()) return false
        val app = context.applicationContext
        Thread {
            val config = UiConfigStore.shared(app.filesDir).state.value.config
            val reader = config.authoredConnectors[sourceId]
            val source = reader?.let { WebSources.get(app, sourceId) }
            val row = source?.takeIf { (reader?.publicLinkedAt == 0L || reader?.publicLinkedAt == it.addedAt) && it.state == WebSourceState.SYNCED && it.readerRevision == revision(reader) }
                ?.let { ContextStore.webItems(app, it.id) }
                ?.singleOrNull { WebSourceIndex.id(it) == item.id && it.thread.startsWith("r:") &&
                    it.ts == item.at && it.from == item.title && it.preview == item.text }
            Handler(Looper.getMainLooper()).post {
                if (!app.phoneLocked() && row != null && source != null && atSourceOrigin(source.url, row.url) &&
                    UiConfigStore.shared(app.filesDir).state.value.config.authoredConnectors[sourceId] == reader &&
                    runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(row.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess)
                    { onOpened(); return@post }
                Toast.makeText(app, "This record is no longer available to open.", Toast.LENGTH_SHORT).show()
            }
        }.start()
        return true
    }

    /** Called by the same Agent maintenance task that reconciles Home. Source grants are re-read here. */
    fun reconcile(context: Context, config: UiConfig) {
        WebSources.all(context).forEach { source ->
            val reader = config.authoredConnectors[source.id]
            if ((reader == null || reader.publicLinkedAt == 0L || reader.publicLinkedAt == source.addedAt) &&
                source.readerRevision != revision(reader) && eligible(source.url, WebSites.forUrl(context, source.url))) {
                ConnectorScheduler.syncAuthoredReader(context, source.id)
            }
        }
    }
}

internal class AuthoredConnectorPreview(private val find: (String) -> WebSource?) : AskPreview {
    override val tool = AiTool("preview_source_reader",
        "Review a read-only record mapping for an existing website in Sources. No execution before Apply.",
        Json.parseToJsonElement("""{"type":"object","required":["source","primary"],"additionalProperties":false,"properties":{
          "source":{"type":"string"},
          "primary":{"type":"object","required":["row","title","link"],"additionalProperties":false,"properties":{"row":{"type":"string"},"title":{"type":"string"},"link":{"type":"string"},"preview":{"type":"string"},"time":{"type":"string"}}},
          "fallback":{"type":"object","required":["row","title","link"],"additionalProperties":false,"properties":{"row":{"type":"string"},"title":{"type":"string"},"link":{"type":"string"},"preview":{"type":"string"},"time":{"type":"string"}}}
        }}""") as JsonObject)
    override val instructions = """
        If asked to create or repair a record reader for a website already in Sources, use preview_source_reader.
        Use its exact source name or address, never invent a website or selectors. Use simple tag/class/id selectors;
        title and link are relative to the row and link selects the record's own same-origin anchor. Use a fallback
        mapping only if independently grounded. Ask the user for the page structure if not known. This does not sign in,
        add a source permission, read a different origin, or execute arbitrary JavaScript. It previews a mapping for
        Apply; never claim the reader has synced, verified, or been saved yet.
    """.trimIndent()

    override fun reply(args: JsonObject, config: UiConfig): AskProtocol.Reply {
        val malformed = AskProtocol.Reply("I couldn't validate that reader mapping. Nothing changed.", null)
        return try {
            require(args.keys.all { it in setOf("source", "primary", "fallback") })
            val source = find(args.string("source").trim()) ?: return AskProtocol.Reply(
                "I couldn't match one existing website in Sources. Check its name or add it there first. Nothing changed.", null)
            fun fields(key: String): ConnectorFields =
                Json.decodeFromJsonElement(ConnectorFields.serializer(), args.getValue(key))
            val reader = AuthoredConnector(fields("primary"), if ("fallback" in args) fields("fallback") else null).validated()
            reviewedChange(config, source, reader,
                "Review this read-only website mapping. Lumo will check the exact record links after Apply.")
        } catch (_: IllegalArgumentException) { malformed } catch (_: NoSuchElementException) { malformed }
    }

    companion object {
        fun reviewedChange(config: UiConfig, source: WebSource, reader: AuthoredConnector, message: String): AskProtocol.Reply {
            if (config.authoredConnectors[source.id] == reader)
                return AskProtocol.Reply("That reader is already saved. Nothing changed.", null)
            val next = config.copy(authoredConnectors = config.authoredConnectors + (source.id to reader))
            UiConfigValidator.normalize(next)
            return AskProtocol.Reply(message, null, buildJsonObject {
                put("summary", "Updated the website record reader")
                put("patch", JsonArray(listOf(buildJsonObject {
                    put("op", "replace"); put("path", "/authoredConnectors")
                    put("value", InterfacePatch.encode(next).getValue("authoredConnectors"))
                })))
            })
        }

        fun forPhone(context: Context) = AuthoredConnectorPreview { requested ->
            if (requested.isBlank()) null else WebSources.all(context).singleOrNull {
                AuthoredConnectors.eligible(it.url, WebSites.forUrl(context, it.url)) &&
                    (it.title.equals(requested, ignoreCase = true) || it.url == WebUrls.normalize(requested))
            }
        }
    }
}
