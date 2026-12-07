package com.sudhansh6.lumo

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/*
 * Two-way Notion sync of Notes pages over the official API (NotionApi.kt), pure and JVM-tested. Notion has no
 * webhook to a phone, so a run polls Notion's pages edited since the cursor, adds Lumo pages edited since their
 * last sync, and merges each page per block (NotionMerge). Lumo page ids are the import's p-<notion id>, so the
 * old import is the starting point for the roots the user explicitly selects.
 * Saved state is ids, hashes, times and error causes; never note text. Nothing here reaches an AI provider.
 */

@Serializable
data class NotionPageState(
    val notionId: String,
    val lumoId: String,
    val parentNotion: String? = null,
    val titleHash: String = "",
    val bodyHash: String = "",
    val lastEdited: String = "",
    val base: List<NotionBase> = emptyList(),
    val error: String? = null,
)

@Serializable
data class NotionSyncState(
    /** Notion's newest last_edited_time already synced; the next poll asks from a little before it. */
    val cursor: String? = null,
    val pages: List<NotionPageState> = emptyList(),
    val lastSuccess: Long = 0,
    val lastAttempt: Long = 0,
    /** The real cause of the last failed run, in plain words (Notion's message, the network error); null when fine. */
    val lastError: String? = null,
    val pending: Int = 0,
    val conflicts: Int = 0,
    val workspace: String? = null,
    /** Empty for old installs and new links: nothing syncs until the user chooses spaces. */
    val spaceRoots: Set<String> = emptySet(),
    /** Version 1 rebuilds parent links for imports created before tree discovery. */
    val hierarchyVersion: Int = 0,
) {
    internal fun withSpaceRoots(roots: Set<String>): NotionSyncState = if (roots == spaceRoots) this
        else copy(spaceRoots = roots, cursor = null, lastError = null, pending = 0, conflicts = 0)
}

/** Notion as the engine sees it: NotionClient in the app, a fake in tests. */
interface NotionRemote : NotionWriter {
    /** Pages shared with the integration edited at or after [since] (all when null), newest first. */
    fun changed(since: String?): List<JsonObject>
    /** The page, or null when it is gone (deleted, archived, unshared). */
    fun page(id: String): JsonObject?
    /** A page's blocks with the children Lumo shows (NotionBlocks.withChildren). */
    fun blocks(pageId: String): List<NotionNode>
    fun createPage(parentId: String, title: String): String
    fun rename(id: String, title: String)
    /** Copies an image or file block to the phone; its `media/notion/…` path, or null. */
    fun media(node: NotionNode): String?
}

/** Lumo's pages as the engine sees them. */
interface LumoPages {
    fun all(): List<NotePage>
    /** Compare the whole page under the editor's lock, then save/index it as synced; false means retry. */
    fun save(page: NotePage, expected: NotePage?): Boolean
    fun edited(id: String): Boolean
    /** Compare the snapshot, write repaired pages before retiring duplicates, and keep import/edit markers. */
    fun repair(before: List<NotePage>, after: List<NotePage>): Boolean
}

/** A run's outcome for status and scheduling: counts only. */
data class NotionRunReport(val pagesSynced: Int, val written: Int, val pending: Int, val conflicts: Int, val error: String?, val finished: Boolean)

