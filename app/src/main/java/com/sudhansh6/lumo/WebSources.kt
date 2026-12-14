package com.sudhansh6.lumo

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean

/*
 * The ONE generic Web connector (docs/CONNECTORS.md). A source is any HTTPS URL the user added (Settings → Sources,
 * or the share sheet's "Follow in Lumo"). Sign-in happens by hand in Lumo's WebView
 * profile, generic.js returns the rendered HTML, WebReadable extracts it, WebDiff keeps only new/changed items,
 * and WebSourceIndex mirrors the items into SearchIndex (source "web").
 */

@Serializable
enum class WebSourceState { NEW, SYNCING, SYNCED, NEEDS_SIGN_IN, WAITING_FOR_NETWORK, FAILED }

@Serializable
data class WebSource(
    val id: String,
    val url: String,
    val title: String = "",
    val addedAt: Long = 0L,
    val lastSyncAt: Long = 0L,
    val lastTriedAt: Long = 0L,
    val items: Int = 0,
    val state: WebSourceState = WebSourceState.NEW,
    /** Why the last sync didn't succeed, in plain words (no page content); empty after a good sync. */
    val error: String = "",
    /** When the page reader last crashed on this source (0 = not since the last good sync). */
    val crashedAt: Long = 0L,
    val readerRevision: String = "",
    val messageReaderRevision: String = "",
    val repairedReader: Boolean = false,
    /** Latest successful read showed a public page with an account sign-in option. */
    val signInAvailable: Boolean = false,
    val mindRefreshJob: String = "",
    val mindRefreshResult: String = "",
    val publicReaderRepair: AuthoredReaderRepair? = null,
    val quietPublicRefreshes: Int = 0,
    // A running read is not new evidence about the last verified result or the account's sign-in state.
    val refreshStartedAt: Long = 0L,
) {
    internal fun beginRefresh(at: Long) = copy(lastTriedAt = at, refreshStartedAt = at)
    internal fun refreshInProgress(now: Long, timeout: Long): Boolean =
        refreshStartedAt > 0 && now - refreshStartedAt in 0..timeout
}

internal object WebHash {
    fun short(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .take(12).joinToString("") { "%02x".format(it) }
}

internal object WebSourceIds {
    private val pattern = Regex("^w-[0-9a-f]{24}$")
    fun forUrl(url: String) = "w-" + WebHash.short(url)
    fun isSafe(id: String?) = id != null && pattern.matches(id)
}

internal object WebUrls {
    /** HTTPS only, no credentials, lowercase host, no fragment (queries are kept: many pages need them). */
    fun normalize(input: String): String? {
        val raw = input.trim().let { if (!it.contains("://") && Regex("^[\\w.-]+\\.[a-z]{2,}(/.*)?$", RegexOption.IGNORE_CASE).matches(it)) "https://$it" else it }
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
        val path = uri.rawPath.orEmpty().ifBlank { "/" }
        val port = if (uri.port == 443) -1 else uri.port
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        val built = "https://" + uri.host.lowercase() + (if (port > 0) ":$port" else "") + path + query
        return built.takeIf { it.length <= 2048 }
    }

    fun origin(url: String): String? = runCatching { URI(url) }.getOrNull()?.takeIf { it.host != null }
        ?.let { "https://" + it.host.lowercase() + if (it.port > 0 && it.port != 443) ":${it.port}" else "" }

    /**
     * True when [url] is on the same site as [source]: the same host, or both under the same parent domain
     * (www.club.test and news.club.test). A redirect elsewhere (an SSO sign-in, a parked domain) is not the source.
     */
    fun sameSite(source: String, url: String): Boolean {
        fun host(u: String) = runCatching { URI(u).host?.lowercase()?.removePrefix("www.") }.getOrNull()
        val a = host(source) ?: return false
        val b = host(url) ?: return false
        if (a == b || b.endsWith(".$a") || a.endsWith(".$b")) return true
        fun parent(h: String) = h.split('.').takeLast(2).joinToString(".")
        return a.count { it == '.' } >= 1 && b.count { it == '.' } >= 1 && parent(a) == parent(b) && parent(a).substringBefore('.').length > 3
    }

