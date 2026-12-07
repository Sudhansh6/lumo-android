package com.sudhansh6.lumo

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/*
 * Per-block three-way merge for Notion sync. The base is what both sides held after the last sync (block id +
 * a hash of its Lumo Markdown; never the text). Content decides what changed (Notion's last_edited_time is only
 * minute-precise): a side whose hash moved changed. One side changed → it wins. Both changed → both kept: Notion's
 * in place, then a conflict callout and Lumo's copy as siblings (pushed too), never a silent loss.
 * The push queue is that diff; the base moves per successful call, so an offline or failed push retries next sync
 * without duplicating anything.
 */

@Serializable
data class NotionBase(val id: String, val hash: String, val type: String = "", val readOnly: Boolean = false, val tag: String? = null)

/** A Lumo segment entering the merge; [localOnly]: Notion can't hold it (voice, video, phone images): never pushed. */
data class LumoSegment(val md: String, val localOnly: Boolean = false, val tag: String? = null)

enum class OutState { SYNCED, UPDATE, INSERT, LOCAL }

/** One merged segment and what it needs: SYNCED (both hold it), UPDATE (push [md] into [id]), INSERT (append), LOCAL. */
data class OutItem(
    val md: String, val id: String?, val state: OutState, val type: String = "", val oldMd: String? = null,
    val oldHash: String? = null, val readOnly: Boolean = false, val conflict: Boolean = false, val tag: String? = null,
)

data class MergeResult(val items: List<OutItem>, val deletes: List<NotionBase>, val conflicts: Int) {
    /** The merged Lumo body (every item, LOCAL included, in order). */
    val mds: List<String> get() = items.map { it.md }
    val pending: Int get() = items.count { it.state == OutState.UPDATE || it.state == OutState.INSERT } + deletes.size
}

object NotionMerge {
    const val CONFLICT_PREFIX = "> ⚠️ Sync conflict"
    fun conflictNote(): String = "$CONFLICT_PREFIX: this phone's copy is below Notion's. Delete the one you don't want."