class NotionSyncEngine(
    private val remote: NotionRemote,
    private val pages: LumoPages,
    private val now: () -> Long = System::currentTimeMillis,
    private val budgetMs: Long = 8 * 60_000L,
    /** Pages open on screen: merged after they close (their editor holds text the store doesn't have yet). */
    private val skip: () -> Set<String> = { emptySet() },
) {
    fun run(state: NotionSyncState): Pair<NotionSyncState, NotionRunReport> {
        val started = now()
        if (state.spaceRoots.isEmpty()) return state to NotionRunReport(0, 0, 0, 0, null, true)
        val lumo = pages.all().associateBy { it.id }.toMutableMap()
        val open = skip()
        val identities = state.pages.groupBy { NotionIds.hex(it.notionId) }
            .mapValues { (_, entries) -> entries.mapTo(mutableSetOf()) { it.lumoId } }.toMutableMap()
        lumo.values.filter { it.source == "notion" || it.source == "import" }.forEach { page ->
            NotionIds.fromLumo(page.id)?.let { identities.getOrPut(it) { mutableSetOf() } += page.id }
        }
        fun keeper(id: String): String = identities[id].orEmpty().mapNotNull(lumo::get)
            .sortedWith(compareByDescending<NotePage> { pages.edited(it.id) }.thenByDescending { it.updatedAt }.thenBy { it.id })
            .firstOrNull()?.id ?: NotionIds.lumoPage(id)
        val byNotion = LinkedHashMap<String, NotionPageState>()
        state.pages.groupBy { NotionIds.hex(it.notionId) }.forEach { (id, entries) ->
            val keep = keeper(id)
            byNotion[id] = entries.firstOrNull { it.lumoId == keep } ?: NotionPageState(entries.first().notionId, keep, entries.first().parentNotion)
        }
        fun byLumo(id: String) = byNotion.values.firstOrNull { it.lumoId == id }
        fun out() = now() - started > budgetMs
        var roots = state.spaceRoots.mapTo(hashSetOf(), NotionIds::hex)
        val fullTree = state.hierarchyVersion < 1 || state.cursor == null
        var written = 0
        var pending = 0
        val synced = hashSetOf<String>()
        var error: String? = null
        var fatal = false

        fun fail(cause: Throwable): String {
            val reason = (cause as? NotionException)?.reason ?: "Network: ${cause.message ?: cause.javaClass.simpleName}"
            if (cause !is NotionException || cause.status == 0 || cause.status == 401 || cause.status == 403 || cause.status == 429 || cause.status >= 500) fatal = true
            return reason
        }

        // 1. What changed in Notion. A failure here stops the run (nothing to merge against).
        val changed = try { remote.changed(if (fullTree) null else state.cursor?.let(::margin)) } catch (cause: Exception) {
            val reason = fail(cause)
            return state.copy(lastAttempt = started, lastError = reason) to NotionRunReport(0, 0, state.pending, state.conflicts, reason, false)
        }
        val live = changed.filterNot { it.bool("archived") || it.bool("in_trash") }
        val remoteById = live.mapNotNull { page -> page.str("id")?.let { NotionIds.hex(it) to page } }.toMap().toMutableMap()
        val removed = changed.filter { it.bool("archived") || it.bool("in_trash") }
            .mapNotNullTo(hashSetOf()) { it.str("id")?.let(NotionIds::hex) }
        removed.forEach(byNotion::remove)
        // Determine scope from metadata before reading a body or writing either service. A formerly mapped
        // page stays in Notes after deselection but cannot authorize a sync outside the selected tree.
        val parents = byNotion.mapValues { it.value.parentNotion?.let(NotionIds::hex) }.toMutableMap()
        remoteById.forEach { (id, page) ->
            // A block parent names a toggle/list, not its owning page. Keep the known page owner until
            // child_page discovery supplies it; a real workspace parent, however, clears an old parent.
            if (page.obj("parent")?.str("type") != "block_id") parents[id] = parentOf(page)?.let(NotionIds::hex)
        }
        fun depthInScope(id: String): Int? {
            var next = id
            val seen = hashSetOf<String>()
            while (next !in removed && seen.add(next)) {
                if (next in roots) return seen.size - 1
                next = parents[next] ?: return null
            }
            return null
        }
        // Search is a flat, incremental index, not a tree. Walk child_page blocks of changed/imported
        // pages too: descendants need not be returned by search, and a block parent may be a toggle.
        val fetched = mutableMapOf<String, List<NotionNode>>()
        val failed = hashSetOf<String>()
        val queue = ArrayDeque<String>()
        if (fullTree) queue.addAll(roots)
        parents.keys.filterTo(queue) { id ->
            val st = byNotion[id]
            val page = st?.let { lumo[it.lumoId] }
            depthInScope(id) != null && (fullTree || id in remoteById || st == null || st.bodyHash.isEmpty() ||
                page == null || NotionMerge.hash(page.body) != st.bodyHash || NotionMerge.hash(page.title) != st.titleHash)
        }
        val visited = hashSetOf<String>()
        var discoveryDone = true
        while (queue.isNotEmpty()) {
            val key = queue.removeFirst()
            if (!visited.add(key) || key in removed) continue
            if (out() || fatal) { pending++; discoveryDone = false; continue }
            try {
                val metadata = remoteById[key] ?: remote.page(byNotion[key]?.notionId ?: NotionIds.dashed(key))
                if (metadata == null || metadata.bool("archived") || metadata.bool("in_trash")) {
                    removed += key; byNotion.remove(key); continue
                }
                remoteById[key] = metadata
                if (metadata.obj("parent")?.str("type") != "block_id") parents[key] = parentOf(metadata)?.let(NotionIds::hex)
                if (depthInScope(key) == null) continue
                val nodes = remote.blocks(metadata.str("id")!!)
                fetched[key] = nodes
                fun discover(children: List<NotionNode>) {
                    children.forEach { node ->
                        if (node.type == "child_page") {
                            val id = NotionIds.hex(node.id)
                            val listed = remoteById[id]
                            parents[id] = if (listed != null && listed.obj("parent")?.str("type") != "block_id")
                                parentOf(listed)?.let(NotionIds::hex) else key
                            if (fullTree || id in remoteById || byNotion[id]?.bodyHash.isNullOrEmpty()) queue.addLast(id)
                        } else discover(node.children)
                    }
                }
                discover(nodes)
            } catch (cause: Exception) {
                error = fail(cause); pending++; discoveryDone = false; failed += key
            }
        }
        // A selected descendant is already included by its selected ancestor; never create a second space.
        roots = rootSelection(roots, parents).toHashSet()
        val scoped = parents.keys.mapNotNull { id -> depthInScope(id)?.let { id to it } }.toMap().toMutableMap()
        // Persist moves out of scope too; an old mapping must not authorize later phone writes there.
        byNotion.replaceAll { key, st -> st.copy(parentNotion = parents[key]) }
        val titles = HashMap<String, String>()
        for (key in scoped.keys) {
            val metadata = remoteById[key]
            metadata?.let { titles[key] = title(it) }
            byNotion[key] = byNotion[key] ?: metadata?.str("id")?.let { NotionPageState(it, keeper(key), parents[key]) } ?: continue
        }
        // Repair by identity, not title. Retire only duplicate ids after their unique writing and every
        // parent/link reference have been moved. The store compares the snapshot under the editor's lock.
        val aliases = scoped.keys.filter { it in byNotion }.flatMap { key -> identities[key].orEmpty().filter { it != byNotion[key]?.lumoId }
            .map { it to byNotion.getValue(key).lumoId } }.toMap()
        val before = lumo.values.toList()
        val repaired = before.filterNot { it.id in aliases }.associateBy { it.id }.toMutableMap()
        aliases.forEach { (old, keep) ->
            val duplicate = lumo[old] ?: return@forEach
            val target = repaired.getValue(keep)
            val remaining = NotionBlocks.segments(target.body).groupingBy { it }.eachCount().toMutableMap()
            val extra = NotionBlocks.segments(duplicate.body).filter { md ->
                val count = remaining[md] ?: 0
                if (count == 0) true else { remaining[md] = count - 1; false }
            }
            val heading = listOf("# ${duplicate.title}").takeIf { pages.edited(old) && duplicate.title != target.title }.orEmpty()
            if (extra.isNotEmpty() || heading.isNotEmpty()) repaired[keep] = target.copy(body = appendedNoteBody(target.body, (heading + extra).joinToString("\n") + "\n"))
        }
        repaired.values.toList().forEach { page ->
            var body = page.body
            aliases.forEach { (old, keep) ->
                val target = Regex("(\\((?:lumo-page:|lumo://page/))${Regex.escape(old)}(?=[?#/)])")
                body = target.replace(body) { it.groupValues[1] + keep }
            }
            repaired[page.id] = page.copy(parent = aliases[page.parent] ?: page.parent, space = aliases[page.space] ?: page.space, body = body)
        }
        for ((key, _) in scoped.entries.sortedBy { it.value }) {
            val st = byNotion[key] ?: continue
            val page = repaired[st.lumoId] ?: continue
            val parent = if (key in roots) null else parents[key]?.let { byNotion[it]?.lumoId }
            var root = key
            while (root !in roots) root = parents.getValue(root)!!
            val space = byNotion[root]?.lumoId ?: continue
            repaired[page.id] = page.copy(parent = parent, space = space)
        }
        // Lumo-authored descendants move with their imported parent, without becoming new spaces.
        for (pass in 0 until repaired.size) {
            var moved = false
            repaired.values.toList().forEach { page ->
                val space = page.parent?.let { repaired[it]?.space }
                if (space != null && page.space != space) { repaired[page.id] = page.copy(space = space); moved = true }
            }
            if (!moved) break
        }
        val touched = (before.map { it.id } + repaired.keys).filter { lumo[it] != repaired[it] }.toSet()
        if (touched.isNotEmpty()) {
            if (touched.any(open::contains) || !pages.repair(before, repaired.values.toList())) {
                return state.copy(lastAttempt = started, pending = pending + 1, lastError = error) to NotionRunReport(0, 0, pending + 1, state.conflicts, error, false)
            }
            lumo.clear(); lumo.putAll(repaired)
            synced += touched // Retired duplicates also invalidate Notes navigation.
        }

        val ctx = NotionContext(
            title = { titles[NotionIds.hex(it)] ?: byNotion[NotionIds.hex(it)]?.let { s -> lumo[s.lumoId]?.title } },
            lumoId = { byNotion[NotionIds.hex(it)]?.lumoId ?: NotionIds.lumoPage(it) },
            notionId = { byLumo(it)?.notionId },
            media = remote::media,
        )

        // 2. Pages made on the phone under a synced page go to Notion first (parents before children).
        val made = lumo.values.filter { it.source == null && byLumo(it.id) == null && it.parent != null }
            .sortedBy { depth(it, lumo) }
        for (page in made) {
            val parent = byLumo(page.parent!!) ?: continue
            val parentDepth = scoped[NotionIds.hex(parent.notionId)] ?: continue
            if (out() || fatal) { pending++; continue }
            try {
                val id = remote.createPage(parent.notionId, page.title.ifBlank { "Untitled" })
                written++
                fetched.remove(NotionIds.hex(parent.notionId)) // Creating a page adds its child_page block.
                byNotion[NotionIds.hex(id)] = NotionPageState(id, page.id, parent.notionId, titleHash = NotionMerge.hash(page.title))
                scoped[NotionIds.hex(id)] = parentDepth + 1
                titles[NotionIds.hex(id)] = page.title
            } catch (cause: Exception) { error = fail(cause); pending++ }
        }

        // 3. Merge every page Notion or the phone changed, parents first.
        val dirty = byNotion.values.filter { st ->
            val key = NotionIds.hex(st.notionId)
            val page = lumo[st.lumoId]
            key in scoped && (key in remoteById || st.bodyHash.isEmpty() ||
                (page != null && (NotionMerge.hash(page.body) != st.bodyHash || NotionMerge.hash(page.title) != st.titleHash)))
        }.sortedBy { st -> scoped.getValue(NotionIds.hex(st.notionId)) }
        var allRemoteDone = discoveryDone
        for (st in dirty) {
            val key = NotionIds.hex(st.notionId)
            if (key in failed) continue
            if (out() || fatal || st.lumoId in open) { pending++; allRemoteDone = false; continue }
            try {
                val parent = if (key in roots) null else st.parentNotion?.let { byNotion[NotionIds.hex(it)]?.lumoId }
                if (key !in roots && (parent == null || parent !in lumo)) {
                    pending++; allRemoteDone = false; continue
                }
                val result = syncPage(st, remoteById[key], lumo, ctx, parent, fetched[key])
                if (result == null) { byNotion.remove(key); continue }
                byNotion[key] = result.first
                written += result.second.written
                pending += result.second.pending
                result.second.error?.let { error = fail(it); if (key in remoteById) allRemoteDone = false }
                synced += st.lumoId
            } catch (cause: Exception) {
                val reason = fail(cause)
                error = reason
                byNotion[key] = st.copy(error = reason)
                pending++
                if (key in remoteById) allRemoteDone = false
            }
        }

        val newest = live.mapNotNull { it.str("last_edited_time") }.maxOrNull()
        val cursor = if (allRemoteDone && !fatal && newest != null) maxOf(newest, state.cursor.orEmpty()) else state.cursor
        val activeLumo = scoped.keys.mapNotNullTo(hashSetOf()) { byNotion[it]?.lumoId }
        val conflicts = lumo.values.filter { it.id in activeLumo }.sumOf { p -> p.body.lineSequence().count { it.startsWith(NotionMerge.CONFLICT_PREFIX) } }
        val finished = pending == 0 && error == null
        val next = state.copy(
            cursor = cursor,
            pages = byNotion.values.toList(),
            lastAttempt = started,
            lastSuccess = if (error == null) now() else state.lastSuccess,
            lastError = error,
            pending = pending,
            conflicts = conflicts,
            spaceRoots = roots,
            hierarchyVersion = if (allRemoteDone) 1 else state.hierarchyVersion,
        )
        return next to NotionRunReport(synced.size, written, pending, conflicts, error, finished)
    }

    /** One page: merge, push, write Lumo. Null when the page is gone from Notion (it stops syncing; Lumo keeps it). */
    private fun syncPage(
        st: NotionPageState, listed: JsonObject?, lumo: MutableMap<String, NotePage>, ctx: NotionContext, parentLumo: String?,
        fetched: List<NotionNode>?,
    ): Pair<NotionPageState, PushOutcome>? {
        val notionPage = listed ?: try { remote.page(st.notionId) } catch (e: NotionException) { if (e.status == 404) null else throw e } ?: return null
        if (notionPage.bool("archived") || notionPage.bool("in_trash")) return null
        val notionTitle = title(notionPage)
        val items = NotionBlocks.render(fetched ?: remote.blocks(st.notionId), ctx)
        val existing = lumo[st.lumoId]
        if (existing == null) {
            // New in Notion (or never imported): it comes down whole, under its parent when Lumo has it.
            val body = items.joinToString("\n") { it.md }.let { if (it.isEmpty()) "" else it + "\n" }
            val siblings = lumo.values.filter { it.parent == parentLumo }
            val page = NotePage(
                id = st.lumoId, title = notionTitle, parent = parentLumo, order = (siblings.maxOfOrNull { it.order } ?: -1) + 1,
                space = parentLumo?.let { lumo[it]?.space } ?: st.lumoId, body = body, updatedAt = now(),
                source = "notion", privacy = NotePageFormat.PRIVACY_LOCAL,
            )
            if (!pages.save(page, null)) return st to PushOutcome(st.base, 0, 1, null)
            lumo[page.id] = page
            val base = items.map { NotionBase(it.id, NotionMerge.hash(it.md), it.type, it.readOnly) }
            return st.copy(titleHash = NotionMerge.hash(notionTitle), bodyHash = NotionMerge.hash(body), lastEdited = notionPage.str("last_edited_time").orEmpty(),
                base = base, error = null) to PushOutcome(base, 0, 0, null)
        }

        val segments = NotionBlocks.segments(existing.body).map { LumoSegment(it, localOnly = !NotionBlocks.pushable(it, ctx)) }
        val merged = NotionMerge.merge(st.base, items, segments)
        val outcome = NotionPush(remote, ctx).apply(st.notionId, merged)

        // A phone rename wins, including during migration. Keep a concurrent Notion title as a note.
        val firstSync = st.titleHash.isEmpty()
        val lumoRenamed = if (firstSync) pages.edited(existing.id) else NotionMerge.hash(existing.title) != st.titleHash
        val notionRenamed = !firstSync && NotionMerge.hash(notionTitle) != st.titleHash
        var mds = merged.mds
        var renameError: Throwable? = null
        val title = if (lumoRenamed) {
            if (notionTitle != existing.title) {
                if (outcome.error == null) try { remote.rename(st.notionId, existing.title) } catch (e: Exception) { renameError = e }
                else renameError = outcome.error
                if (notionRenamed && renameError == null) {
                    mds = listOf("${NotionMerge.CONFLICT_PREFIX}: Notion’s title was “$notionTitle”. The phone’s title is kept.") + mds
                }
            }
            existing.title
        } else notionTitle
        val body = mds.joinToString("\n").let { if (it.isEmpty()) "" else it + "\n" }
        val space = parentLumo?.let { lumo.getValue(it).space } ?: existing.id
        val changed = body != existing.body || title != existing.title || existing.parent != parentLumo || existing.space != space
        val page = if (changed) existing.copy(title = title, body = body, parent = parentLumo, space = space, updatedAt = now()) else existing
        // The atomic comparison includes title, parent and privacy, not just body text.
        if (!pages.save(page, existing)) return st to outcome.copy(pending = outcome.pending + 1)
        lumo[page.id] = page
        val error = outcome.error ?: renameError
        return st.copy(
            // A rename that didn't reach Notion keeps the old hash: the next run sends it again.
            titleHash = if (renameError == null) NotionMerge.hash(title) else st.titleHash,
            // A failed push leaves the body dirty, so the next run tries again.
            bodyHash = if (outcome.error == null) NotionMerge.hash(body) else "",
            lastEdited = notionPage.str("last_edited_time").orEmpty(),
            base = outcome.base,
            error = error?.let { (it as? NotionException)?.reason ?: "Network: ${it.message}" },
        ) to outcome.copy(error = error, pending = outcome.pending + if (renameError != null) 1 else 0)
    }

    companion object {
        /** Selected ancestors already include their descendants. IDs in metadata/search may be dashed or hex. */
        fun rootSelection(selected: Set<String>, parents: Map<String, String?>): Set<String> {
            val roots = selected.mapTo(linkedSetOf(), NotionIds::hex)
            val normalized = parents.entries.associate { NotionIds.hex(it.key) to it.value?.let(NotionIds::hex) }
            return roots.filterTo(linkedSetOf()) { id ->
                val seen = hashSetOf(id)
                var parent = normalized[id]
                while (parent != null && seen.add(parent)) {
                    if (parent in roots) return@filterTo false
                    parent = normalized[parent]
                }
                true
            }
        }

        /** Notion's edit times are minute-precise: ask from two minutes before the cursor. */
        fun margin(cursor: String): String = runCatching { java.time.Instant.parse(cursor).minusSeconds(120).toString() }.getOrDefault(cursor)

        fun title(page: JsonObject): String {
            val properties = page.obj("properties") ?: return "Untitled"
            val titleProperty = properties.values.mapNotNull { it as? JsonObject }.firstOrNull { it.str("type") == "title" }
            return titleProperty?.array("title")?.let(NotionText::plain)?.trim()?.ifEmpty { null } ?: "Untitled"
        }

        fun parentOf(page: JsonObject): String? {
            val parent = page.obj("parent") ?: return null
            return parent.str("page_id") ?: parent.str("database_id")
        }

        private fun depth(page: NotePage, all: Map<String, NotePage>): Int {
            var d = 0
            var cur = page.parent
            while (cur != null && d < 64) { d++; cur = all[cur]?.parent }
            return d
        }
    }
}
