package com.sudhansh6.lumo

import java.time.ZoneId
import kotlinx.coroutines.CancellationException

/** In-memory provenance only. FocusFiles persists votes by stable ID, never these excerpts. */
internal data class FocusCitation(val item: AskEvidenceItem, val grant: AskEvidenceScope, val keptOnly: Boolean,
                                  val mailRevision: String? = null, val support: FocusCitation? = null, val aliases: List<String> = emptyList()) {
    /** A messages site's name comes from its sites.json profile. */
    private val site get() = WebMessages.messagesProfile(item.hit.path)?.name ?: "Web"
    val sourceLabel get() = when (item.source) { "notes" -> "Notes"; "email" -> "Email"; else -> "$site preview" }
    val action get() = when (item.source) {
        "notes" -> "Open in Notes"
        "email" -> "Review email"
        else -> "Open $site chat list"
    }
}

/** Adapter, not a second search: shared nominations and scoped canonical reads enter the ordinary Focus ranker. */
internal object FocusLocalEvidence {
    private fun scopes(store: AskEvidenceStore): List<AskEvidenceScope> = if (!store.unlocked()) emptyList() else
        listOf(AskEvidenceScope.notes) + store.accounts().mapNotNull(AskEvidenceScope::mail).sortedByDescending { it.synced }.take(8) +
            store.linkedWeb().mapNotNull(AskEvidenceScope::web).sortedByDescending { it.synced }.take(8)

    // A change outside the excerpt can change the mail understanding/OTP/bulk decision.
    private fun revision(m: EmailMessage) = MindLearning.digest("${m.subject.length}:${m.subject}${m.text}")

    private fun lookupQuery(title: String, aliases: List<String>): AskEvidenceQuery =
        if (FocusCollection.broadTitle(title)) AskEvidenceQuery("", "", aliases)
        else AskEvidenceQuery(title, FocusCollection.expand(title, emptyList()).phrase, aliases)

    private fun byId(hit: SearchHit, source: String) = AskEvidenceItem(source, hit.title.take(120), hit.body.take(205), hit.copy(body = hit.body.take(205)))

