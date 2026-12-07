package com.sudhansh6.lumo

/** One visible row of a Space's page tree: [depth] 0 = a direct child of the Space's root page. */
internal data class PageRow(val page: NotePage, val depth: Int, val childCount: Int, val expanded: Boolean)

/**
 * The page tree of one Space, built from NoteStore.pages' flat list (parent + order). Pure, so it's JVM-tested.
 * Fails soft on bad data: a page whose parent is missing, in another space, or part of a cycle hangs off the
 * Space's root page instead of vanishing.
 */
internal class NotePageTree(pages: List<NotePage>, val rootId: String) {
    val byId: Map<String, NotePage> = pages.filter { it.space == rootId }.associateBy { it.id }
    private val parentOf: Map<String, String?> = resolveParents()
    private val childrenOf: Map<String?, List<NotePage>> = byId.values.filter { it.id != rootId }
        .groupBy { parentOf[it.id] }
        .mapValues { (_, list) -> siblings(list) }

    val root: NotePage? get() = byId[rootId]

    fun parent(id: String): String? = parentOf[id]
    fun children(id: String): List<NotePage> = childrenOf[id].orEmpty()
    fun childCount(id: String): Int = children(id).size

    /** Root first, ending at the page's parent; empty for the root page. */
    fun ancestors(id: String): List<NotePage> {
        val chain = mutableListOf<NotePage>()
        var current = parentOf[id]
        while (current != null && chain.size <= byId.size) {
            val page = byId[current] ?: break
            chain += page
            current = parentOf[current]
        }
        return chain.asReversed()
    }

    /** The page and everything below it. */
    fun subtree(id: String): Set<String> {
        val out = linkedSetOf<String>()
        val queue = ArrayDeque(listOf(id))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (out.add(next)) children(next).forEach { queue.addLast(it.id) }
        }
        return out
    }

    /** Pre-order rows below [from] (default: the root), opening only [expanded] pages. */
    fun rows(expanded: Set<String>, from: String = rootId): List<PageRow> {
        val out = mutableListOf<PageRow>()
        val pending = ArrayDeque<Pair<NotePage, Int>>()
        children(from).asReversed().forEach { pending.addLast(it to 0) }
        while (pending.isNotEmpty()) {
            val (page, depth) = pending.removeLast()
            val count = childCount(page.id)
            val open = count > 0 && page.id in expanded
            out += PageRow(page, depth, count, open)
            if (open) children(page.id).asReversed().forEach { pending.addLast(it to depth + 1) }
        }
        return out
    }

    /** Where [id] may move: any page in this space outside its own subtree (the root included), in tree order. */
    fun moveTargets(id: String): List<PageRow> {
        val blocked = subtree(id)
        val all = listOfNotNull(root?.let { PageRow(it, 0, childCount(it.id), true) }) + rows(byId.keys).map { it.copy(depth = it.depth + 1) }
        return all.filter { it.page.id !in blocked }
    }

    fun canMove(id: String, newParent: String): Boolean =
        id != rootId && id in byId && newParent in byId && newParent !in subtree(id)

    /** Order for a page appended after [parent]'s last child. */
    fun nextOrder(parent: String): Int = (children(parent).maxOfOrNull { it.order } ?: -1) + 1

    /** The page re-parented under [newParent], appended last; null when the move is not allowed or changes nothing. */
    fun move(id: String, newParent: String, now: Long): NotePage? {
        if (!canMove(id, newParent) || parentOf[id] == newParent) return null
        return byId.getValue(id).copy(parent = newParent, order = nextOrder(newParent), updatedAt = now)
    }

    /** Resolve each chain once, including broken/cyclic imports; full-depth trees need no recursion. */
    private fun resolveParents(): Map<String, String?> {
        val cyclic = mutableMapOf<String, Boolean>()
        for (id in byId.keys) {
            if (id == rootId || id in cyclic) continue
            val path = linkedSetOf<String>()
            var cur: String? = id
            while (cur != null && cur != rootId && cur in byId && cur !in cyclic && path.add(cur)) cur = byId[cur]?.parent
            val loops = cur in path || cyclic[cur] == true
            path.forEach { cyclic[it] = loops }
        }
        val fallback = rootId.takeIf { it in byId }
        return byId.values.associate { page -> page.id to when {
            page.id == rootId -> null
            cyclic[page.id] == true || page.parent !in byId -> fallback
            else -> page.parent
        } }
    }

    companion object {
        /** Clamp only visual indentation, never the set of reachable pages. */
        const val MAX_VISUAL_INDENT = 4
        val order: Comparator<NotePage> = compareBy({ it.order }, { it.title.lowercase() }, { it.id })

        /**
         * Sibling order: stored order, unless month pages ("November 2024") are out of date order there. Imports give
         * unlinked siblings alphabetical positions, which put April before January (QA Q15); then the months go by date,
         * newest first, ahead of the rest. A stored order that is already chronological (either way) is kept.
         */
        fun siblings(list: List<NotePage>): List<NotePage> {
            if (list.size < 2) return list
            val sorted = list.sortedWith(order)
            val months = sorted.mapNotNull { page -> JournalPages.monthOf(page.title)?.let { page to it } }
            if (months.size < 2) return sorted
            val dates = months.map { it.second }
            if (dates.zipWithNext().all { (x, y) -> x <= y } || dates.zipWithNext().all { (x, y) -> x >= y }) return sorted
            val dated = months.sortedByDescending { it.second }.map { it.first } // stable: a repeated month keeps stored order
            val ids = dated.mapTo(HashSet()) { it.id }
            return dated + sorted.filter { it.id !in ids }
        }

        /** A leading emoji in the title becomes the row icon (Notion titles often start with one). */
        fun iconAndTitle(title: String): Pair<String?, String> {
            val trimmed = title.trim()
            if (trimmed.isEmpty()) return null to "Untitled"
            val first = trimmed.codePointAt(0)
            if (!isEmojiStart(first)) return null to trimmed
            var end = Character.charCount(first)
            while (end < trimmed.length) {
                val cp = trimmed.codePointAt(end)
                if (cp == 0xFE0F || cp == 0x200D || cp in 0x1F3FB..0x1F3FF || (end > 0 && trimmed.codePointBefore(end) == 0x200D)) end += Character.charCount(cp)
                else break
            }
            val rest = trimmed.substring(end).trim()
            return trimmed.substring(0, end) to rest.ifEmpty { "Untitled" }
        }

        private fun isEmojiStart(cp: Int) = cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x1F000..0x1F2FF
    }
}

/** `lumo://page/<id>` (S2's stored form) and `lumo-page:<id>` both name a page. */
internal object PageLinks {
    /** The form journal days use for page links (the Notion re-import writes it too). */
    const val SCHEME = "lumo-page:"

    fun id(uri: String): String? {
        val raw = when {
            uri.startsWith(PageMarkdown.PAGE_SCHEME) -> uri.removePrefix(PageMarkdown.PAGE_SCHEME)
            uri.startsWith(SCHEME) -> uri.removePrefix(SCHEME)
            else -> return null
        }.substringBefore('?').substringBefore('#').trim('/')
        return raw.takeIf(NotePageFormat::validId)
    }

    fun newId(): String = "p-" + java.util.UUID.randomUUID().toString().replace("-", "")
}