    /** ChatGPT history is a deliberate export import, never a scheduled WebView source. */
    fun permitsCapture(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase()?.trimEnd('.') }.getOrNull() ?: return false
        return listOf("chatgpt.com", "chat.openai.com").none { host == it || host.endsWith(".$it") }
    }

    /** First HTTPS URL in shared text. */
    fun firstIn(text: String): String? = Regex("https://[^\\s<>\"']+").find(text)?.value?.trimEnd('.', ',', ')', ']')?.let(::normalize)
}

/** Encrypts each stored line (runtime: Android Keystore via SettingsStore); tests use an identity codec. */
internal class WebCodec(val encode: (String) -> String, val decode: (String) -> String?)

/** Per-source item files: context/web/<sourceId>.jsonl, one encrypted WebContextItem per line. */
internal class WebItemFiles(private val dir: File, private val codec: WebCodec) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    fun read(id: String): List<WebContextItem> {
        val file = file(id) ?: return emptyList()
        if (!file.isFile) return emptyList()
        return file.useLines { lines -> lines.mapNotNull { line -> codec.decode(line)?.let { runCatching { json.decodeFromString(WebContextItem.serializer(), it) }.getOrNull() } }.toList() }
    }

    fun ids(): List<String> = dir.listFiles { f -> f.isFile && f.extension == "jsonl" && WebSourceIds.isSafe(f.nameWithoutExtension) }.orEmpty().map { it.nameWithoutExtension }

    fun write(id: String, items: List<WebContextItem>) {
        val file = file(id) ?: return
        dir.mkdirs()
        atomicWrite(file, items.joinToString("") { codec.encode(json.encodeToString(WebContextItem.serializer(), it)) + "\n" })
    }

    /** True when nothing is left on disk. */
    fun delete(id: String): Boolean {
        val file = file(id) ?: return true
        File(dir, "${file.name}.tmp").delete()
        return !file.exists() || file.delete()
    }

    // Web sources, Gmail, and the legacy per-app WhatsApp file (read once by the migration).
    private fun file(id: String) = if (WebSourceIds.isSafe(id) || ConnectorIds.isSafe(id)) File(dir, "$id.jsonl") else null
}

/** The list of sources: context/web/sources.jsonl (encrypted; URLs are personal). Written only by the main process. */
internal class WebSourceFile(private val file: File, private val codec: WebCodec) {
    private val json = Json { ignoreUnknownKeys = true }

    fun all(): List<WebSource> = if (!file.isFile) emptyList() else file.useLines { lines ->
        lines.mapNotNull { codec.decode(it)?.let { raw -> runCatching { json.decodeFromString(WebSource.serializer(), raw) }.getOrNull() } }
            .filter { WebSourceIds.isSafe(it.id) }.toList()
    }

    fun save(sources: List<WebSource>) {
        file.parentFile?.mkdirs()
        atomicWrite(file, sources.distinctBy { it.id }.joinToString("") { codec.encode(json.encodeToString(WebSource.serializer(), it)) + "\n" })
    }
}