    suspend fun collect(store: AskEvidenceStore, title: String, kept: Set<String>, discover: Boolean,
                        classify: suspend (String, EmailMessage) -> String?, zone: ZoneId,
                        aliases: List<String> = emptyList(), onCoverage: (String) -> Unit = {}): List<FocusItem> {
        if (!discover && kept.none { AskEvidenceScope.notes.owns(it) || it.startsWith("email:") || it.startsWith("web:") }) return emptyList()
        val before = scopes(store)
        val phrase = FocusCollection.expand(title, emptyList()).phrase
        val names = FocusProfiles.bounded(aliases).map(FocusCollection::normalize)
            .filter { it.length >= 3 && FocusCollection.distinctiveAlias(it, phrase) }.take(4)
        val query = lookupQuery(title, names)
        // A broad Focus ("Work") discovers only from grounded Includes, not from matching its title.
        val nominees = if (discover && (!FocusCollection.broadTitle(title) || names.isNotEmpty())) AskEvidenceSearch.findForFocus(store, title, query).also {
            // Coverage is produced by the scoped lookup: fixed source labels, availability and sync times, never row text.
            onCoverage(it.coverage)
        }.items.associateBy { it.hit.id } else emptyMap()
        if (before.isEmpty()) return emptyList()
        val rows = mutableListOf<FocusItem>()
        val keptMail = kept.filterTo(hashSetOf()) { it.startsWith("email:") }
        for (scope in before) {
            if (!store.unlocked()) return emptyList()
            val selected = nominees.filterKeys(scope::owns)
            if (scope.source == "email") {
                // Keep the original Focus vote ID and full-message understanding gate. Never inspect an unselected folder.
                if (selected.isEmpty() && keptMail.isEmpty()) continue
                val folders = mutableMapOf<String, String>()
                for (m in store.messages(scope.owner).take(EmailRules.MAX_MESSAGES)) {
                    val prefix = folders.getOrPut(m.folder) { "email:${scope.owner}:${WebHash.short(m.folder)}:" }
                    val id = "$prefix${m.uid}"
                    if (!scope.owns(id)) continue
                    val pinned = keptMail.isNotEmpty() && FocusEvidence.mailId(scope.owner, m) in keptMail
                    val found = selected[id]?.takeUnless { pinned && it.supportingSource != null }
                    if (found == null && !pinned) continue
                    if (FocusEvidence.blockedMail(m)) continue
                    val row = FocusEvidence.mail(scope.owner, m, classify(scope.owner, m), zone, pinned) ?: continue
                    val item = found ?: byId(EmailRules.hit(scope.owner, m), scope.source)
                    rows += row.copy(title = item.title, text = item.excerpt, citation = FocusCitation(item, scope, found == null, revision(m), aliases = names))
                }
            } else {
                // A vote can outlive a lost bridge, never the kept record's own grant or canonical row.
                val discovered = selected.filterNot { (id, item) -> id in kept && item.supportingSource != null }
                val exact = kept.filterTo(linkedSetOf()) { scope.owns(it) && it !in discovered }
                val manual = store.rows(scope, exact).map { byId(it, scope.source) }
                for (item in discovered.values + manual) {
                    if (item.title.startsWith("[Test]", true) || item.excerpt.startsWith("[Test]", true) ||
                        NotificationContent.isOtpOrSecurityCode(item.title, item.excerpt)) continue
                    val kind = when (scope.source) {
                        "messages" -> FocusKind.MESSAGE
                        else -> if (SearchOpen.isPage(item.hit)) FocusKind.PAGE else FocusKind.NOTE
                    }
                    rows += FocusItem(item.hit.id, kind, item.title, item.excerpt, scope.source,
                        citation = FocusCitation(item, scope, item.hit.id !in discovered, aliases = names))
                }
            }
        }
        // Do not publish even a linked candidate if its supporting grant changed during mail screening.
        if (before.toSet() != scopes(store).toSet()) return emptyList()
        // Require a supporting row that also survived Focus screening, not a hidden OTP, fixture, or newsletter.
        if (rows.none { it.citation?.item?.supportingSource != null }) return rows
        val supports = rows.mapNotNull { it.citation }.filter { !it.keptOnly && it.item.supportingSource == null }
            .associateWith { ref -> query.match(ref.item.source, ref.item.hit)?.references.orEmpty().associateWith { ref.item.source } }
        return rows.mapNotNull { row ->
            val ref = row.citation ?: return@mapNotNull row
            val from = ref.item.supportingSource ?: return@mapNotNull row
            val support = supports.entries.firstOrNull { (candidate, refs) -> candidate.item.source == from &&
                query.match(ref.item.source, ref.item.hit, refs)?.item?.supportingSource == from }
            support?.let { row.copy(citation = ref.copy(support = it.key)) }
        }
    }

    /** A kept ID can outlive the title or the search window. It is not permission to open stale content. */
    suspend fun resolve(store: AskEvidenceStore, title: String, ref: FocusCitation): SearchHit? = try {
        verified(store, title, ref)
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

    private suspend fun verified(store: AskEvidenceStore, title: String, ref: FocusCitation): SearchHit? {
        if (ref.grant !in scopes(store)) return null
        val item = ref.item
        if (item.supportingSource != null) {
            val support = ref.support?.takeIf { it.item.source == item.supportingSource && it.item.supportingSource == null } ?: return null
            if (verified(store, title, support) == null) return null
        }
        val fresh = if (!ref.keptOnly) AskEvidenceSearch.resolve(store, title, item,
            lookupQuery(title, ref.aliases)) else
            store.rows(ref.grant, setOf(item.hit.id)).singleOrNull()?.let { byId(it, item.source) }?.takeIf { it == item }?.hit
        if (fresh == null) return null
        if (item.source == "email") {
            val uid = fresh.id.substringAfterLast(':').toLongOrNull() ?: return null
            val message = store.messages(ref.grant.owner).firstOrNull { it.uid == uid && EmailRules.indexId(ref.grant.owner, it) == fresh.id } ?: return null
            if (revision(message) != ref.mailRevision) return null
        }
        val live = scopes(store)
        return fresh.takeIf { ref.grant in live && (ref.support == null || ref.support.grant in live) }
    }
}
