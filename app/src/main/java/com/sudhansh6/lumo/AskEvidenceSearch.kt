package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal data class AskEvidenceResult(val topic: String, val items: List<AskEvidenceItem>, val coverage: String)
internal data class AskEvidenceItem(
    val source: String, val title: String, val excerpt: String, val hit: SearchHit,
    /** For tap-time revalidation of a one-hop reference without widening the user's source selection. */
    val supportingSource: String? = null,
)

/** A read-only local tool. It has no provider, sync, feedback logging, queue, or persisted answer path. */
internal object AskEvidenceSearch {
    private val supported = linkedSetOf("notes", "email", "messages")
    private const val OWNERS = 8
    private const val PER_QUERY = 12
    private const val PER_SOURCE = 4

    suspend fun find(context: Context, topic: String, sources: Set<String> = setOf("notes", "email", "messages")): AskEvidenceResult =
        withContext(Dispatchers.IO) { find(PhoneAskEvidenceStore(context.applicationContext), topic, sources) }

    suspend fun resolve(context: Context, topic: String, item: AskEvidenceItem): SearchHit? =
        withContext(Dispatchers.IO) { resolve(PhoneAskEvidenceStore(context.applicationContext), topic, item) }

    internal suspend fun resolve(store: AskEvidenceStore, topic: String, item: AskEvidenceItem,
                                 query: AskEvidenceQuery = AskEvidenceQuery(topic)): SearchHit? {
        if (item.source !in supported || item.hit.id.isBlank()) return null
        // Rehydrate from canonical rows. No caller-provided path, label, or body is ever launched.
        val sources = setOfNotNull(item.source, item.supportingSource)
        val fresh = lookup(store, topic, sources, targetId = item.hit.id, query = query).items.singleOrNull() ?: return null
        return fresh.hit.takeIf { fresh.source == item.source && fresh.supportingSource == item.supportingSource &&
            fresh.hit.id == item.hit.id && fresh.hit.source == item.hit.source &&
            fresh.hit.path == item.hit.path && fresh.title == item.title && fresh.excerpt == item.excerpt }
    }

    internal suspend fun find(store: AskEvidenceStore, topic: String, sources: Set<String> = supported): AskEvidenceResult =
        lookup(store, topic, sources, targetId = null)

    // Focus screens canonical nominees again (notably mail); Ask's four-row presentation budget is not its recall budget.
    internal suspend fun findForFocus(store: AskEvidenceStore, topic: String, query: AskEvidenceQuery): AskEvidenceResult =
        lookup(store, topic, supported, targetId = null, query = query, perSource = PER_QUERY)

    private data class Access(val scopes: List<AskEvidenceScope>, val partial: Set<String>)
    private inline fun <T> attempt(onFailure: () -> T, read: () -> T): T = try { read() }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { onFailure() }

    private fun grants(store: AskEvidenceStore, sources: Set<String>): Access {
        if (!attempt({ false }, store::unlocked)) return Access(emptyList(), sources)
        val partial = mutableSetOf<String>()
        val scopes = buildList {
            if ("notes" in sources) add(AskEvidenceScope.notes)
            if ("email" in sources) {
                val all = attempt({ emptyList() }) { store.accounts() }
                val allowed = all.mapNotNull(AskEvidenceScope::mail).sortedByDescending { it.synced }.take(OWNERS)
                if (allowed.isEmpty() || allowed.size != all.size || all.any { it.folders.size > AskEvidenceScope.MAX_FOLDERS }) partial += "email"
                addAll(allowed)
            }
            if ("messages" in sources) {
                val all = attempt({ emptyList() }) { store.linkedWeb() }.filter { WebMessages.listUrl(it.url) }
                val allowed = all.mapNotNull(AskEvidenceScope::web).sortedByDescending { it.synced }.take(OWNERS)
                if (allowed.isEmpty() || allowed.size != all.size) partial += "messages"
                addAll(allowed)
            }
        }
        return Access(scopes, partial)
    }