    fun hash(md: String): String = MessageDigest.getInstance("SHA-256").digest(md.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    /** First-sync match key: the words, ignoring formatting and how each side spells links and media paths. */
    fun key(md: String): String {
        val media = Regex("""^!?\[([^\]]*)]\((media/[^)]*)\)$""").matchEntire(md.trim())
        if (media != null) return "media:" + media.groupValues[1].lowercase()
        return NoteText.plain(md).lowercase().filter { it.isLetterOrDigit() }
    }

    private sealed interface LumoState {
        data object Same : LumoState
        data class Changed(val md: String) : LumoState
        data object Deleted : LumoState
    }

    fun merge(base: List<NotionBase>, notion: List<NotionItem>, lumo: List<LumoSegment>): MergeResult {
        // First sync: what already matches (the old import) is the base; Notion's spelling then wins for it.
        val effectiveBase = if (base.isEmpty() && notion.isNotEmpty()) {
            lcs(lumo.map { key(it.md) }, notion.map { key(it.md) }).map { (l, n) ->
                NotionBase(notion[n].id, hash(lumo[l].md), notion[n].type, notion[n].readOnly)
            }
        } else prematch(base, notion, lumo)

        // Lumo against the base: exact matches, then same-gap pairs are edits; the rest are new or deleted.
        val matches = lcs(lumo.map { hash(it.md) }, effectiveBase.map { it.hash })
        val state = arrayOfNulls<LumoState>(effectiveBase.size)
        val baseOf = arrayOfNulls<Int>(lumo.size)
        matches.forEach { (l, b) -> state[b] = LumoState.Same; baseOf[l] = b }
        val bounds = listOf(-1 to -1) + matches + (lumo.size to effectiveBase.size)
        for (k in 0 until bounds.size - 1) {
            val (l0, b0) = bounds[k]
            val (l1, b1) = bounds[k + 1]
            val freeLumo = (l0 + 1 until l1).filter { !lumo[it].localOnly }
            val freeBase = (b0 + 1 until b1).toList()
            freeLumo.zip(freeBase).forEach { (l, b) -> state[b] = LumoState.Changed(lumo[l].md); baseOf[l] = b }
        }
        for (b in state.indices) if (state[b] == null) state[b] = LumoState.Deleted
        // Segments with no base entry follow the last one that has one.
        val newAfter = HashMap<Int, MutableList<LumoSegment>>()
        var anchor = -1
        lumo.forEachIndexed { l, segment -> val b = baseOf[l]; if (b != null) anchor = b else newAfter.getOrPut(anchor) { mutableListOf() } += segment }

        val notionById = notion.associateBy { it.id }
        val baseIndex = effectiveBase.withIndex().associate { it.value.id to it.index }
        val out = ArrayList<OutItem>()
        val deletes = ArrayList<NotionBase>()
        var conflicts = 0
        val done = BooleanArray(effectiveBase.size)

        fun emitNew(b: Int) = newAfter[b].orEmpty().forEach { segment ->
            out += OutItem(segment.md, null, if (segment.localOnly) OutState.LOCAL else OutState.INSERT, tag = segment.tag)
        }
        fun keepBoth(notionItem: NotionItem, lumoMd: String) {
            out += OutItem(notionItem.md, notionItem.id, OutState.SYNCED, notionItem.type, readOnly = notionItem.readOnly)
            out += OutItem(conflictNote(), null, OutState.INSERT, conflict = true)
            out += OutItem(lumoMd, null, OutState.INSERT, conflict = true)
            conflicts++
        }
        fun decide(b: Int, n: NotionItem) {
            val entry = effectiveBase[b]
            val lumoState = state[b]!!
            val notionChanged = hash(n.md) != entry.hash
            when {
                n.readOnly || entry.readOnly -> {
                    // Notion's to change: never pushed, never deleted; a phone edit is kept beside it.
                    if (lumoState is LumoState.Changed && key(lumoState.md) != key(n.md)) keepBoth(n, lumoState.md)
                    else out += OutItem(n.md, n.id, OutState.SYNCED, n.type, readOnly = true, tag = entry.tag)
                }
                lumoState == LumoState.Same -> out += OutItem(n.md, n.id, OutState.SYNCED, n.type, tag = entry.tag)
                lumoState is LumoState.Changed -> when {
                    !notionChanged -> out += OutItem(lumoState.md, n.id, OutState.UPDATE, n.type, oldMd = n.md, oldHash = entry.hash, tag = entry.tag)
                    key(lumoState.md) == key(n.md) -> out += OutItem(n.md, n.id, OutState.SYNCED, n.type, tag = entry.tag)
                    else -> keepBoth(n, lumoState.md)
                }
                // Deleted on the phone: pushed only if Notion didn't change it meanwhile.
                else -> if (notionChanged) out += OutItem(n.md, n.id, OutState.SYNCED, n.type, tag = entry.tag) else deletes += entry
            }
        }
        fun goneFromNotion(j: Int) {
            val lumoState = state[j]
            // Deleted in Notion: gone here too, unless the phone changed it (then it goes back as new).
            if (lumoState is LumoState.Changed) out += OutItem(lumoState.md, null, OutState.INSERT, tag = effectiveBase[j].tag)
            done[j] = true
            emitNew(j)
        }

        emitNew(-1)
        var next = 0
        for (n in notion) {
            val b = baseIndex[n.id]
            if (b == null || done[b]) { out += OutItem(n.md, n.id, OutState.SYNCED, n.type, readOnly = n.readOnly); continue }
            while (next < b) { if (!done[next] && effectiveBase[next].id !in notionById) goneFromNotion(next); next++ }
            decide(b, n)
            done[b] = true
            emitNew(b)
            next = maxOf(next, b + 1)
        }
        for (j in effectiveBase.indices) if (!done[j] && effectiveBase[j].id !in notionById) goneFromNotion(j)
        return MergeResult(out, deletes, conflicts)
    }

    /**
     * Blocks both sides already hold identically but the base doesn't know (a push whose base wasn't saved, a
     * child page Notion listed itself) join the base in Notion's order, so they are never added twice.
     */
    private fun prematch(base: List<NotionBase>, notion: List<NotionItem>, lumo: List<LumoSegment>): List<NotionBase> {
        val known = base.mapTo(HashSet()) { it.id }
        val baseHashes = base.mapTo(HashSet()) { it.hash }
        val unclaimed = lumo.map { NotionMerge.hash(it.md) }.filterNot(baseHashes::contains).groupingBy { it }.eachCount().toMutableMap()
        val out = base.toMutableList()
        var after = -1
        for (item in notion) {
            val at = out.indexOfFirst { it.id == item.id }
            if (at >= 0) { after = at; continue }
            if (item.id in known) continue
            val hash = hash(item.md)
            val left = unclaimed[hash] ?: 0
            if (left <= 0) continue
            unclaimed[hash] = left - 1
            out.add(after + 1, NotionBase(item.id, hash, item.type, item.readOnly))
            after++
        }
        return out
    }

    /** Longest common subsequence of equal keys: index pairs, in order. */
    fun lcs(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        if (a.isEmpty() || b.isEmpty()) return emptyList()
        // Equal runs at both ends first: the common case (a few edited lines in a long body) stays linear.
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var endA = a.size; var endB = b.size
        while (endA > start && endB > start && a[endA - 1] == b[endB - 1]) { endA--; endB-- }
        val head = (0 until start).map { it to it }
        val tail = (0 until a.size - endA).map { endA + it to endB + it }
        val n = endA - start; val m = endB - start
        if (n == 0 || m == 0) return head + tail
        val table = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            table[i][j] = if (a[start + i] == b[start + j]) table[i + 1][j + 1] + 1 else maxOf(table[i + 1][j], table[i][j + 1])
        }
        val mid = ArrayList<Pair<Int, Int>>()
        var i = 0; var j = 0
        while (i < n && j < m) {
            when {
                a[start + i] == b[start + j] -> { mid += (start + i) to (start + j); i++; j++ }
                table[i + 1][j] >= table[i][j + 1] -> i++
                else -> j++
            }
        }
        return head + mid + tail
    }
}

