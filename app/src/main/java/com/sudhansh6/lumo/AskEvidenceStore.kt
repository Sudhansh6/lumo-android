package com.sudhansh6.lumo

import android.content.Context
import java.time.LocalDate

/** Short-lived per lookup. The index can nominate IDs, never grant access or supply display text. */
internal interface AskEvidenceStore {
    fun unlocked(): Boolean
    fun accounts(): List<EmailAccount>
    fun linkedWeb(): List<WebSource>
    fun ids(source: String, prefixes: List<String>, query: String?, limit: Int): List<String>
    fun meaningEnabled(): Boolean
    fun note(id: String): SearchHit?
    fun messages(account: String): List<EmailMessage>
    fun previews(owner: String): List<WebContextItem>
    suspend fun meaning(topic: String, ids: Set<String>): Map<String, Float>
}

internal class PhoneAskEvidenceStore(private val app: Context) : AskEvidenceStore {
    override fun unlocked() = FocusRuntime.unlocked(app)
    override fun accounts() = EmailAccounts.all(app)
    override fun linkedWeb() = WebSources.all(app)
    override fun meaningEnabled() = SettingsStore.read(app).embeddingsEnabled
    override fun ids(source: String, prefixes: List<String>, query: String?, limit: Int) =
        SearchIndex.evidenceIds(app, source, prefixes, query, limit)
    override fun messages(account: String) = EmailAccounts.messages(app, account)
    override fun previews(owner: String) = ContextStore.webItems(app, owner)

    private val days by lazy { NoteStore.existingJournal(app)?.sections.orEmpty().associateBy { it.date } }

    // Do not trust stale FTS text, even for a local-only Note. Only open the two canonical text-note shapes.
    override fun note(id: String): SearchHit? = when {
        // A saved Ask citation is a snapshot, not independent evidence or a grant to its original source.
        id.startsWith("page:") -> NoteStore.page(app, id.removePrefix("page:"))?.takeIf { id == "page:${it.id}" && it.source != "ask" }?.let {
            SearchHit(id, NoteText.inline(it.title), NotePageFormat.searchText(it.body), "notes", "pages/${it.id}.md")
        }
        id.startsWith("note:journal-") -> {
            val day = runCatching { LocalDate.parse(id.removePrefix("note:journal-")) }.getOrNull()
            day?.let(days::get)?.let {
                SearchHit(id, "Journal · $day", NoteText.plain(it.body), "notes", "pages/journal.md")
            }
        }
        else -> null
    }

    // Reuse the existing, optional on-device encoder and vectors. Only score bounded, authorized candidates.
    override suspend fun meaning(topic: String, ids: Set<String>): Map<String, Float> {
        if (ids.isEmpty() || !meaningEnabled()) return emptyMap()
        val vector = SearchMeaning.encode(app, topic)
        return SearchIndex.semanticSearch(app, vector, limit = ids.size, onlyIds = ids,
            sources = setOf("notes", EmailRules.SOURCE, WebSourceIndex.SOURCE)).mapNotNull { hit ->
            hit.semanticScore?.takeIf(Float::isFinite)?.let { hit.id to it }
        }.toMap()
    }
}

/** Scope is a current local grant, not a cloud-consent bit or a cached search kind. */
internal data class AskEvidenceScope(
    val source: String, val owner: String, val since: Long, val synced: Long, val prefixes: List<String>,
) {
    val indexSource get() = if (source == "messages") WebSourceIndex.SOURCE else source
    fun owns(id: String) = prefixes.any(id::startsWith)

    companion object {
        val notes = AskEvidenceScope("notes", "", 0, 0, listOf("page:", "note:journal-"))
        fun mail(a: EmailAccount): AskEvidenceScope? {
            if (a.state != EmailState.SYNCED || a.lastSyncAt <= 0 || !EmailIds.isSafe(a.id) || a.id != EmailIds.forEmail(a.email)) return null
            val prefixes = a.folders.map { it.name }.filter(String::isNotBlank).distinct().take(MAX_FOLDERS)
                .map { "email:${a.id}:${WebHash.short(it)}:" }
            return if (prefixes.isEmpty()) null else AskEvidenceScope("email", a.id, a.addedAt, a.lastSyncAt, prefixes)
        }
        const val MAX_FOLDERS = 64
        fun web(w: WebSource): AskEvidenceScope? = if (WebMessages.authorized(w) && WebMessages.listUrl(w.url))
            AskEvidenceScope("messages", w.id, w.addedAt, w.lastSyncAt, listOf("web:${w.id}:")) else null
    }
}

/** One canonical read per nominated account per pass. Never retain entire mailboxes across accounts. */
internal fun AskEvidenceStore.rows(scope: AskEvidenceScope, ids: Set<String>): List<SearchHit> {
    val owned = ids.filterTo(linkedSetOf(), scope::owns)
    if (owned.isEmpty()) return emptyList()
    return when (scope.source) {
        "notes" -> owned.mapNotNull { id -> note(id)?.takeIf { it.id == id && it.source == "notes" } }
        "email" -> {
            val hashes = mutableMapOf<String, String>()
            messages(scope.owner).asSequence().take(EmailRules.MAX_MESSAGES).filter { msg ->
                val folder = hashes.getOrPut(msg.folder) { WebHash.short(msg.folder) }
                "email:${scope.owner}:$folder:${msg.uid}" in owned
            }.map { EmailRules.hit(scope.owner, it) }.toList()
        }
        "messages" -> previews(scope.owner).asSequence().take(WebContextWriter.MAX_ITEMS).filter {
            it.source == scope.owner && WebMessages.listUrl(it.url) && it.listScope == ChatListScope.ACTIVE &&
                it.from.isNotBlank() && it.preview.isNotBlank() && it.thread == WebLists.thread(it.from)
        }.map(WebSourceIndex::hit).filter { it.id in owned }.toList()
        else -> emptyList()
    }
}