    private suspend fun lookup(store: AskEvidenceStore, raw: String, requested: Set<String>, targetId: String?,
                               query: AskEvidenceQuery = AskEvidenceQuery(raw.trim()), perSource: Int = PER_SOURCE): AskEvidenceResult {
        val topic = raw.trim().take(240)
        val sources = supported intersect requested
        if (sources.isEmpty()) return AskEvidenceResult(topic, emptyList(), "No supported sources selected.")
        if (query.queries.isEmpty()) return AskEvidenceResult(topic, emptyList(), "Name a place, person, or topic to look for on this phone.")
        val before = grants(store, sources)
        val partial = before.partial.toMutableSet()
        val matches = linkedMapOf<String, Pair<AskEvidenceScope, AskEvidenceQuery.Match>>()
        fun admit(scope: AskEvidenceScope, ids: Set<String>, bridges: Map<String, String>) {
            val hits = attempt({ partial += scope.source; emptyList() }) { store.rows(scope, ids - matches.keys) }
            for (hit in hits) {
                val match = query.match(scope.source, hit, bridges) ?: continue
                matches[hit.id] = scope to match
            }
        }
        fun collect(terms: List<String>, bridges: Map<String, String>) {
            for (scope in before.scopes) {
                val ids = linkedSetOf<String>()
                for (term in terms) {
                    if (bridges[term] == scope.source) continue
                    ids += attempt({ partial += scope.source; emptyList() }) {
                        store.ids(scope.indexSource, scope.prefixes, term, PER_QUERY).take(PER_QUERY)
                    }
                }
                targetId?.takeIf(scope::owns)?.let(ids::add)
                admit(scope, ids, bridges)
            }
        }
        collect(query.queries, emptyMap())
        // No full vector scan on the phone. Score recent scoped IDs plus lexical nominees in one local pass.
        // The same canonical match is required even if a vector ranks an unrelated itinerary first.
        val meaning = if (before.scopes.isEmpty() || !attempt({ false }, store::meaningEnabled)) emptyMap() else attempt({ emptyMap() }) {
            val recent = before.scopes.associateWith { scope ->
                store.ids(scope.indexSource, scope.prefixes, null, PER_QUERY).take(PER_QUERY).filter(scope::owns)
            }
            val scores = store.meaning(topic, (recent.values.flatten() + matches.keys.take(96)).toSet())
            for ((scope, ids) in recent) {
                admit(scope, ids.filter { (scores[it] ?: 0f) >= .55f }.sortedByDescending { scores[it] }.take(6).toSet(), emptyMap())
            }
            scores
        }
        // Non-recursive: only an explicitly labelled, distinctive reference from a direct hit can bridge sources.
        val refs = linkedMapOf<String, String>()
        matches.values.sortedByDescending { it.second.score }.forEach { (_, match) ->
            match.references.forEach { ref -> if (refs.size < 3) refs.putIfAbsent(ref, match.item.source) }
        }
        if (refs.isNotEmpty() && sources.size > 1) collect(refs.keys.toList(), refs)

        // Grant changes win even mid-query. If a supporting source disappeared, its bridge cannot survive either.
        val after = grants(store, sources)
        partial += after.partial
        val live = before.scopes.intersect(after.scopes.toSet())
        (before.scopes + after.scopes).filterNot { it in live }.forEach { partial += it.source }
        val approved = matches.values.filter { it.first in live }.map { it.second }
        val liveRefs = approved.filter { it.item.supportingSource == null }.flatMap { m -> m.references.map { it to m.item.source } }.toSet()
        val ranked = approved.filter { m ->
            val from = m.item.supportingSource
            from == null || query.match(m.item.source, m.item.hit, refs.filter { (ref, owner) -> owner == from && (ref to owner) in liveRefs }) != null
        }.sortedByDescending { m -> m.score + (meaning[m.item.hit.id] ?: 0f).coerceIn(0f, 1f) * 8 }
        val bySource = ranked.map { it.item }.groupBy { it.source }
        val seen = hashSetOf<String>()
        val items = if (targetId != null) ranked.map { it.item }.filter { it.hit.id == targetId } else buildList {
            // Round-robin among sources, so one busy mailbox cannot consume a whole card.
            val queues = sources.map { bySource[it].orEmpty().iterator() }
            repeat(perSource) {
                for (queue in queues) while (queue.hasNext()) {
                    val item = queue.next()
                    if (seen.add("${item.title}\n${item.excerpt}".lowercase(Locale.ROOT))) { add(item); break }
                }
            }
        }
        val status = sources.joinToString(" · ") { source ->
            val name = when (source) { "notes" -> "Notes"; "email" -> "Email"; else -> "Chat-list previews" }
            val grants = live.filter { it.source == source }
            val whenSynced = grants.map { it.synced }.filter { it > 0 }.minOrNull()?.let {
                val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
                if (grants.size == 1) ", last sync $time" else ", oldest sync $time"
            }.orEmpty()
            val state = when {
                grants.isEmpty() -> "unavailable"
                source in partial -> "partly searched"
                bySource[source].isNullOrEmpty() -> "no match"
                else -> "matched"
            }
            "$name: $state$whenSynced"
        }
        val coverage = (if (items.isEmpty()) "No matching local evidence. " else "") +
            (if (partial.isNotEmpty()) "Partial coverage. " else "") + status +
            (if ("messages" in sources) ". Chat-list previews only, not message history." else ".")
        return AskEvidenceResult(topic, items, coverage)
    }
}