/** The writes a push makes; NotionClient in the app, a fake in tests. */
interface NotionWriter {
    /** Appends [blocks] at [position] under [parent]; returns their new ids in order. */
    fun append(parent: String, blocks: List<JsonObject>, position: NotionPosition): List<String>
    fun update(id: String, payload: JsonObject)
    fun delete(id: String)
}

class NotionClientWriter(private val client: NotionClient) : NotionWriter {
    override fun append(parent: String, blocks: List<JsonObject>, position: NotionPosition) = client.append(parent, blocks, position).map { it.str("id").orEmpty() }
    override fun update(id: String, payload: JsonObject) { client.update(id, payload) }
    override fun delete(id: String) = client.delete(id)
}

/** After a push: the new base, how many writes went out and how many wait for the next sync (with the cause). */
data class PushOutcome(val base: List<NotionBase>, val written: Int, val pending: Int, val error: Throwable?)

class NotionPush(private val writer: NotionWriter, private val ctx: NotionContext) {
    /**
     * Writes [result] into [parent]. Order matches the merged list: each insert goes after the block before it
     * (or at the start). Stops at the first failure; the base then holds exactly what Notion now holds.
     */
    fun apply(parent: String, result: MergeResult): PushOutcome {
        val base = ArrayList<NotionBase>()
        var error: Throwable? = null
        var written = 0
        var pending = 0
        fun attempt(block: () -> Unit): Boolean {
            if (error != null) { pending++; return false }
            return try { block(); written++; true } catch (failure: Exception) { error = failure; pending++; false }
        }
        // A delete waiting for retry keeps its base entry (so it is retried, not forgotten).
        val keptDeletes = result.deletes.filterNot { entry -> attempt { writer.delete(entry.id) } }
        var anchor: String? = null
        val items = result.items
        var i = 0
        while (i < items.size) {
            val item = items[i]
            when (item.state) {
                OutState.SYNCED -> { base += entry(item.id!!, item.md, item); anchor = item.id }
                OutState.LOCAL -> Unit
                OutState.UPDATE -> {
                    val payload = NotionBlocks.update(item.type, item.oldMd.orEmpty(), item.md, ctx)
                    var ok: Boolean
                    if (payload != null) {
                        ok = attempt { writer.update(item.id!!, payload) }
                        if (ok) { base += entry(item.id!!, item.md, item); anchor = item.id }
                    } else {
                        // Another type or other children: the new block goes in its place, then the old one goes.
                        var made: List<String> = emptyList()
                        ok = attempt { made = appendTree(parent, NotionBlocks.blocks(item.md, ctx), position(anchor)) }
                        if (ok) {
                            made.firstOrNull()?.let { base += entry(it, item.md, item); anchor = made.last() }
                            if (!attempt { writer.delete(item.id!!) }) base += NotionBase(item.id!!, item.oldHash.orEmpty(), item.type)
                        }
                    }
                    if (!ok) { base += NotionBase(item.id!!, item.oldHash.orEmpty(), item.type, tag = item.tag); anchor = item.id }
                }
                OutState.INSERT -> {
                    var j = i
                    while (j < items.size && items[j].state == OutState.INSERT) j++
                    val run = items.subList(i, j)
                    val built = run.map { NotionBlocks.blocks(it.md, ctx) }
                    var made: List<String> = emptyList()
                    if (built.any { it.isNotEmpty() } && attempt { made = appendTree(parent, built.flatten(), position(anchor)) }) {
                        // Each segment's first block carries it; extra siblings come back as Notion's own on the next pull.
                        var k = 0
                        run.forEachIndexed { index, segment ->
                            val count = built[index].size
                            if (count > 0 && k < made.size) base += NotionBase(made[k], NotionMerge.hash(segment.md), built[index].first().str("type").orEmpty(), tag = segment.tag)
                            k += count
                        }
                        made.lastOrNull()?.let { anchor = it }
                    }
                    i = j
                    continue
                }
            }
            i++
        }
        // Retried deletes stay in the base (at the end: alignment only needs them present).
        base += keptDeletes
        return PushOutcome(base, written, pending, error)
    }

    private fun entry(id: String, md: String, item: OutItem) = NotionBase(id, NotionMerge.hash(md), item.type, item.readOnly, item.tag)

    private fun position(anchor: String?): NotionPosition = anchor?.let(NotionPosition::After) ?: NotionPosition.Start

    /**
     * Notion takes two nesting levels per request: blocks go without children, then each block's children
     * under it (recursively). Returns the top-level ids.
     */
    private fun appendTree(parent: String, blocks: List<JsonObject>, position: NotionPosition): List<String> {
        if (blocks.isEmpty()) return emptyList()
        val stripped = blocks.map { strip(it) }
        val ids = writer.append(parent, stripped.map { it.first }, position)
        ids.zip(stripped).forEach { (id, pair) -> if (pair.second.isNotEmpty()) appendTree(id, pair.second, NotionPosition.End) }
        return ids
    }

    private fun strip(block: JsonObject): Pair<JsonObject, List<JsonObject>> {
        val type = block.str("type") ?: return block to emptyList()
        val data = block.obj(type) ?: return block to emptyList()
        val children = (data["children"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        if (children.isEmpty()) return block to emptyList()
        return JsonObject(block + (type to JsonObject(data - "children"))) to children
    }
}
