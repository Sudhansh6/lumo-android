package com.sudhansh6.lumo

/** Connector results, not status messages. These are local invalidations, never model input
 * or authorization to fetch. Every client re-reads its own current grants and exact evidence. */
internal object MindSourceEvidence {
    enum class Kind(val topic: String) { WEBSITE("context.web"), MAIL("context.email") }

    fun topic(topic: String): Boolean = Kind.entries.any { it.topic == topic }

    /** A successful read with unchanged rows can still restore visibility after auth/layout
     * failure. Conversely, failing closed must withdraw cues even when history is retained. */
    fun website(before: WebSource, after: WebSource, changedRows: Int): Int? {
        if (before.id != after.id || before.addedAt != after.addedAt || before.url != after.url) return null
        val hadEvidence = before.state == WebSourceState.SYNCED && before.items > 0
        val hasEvidence = after.state == WebSourceState.SYNCED && after.items > 0
        val changedGrant = hadEvidence != hasEvidence || hadEvidence && hasEvidence &&
            (before.readerRevision != after.readerRevision || before.messageReaderRevision != after.messageReaderRevision)
        return changedRows.coerceAtLeast(0).takeIf { changedGrant || it > 0 && (hadEvidence || hasEvidence) }
    }

    /** Reordered or re-fetched identical mail is not new evidence. */
    fun mail(before: List<EmailMessage>, after: List<EmailMessage>): Int {
        val old = before.associateBy { it.folder to it.uid }
        val next = after.associateBy { it.folder to it.uid }
        return (old.keys + next.keys).count { old[it] != next[it] }
    }

    fun mailCaptureMatches(before: EmailAccount, current: EmailAccount): Boolean =
        before.id == current.id && before.addedAt == current.addedAt && before.host == current.host &&
            before.port == current.port && before.provider == current.provider &&
            before.folders.map { it.name }.toSet() == current.folders.map { it.name }.toSet()

    fun mail(before: EmailAccount, after: EmailAccount, changedRows: Int): Int? {
        if (before.id != after.id || before.addedAt != after.addedAt) return null
        val oldScope = AskEvidenceScope.mail(before)?.prefixes.orEmpty()
        val newScope = AskEvidenceScope.mail(after)?.prefixes.orEmpty()
        return changedRows.coerceAtLeast(0).takeIf {
            (oldScope != newScope && (before.messages > 0 || after.messages > 0)) ||
                it > 0 && (oldScope.isNotEmpty() || newScope.isNotEmpty())
        }
    }

    fun committed(kind: Kind, id: String, rows: Int, removed: Boolean = false) {
        if (kind == Kind.WEBSITE && !WebSourceIds.isSafe(id) || kind == Kind.MAIL && !EmailIds.isSafe(id)) return
        val payload = buildMap {
            put("connector", id)
            put("count", rows.coerceAtLeast(0).toString())
            if (removed) put("removed", "true")
        }
        LumoBus.publish(LumoEvent(kind.topic, payload))
    }
}