private fun atomicWrite(file: File, text: String) {
    val temp = File(file.parentFile, "${file.name}.tmp")
    temp.writeText(text)
    try {
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: Exception) {
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Pure: what changed between two extractions of one source. Unchanged items keep their first-seen time. */
internal object WebDiff {
    data class Result(val items: List<WebContextItem>, val added: List<WebContextItem>, val changed: List<WebContextItem>, val removed: List<WebContextItem>)

    /** Lists may retain missing history, optionally clearing its unread count, but not its active-list grant. */
    fun apply(old: List<WebContextItem>, fresh: List<WebContextItem>, now: Long, keepMissing: Boolean = false,
              clearMissingUnread: Boolean = true): Result {
        val before = old.associateBy { it.thread }
        val added = mutableListOf<WebContextItem>()
        val changed = mutableListOf<WebContextItem>()
        val items = fresh.filter { it.thread.isNotBlank() && it.preview.isNotBlank() }.distinctBy { it.thread }.map { item ->
            val prev = before[item.thread]
            val sameContent = prev != null && prev.from == item.from && prev.preview == item.preview && prev.url == item.url &&
                prev.unread == item.unread && (item.ts == 0L || prev.ts == item.ts)
            val sameMessage = prev != null && prev.from == item.from && prev.preview == item.preview && prev.url == item.url
            val sourceMessageAt = item.sourceMessageAt ?: prev?.sourceMessageAt?.takeIf { sameMessage }
            val same = sameContent && prev.sourceMessageAt == sourceMessageAt && prev.previewDirection == item.previewDirection && prev.previewSender == item.previewSender &&
                prev.listScope == item.listScope && prev.messageReaderRevision == item.messageReaderRevision &&
                prev.sourceRecordAt == item.sourceRecordAt
            // Direction and membership corrections must persist without making an old preview recent.
            val final = item.copy(ts = if (sameContent) prev.ts else if (item.ts > 0) item.ts else now,
                sourceMessageAt = sourceMessageAt)
            if (prev == null) added += final else if (!same) changed += final
            final
        }
        val kept = items.map { it.thread }.toSet()
        val missing = old.filter { it.thread !in kept }
        if (!keepMissing) return Result(items, added, changed, missing)
        // A virtualized row may simply be off-screen, or it may just have been archived. Its history
        // can survive either way; its old positive membership cannot. Persist this even on otherwise idle reads.
        val retained = missing.map { prior ->
            val next = prior.copy(unread = if (clearMissingUnread) 0 else prior.unread,
                listScope = if (prior.listScope == ChatListScope.ACTIVE) ChatListScope.UNKNOWN else prior.listScope)
            if (next != prior) changed += next
            next
        }
        val all = (items + retained).sortedByDescending { it.ts }
        val bounded = all.take(WebContextWriter.MAX_ITEMS)
        val dropped = all.drop(WebContextWriter.MAX_ITEMS)
        val droppedThreads = dropped.map { it.thread }.toSet()
        return Result(bounded, added.filter { it.thread !in droppedThreads }, changed.filter { it.thread !in droppedThreads }, dropped.filter { it.thread in before })
    }
}

/** Web items in SearchIndex: source "web", path = the https URL (opened by WebSiteOpen: in Lumo for openInLumo sites, else ACTION_VIEW). */
internal object WebSourceIndex {
    const val SOURCE = "web"
    fun id(item: WebContextItem) = "web:${item.source}:${WebHash.short(item.thread)}"
    fun hit(item: WebContextItem) = SearchHit(id(item), item.from, item.preview, SOURCE, item.url)

    fun apply(diff: WebDiff.Result, upsert: (SearchHit, Long) -> Unit, delete: (String) -> Unit) {
        (diff.added + diff.changed).forEach { upsert(hit(it), it.ts) }
        diff.removed.forEach { delete(id(it)) }
    }
}

/** Pure purge of one source: its index rows, its item file, its list entry. Returns false if anything stayed on disk. */
internal object WebPurge {
    fun run(id: String, items: WebItemFiles, sources: WebSourceFile, deleteHit: (String) -> Unit): Boolean {
        items.read(id).forEach { deleteHit(WebSourceIndex.id(it)) }
        val gone = items.delete(id)
        sources.save(sources.all().filterNot { it.id == id })
        return gone && items.read(id).isEmpty()
    }
}

/** What generic.js returns, parsed. */
internal data class WebPageResult(
    val ready: Boolean, val loggedOut: Boolean, val title: String, val url: String, val html: String, val textLength: Int,
    val rows: List<WebRow> = emptyList(),
    val text: String = "",
    /** Scroll-and-read: the list scrolled further, so another read may find more rows. */
    val more: Boolean = false,
    val listLabel: String = "",
    val listScope: ChatListScope = ChatListScope.UNKNOWN,
    val alternateRows: List<WebRow> = emptyList(),
    val signInAvailable: Boolean = false,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        fun parse(raw: String): WebPageResult? {
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
            fun JsonObject.s(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            fun JsonObject.b(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
            val url = root.s("url")
            val label = root.s("listLabel").take(80)
            val chatList = WebMessages.listUrl(url) && label.equals("Chat list", ignoreCase = true)
            val claimed = ChatListScope.fromReader(root.s("whatsAppListScope"))
            val scope = claimed.takeIf { WebMessages.listUrl(url) && (it != ChatListScope.ACTIVE || chatList) }
                ?: ChatListScope.UNKNOWN
            fun rows(key: String) = (root[key] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { it as? JsonObject }.take(200).map { row ->
                fun marker(key: String) = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                val sender = marker("whatsAppSender")
                val direction = if (chatList && ("whatsAppSender" !in row || sender != null && sender.length <= 180)) {
                    PreviewDirection.fromReader(marker("whatsAppDirection").orEmpty())
                } else PreviewDirection.UNKNOWN
                WebRow(row.s("title").take(180), row.s("preview").take(800), row.s("time").take(40), row.s("badge").toDoubleOrNull()?.toInt() ?: 0, row.s("href").take(2000),
                    direction, sender.orEmpty().takeIf { direction == PreviewDirection.INCOMING }.orEmpty(),
                    if (scope == ChatListScope.ACTIVE) ChatListScope.fromReader(marker("whatsAppListScope")) else scope)
            }
            val loggedOut = root.b("loggedOut")
            val signInAvailable = (root["signInAvailable"] as? JsonPrimitive)?.takeUnless { it.isString }
                ?.booleanOrNull == true && !loggedOut
            return WebPageResult(root.b("ready"), loggedOut, root.s("title").take(300), url, root.s("html"), root.s("textLength").toIntOrNull() ?: 0, rows("rows"), root.s("text").take(60_000), root.b("more"), label, scope, rows("alternateRows"), signInAvailable)
        }
    }
}

/** Pure: the per-app WhatsApp connector's items (before 19 Nov) as items of the Web source that replaces it. */
internal object WebLegacy {
    fun convert(old: List<WebContextItem>, sourceId: String, sourceUrl: String): List<WebContextItem> =
        old.filter { it.from.isNotBlank() && it.preview.isNotBlank() }.distinctBy { it.from.lowercase() }.map {
            it.copy(source = sourceId, thread = "c:" + WebHash.short(it.from.lowercase()), url = sourceUrl,
                previewDirection = PreviewDirection.UNKNOWN, previewSender = "", listScope = ChatListScope.UNKNOWN, sourceMessageAt = null)
        }
}

/** When each source is due, per its site profile (refreshMinutes, network). Pure. */
internal object WebSchedule {
    const val UNMETERED = "unmetered"
    const val ANY = "any"
    const val WAKE = "wake"
    /** A mail notification arrived: Email accounts only. */
    const val MAIL_EVENT = "mail-event"
    fun due(source: WebSource, profile: WebSiteProfile, now: Long): Boolean = MindPolicy.websiteDue(source, profile, now)

    /** Android provides the worker/network facts; the Mind decides what is due. */
    fun pick(sources: List<WebSource>, profileOf: (WebSource) -> WebSiteProfile, scope: String, metered: Boolean, now: Long): List<WebSource> =
        sources.filter { MindPolicy.automaticWebsiteRefresh(it, profileOf(it), scope, metered, now) }.sortedBy { it.lastTriedAt }

}

/** Runtime entry points (main process). */
internal object WebSources {
    private val lock = Any()
    private val migrating = AtomicBoolean(false)
    private const val PREFS = "web_sources"
    private const val KEY_MIGRATED = "migrated_v3"

    private val keystore by lazy { WebCodec({ SettingsStore.encryptContextRecord(it) }, { SettingsStore.decryptContextRecord(it) }) }

    fun dir(context: Context) = File(context.filesDir, "context/web")
    fun items(context: Context) = WebItemFiles(dir(context), keystore)
    private fun file(context: Context) = WebSourceFile(File(dir(context), "sources.jsonl"), keystore)

    fun all(context: Context): List<WebSource> = synchronized(lock) { file(context).all() }.sortedBy { it.addedAt }

    fun get(context: Context, id: String): WebSource? = all(context).firstOrNull { it.id == id }

    /** Adds an HTTPS URL (idempotent); returns the source, or null for a URL Lumo won't read. */
    fun add(context: Context, rawUrl: String): WebSource? {
        val url = WebUrls.normalize(rawUrl)?.takeIf(WebUrls::permitsCapture) ?: return null
        val id = WebSourceIds.forUrl(url)
        val source = synchronized(lock) {
            val store = file(context)
            val current = store.all()
            current.firstOrNull { it.id == id } ?: WebSource(id, url, addedAt = System.currentTimeMillis()).also { store.save(current + it) }
        }
        return source
    }

    /** Changes a source only if it still exists (a Remove during a sync wins). */
    fun update(context: Context, id: String, change: (WebSource) -> WebSource): WebSource? {
        synchronized(lock) {
            val store = file(context)
            val current = store.all()
            val found = current.firstOrNull { it.id == id } ?: return null
            val updated = change(found)
            if (updated != found) launcherCueGate.webChanged(id)
            store.save(current.map { if (it.id == id) updated else it })
            if (AskEvidenceScope.web(found) != AskEvidenceScope.web(updated)) FocusRuntime.invalidateEvidence("messages")
            return updated
        }
    }

    /** Commit public rows under the same main-process source lock used by Unlink. */
    fun acceptPublicReader(context: Context, source: WebSource, reader: AuthoredConnector,
                           records: List<WebContextItem>): Boolean = synchronized(lock) {
        val current = get(context, source.id) ?: return false
        if (context.phoneLocked() || current.url != source.url || current.addedAt != source.addedAt ||
            reader.publicLinkedAt != current.addedAt || !ReaderBrowser.eligible(context, current) ||
            UiConfigStore.shared(context.filesDir).state.value.config.authoredConnectors[source.id] != reader) return false
        val diff = WebDiff.apply(ContextStore.webItems(context, source.id), records, System.currentTimeMillis())
        ContextStore.replaceWebItems(context, source.id, diff.items)
        true
    }

    /** Main-process write under the source lock so Unlink cannot leave items or index rows behind. */
    fun acceptVisibleSnapshot(context: Context, id: String, payload: String, readerRevision: String = "") {
        val config = kotlinx.coroutines.runBlocking { UiConfigStore.shared(context.filesDir).load().config }
        val update = synchronized(lock) {
            if (!webWatchUnlocked(context)) return
            val store = file(context)
            val sources = store.all()
            val source = sources.firstOrNull { it.id == id } ?: return
            val profile = WebSites.forUrl(context, source.url)
            if (readerRevision != MessageReaders.revision(MessageReaders.forSource(config, id, source.url))) return
            val page = WebWatchSnapshot.parse(profile, source.url, payload) ?: return
            val now = System.currentTimeMillis()
            val monthFirst = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT)
                .let { (it as? java.text.SimpleDateFormat)?.toPattern()?.firstOrNull(Char::isLetter)?.lowercaseChar() == 'm' }
            val fresh = WebLists.items(id, page.rows, source.url, now, java.time.ZoneId.systemDefault(), monthFirst, readerRevision)
            val before = ContextStore.webItems(context, id)
            // A visible snapshot only includes the currently rendered rows. Absence doesn't mark a chat as read.
            val diff = WebDiff.apply(before, fresh, now, keepMissing = true, clearMissingUnread = false)
            val changed = diff.added.size + diff.changed.size + diff.removed.size
            if (changed == 0 && source.messageReaderRevision == readerRevision && (fresh.isEmpty() || source.state == WebSourceState.SYNCED)) return
            launcherCueGate.webChanged(id)
            if (changed > 0) {
                ContextStore.replaceWebItems(context, id, diff.items)
                WebSourceIndex.apply(diff, { hit, ts -> SearchIndex.upsert(context, hit, ts) }, { SearchIndex.delete(context, it) })
            }
            val synced = source.copy(state = WebSourceState.SYNCED, title = profile.name.ifBlank { source.title }, items = diff.items.size,
                error = "", crashedAt = 0L, lastSyncAt = now, lastTriedAt = now, messageReaderRevision = readerRevision)
            store.save(sources.map { if (it.id == id) synced else it })
            if (WebMessages.listUrl(source.url)) FocusRuntime.invalidateEvidence("messages")
            MindSourceEvidence.website(source, synced, changed)
        }
        LumoBus.publish(WEB_SOURCES_EVENT, "count" to "1")
        if (update != null) {
            MindWork.enqueue(context, MindWorkContract.Event.SOURCES, configRevision(context))
            MindSourceEvidence.committed(context, MindSourceEvidence.Kind.WEBSITE, id, update)
        }
    }

    private fun configRevision(context: Context) = UiConfigStore.shared(context.filesDir).state.value.revision

    /** Remove: deletes the source, its items and its search rows; forgets its sign-in in the WebView profile. */
    fun remove(context: Context, id: String): Boolean {
        val source = get(context, id)
        val ok = synchronized(lock) {
            launcherCueGate.webChanged(id)
            WebPurge.run(id, items(context), file(context)) { SearchIndex.delete(context, it) }.also {
                if (source != null && WebMessages.listUrl(source.url)) FocusRuntime.invalidateEvidence("messages")
            }
        }
        source?.url?.let(WebUrls::origin)?.let { WebForget.request(context, it) }
        if (source != null) MindSourceEvidence.committed(context, MindSourceEvidence.Kind.WEBSITE, id, 0, removed = true)
        return ok
    }

    /**
     * One-time upgrade from the per-app connectors (off the main thread):
     * - the single "Website" setting becomes a Web source;
     * - the WhatsApp connector becomes the Web source of the site profile that `replaces` it (web.whatsapp.com).
     *   Its stored chats move to that source and its linked session stays: it lives in the same :connector_web
     *   WebView profile, which is never wiped here.
     * Gmail moves to an Email account separately (EmailAccounts.migrateOnce).
     */
    fun migrateOnce(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_MIGRATED, false) || !migrating.compareAndSet(false, true)) return
        try {
            val dir = dir(context)
            val settings = SettingsStore.readOrNull(context) ?: return
            if (settings.websiteUrl.isNotBlank()) {
                add(context, settings.websiteUrl)
                SettingsStore.write(context, settings.copy(websiteUrl = ""))
            }
            File(dir, "website.jsonl").delete()
            val legacyFile = File(dir, "${ConnectorIds.WHATSAPP}.jsonl")
            val wasSetUp = legacyFile.isFile ||
                File(dir, "connectors.json").takeIf { it.isFile }?.readText()?.contains("\"${ConnectorIds.WHATSAPP}\"") == true
            val replacement = WebSites.all(context).firstOrNull { it.replaces == ConnectorIds.WHATSAPP }
            if (wasSetUp && replacement != null) {
                val existing = all(context).firstOrNull { WebSites.match(listOf(replacement), it.url) == replacement }
                val source = existing ?: add(context, replacement.url)
                if (source != null) {
                    val moved = WebLegacy.convert(items(context).read(ConnectorIds.WHATSAPP), source.id, source.url)
                    if (moved.isNotEmpty() && items(context).read(source.id).isEmpty()) {
                        items(context).write(source.id, moved)
                        WebSourceIndex.apply(WebDiff.Result(moved, moved, emptyList(), emptyList()),
                            { hit, ts -> SearchIndex.upsert(context, hit, ts) }, { SearchIndex.delete(context, it) })
                        update(context, source.id) { it.copy(items = moved.size) }
                    }
                }
                items(context).delete(ConnectorIds.WHATSAPP)
            }
            prefs.edit().putBoolean(KEY_MIGRATED, true).commit()
        } finally {
            migrating.set(false)
        }
    }
}

/**
 * Sign-ins live only in the :connector_web WebView profile, so forgetting a site's cookies/storage must run in that
 * process. The main process queues origins here; the web process applies them before loading any page.
 */
internal object WebForget {
    private fun file(context: Context) = File(context.filesDir, "context/web/forget-origins.txt")

    fun request(context: Context, origin: String) = synchronized(this) {
        val f = file(context)
        f.parentFile?.mkdirs()
        f.appendText(origin.replace('\n', ' ') + "\n")
    }

    /** Called in :connector_web; returns and clears the queued origins. */
    fun take(context: Context): List<String> = synchronized(this) {
        val f = file(context)
        val origins = if (f.isFile) f.readLines().map(String::trim).filter { it.startsWith("https://") }.distinct() else emptyList()
        f.delete()
        origins
    }
}
