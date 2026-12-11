package com.sudhansh6.lumo

/** Presentation policy only. It cannot send to Agent or reinterpret an explicit search. */
internal object SearchTyping {
    const val DEBOUNCE_MS = 100L
    private val words = Regex("""[\p{L}\p{N}]+(?:['’][\p{L}]+)?""")
    private val requestStart = Regex(
        """^(?:please\s+|(?:can|could|would|will)\s+you\b|(?:help|tell|show|give|find|remind|compare|summarize|explain|draft)\s+(?:me\b|the\b|my\b|how\b))""",
        RegexOption.IGNORE_CASE,
    )
    fun looksLikeRequest(text: String): Boolean {
        val input = text.trim()
        val count = words.findAll(input).take(8).count()
        return count >= 7 && (requestStart.containsMatchIn(input) || input.endsWith('?') || '\n' in input)
    }

    data class ExplicitSearch(val text: String, val revision: Int)
    enum class Work { HOLD, ANSWER_ONLY, LOOKUP }

    fun explicitSearch(text: String, composing: Boolean, previous: ExplicitSearch?): ExplicitSearch? =
        text.trim().takeIf { it.isNotEmpty() && !composing }?.let { ExplicitSearch(it, (previous?.revision ?: 0) + 1) }

    fun work(text: String, composing: Boolean, explicit: ExplicitSearch?): Work = when {
        text.isBlank() || composing -> Work.HOLD
        explicit?.text == text.trim() -> Work.LOOKUP
        looksLikeRequest(text) -> Work.ANSWER_ONLY
        else -> Work.LOOKUP
    }

    /** The existing order of visible IDs survives a late semantic result or refresh of this query. */
    fun stableHits(visible: List<SearchHit>, next: List<SearchHit>, keepMissing: Boolean, limit: Int = 60): List<SearchHit> {
        val newest = next.associateBy { it.id }.toMutableMap()
        val prefix = visible.mapNotNull { old -> newest.remove(old.id) ?: old.takeIf { keepMissing } }
        return (prefix + next.filter { newest.remove(it.id) != null }).distinctBy { it.id }.take(limit)
    }
}

/** Settled input and its data/authorization revision; only the current plan may publish results. */
internal data class SearchPlan(
    val text: String, val focusId: String?, val onlyIds: Set<String>?, val scoped: Boolean,
    val permissions: Int, val indexVersion: Int, val appsVersion: Int,
    val work: SearchTyping.Work, val explicitRevision: Int,
) {
    val anchor get() = Triple(text, focusId, scoped)
    fun sameScopeAndDraft(other: SearchPlan) =
        anchor == other.anchor && permissions == other.permissions && onlyIds == other.onlyIds && work == other.work
    fun canPublish(current: SearchPlan?) = this == current
}
