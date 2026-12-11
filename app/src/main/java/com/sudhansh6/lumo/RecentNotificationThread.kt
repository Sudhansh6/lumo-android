package com.sudhansh6.lumo

/** This is scoped evidence from one active notification, never a stored or complete conversation. */
internal object RecentNotificationThread {
    const val LIMIT = 5
    const val MAX_POSTED_ROWS = 40
    private const val BODY_LIMIT = 500
    private const val AUTHOR_LIMIT = 80

    data class Posted(val body: String?, val author: String?, val at: Long, val attachment: Boolean = false)
    data class Message(val body: String, val author: String?)
    data class Partial(val preceding: List<Message>)

    internal fun matches(selected: LumoNotificationItem, active: LumoNotificationItem): Boolean =
        selected.sourceMessageAt != null && selected.sourceMessageAt == active.sourceMessageAt &&
            NotificationTap.revision(selected) == NotificationTap.revision(active)

    fun preceding(
        selected: LumoNotificationItem, active: LumoNotificationItem, current: List<Posted>,
        historic: List<Posted>, canRead: Boolean,
    ): Partial? {
        if (!canRead || selected.secret || active.secret || selected.isWebPreview || active.isWebPreview ||
            !matches(selected, active)) return null
        val anchor = current.lastOrNull() ?: return null
        if (anchor.at <= 0L || anchor.at != active.sourceMessageAt || anchor.attachment ||
            anchor.body?.let { NotificationText.clean(active.title, it) } != active.text) return null

        fun Posted.toDisplay(): Message? {
            if (attachment || at <= 0 || at > anchor.at) return null
            val raw = body?.trim()?.takeIf { it.isNotBlank() && it.length <= BODY_LIMIT } ?: return null
            val name = author?.trim()?.takeIf { it.isNotBlank() && it.length <= AUTHOR_LIMIT && !it.any(Char::isISOControl) }
            val text = listOfNotNull(name, raw).joinToString("\n")
            if (raw.any { it.isISOControl() && it !in "\n\r\t" } ||
                text.any { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' } ||
                NotificationContent.isOtpOrSecurityCode(name.orEmpty(), raw) ||
                PrivacyPatterns.find(text)?.isEmpty() != true) return null
            return Message(raw, name)
        }

        // The same turns can appear in both arrays; retain genuinely repeated identical turns
        // within a single array. A historic row at the anchor time has no proven before-order.
        val snapshots = listOf(historic.takeLast(MAX_POSTED_ROWS).filter { it.at < anchor.at }, current.dropLast(1).takeLast(MAX_POSTED_ROWS))
        val maxOccurrences = hashMapOf<Posted, Int>()
        val rows = mutableListOf<Pair<Long, Message>>()
        for (snapshot in snapshots) {
            val occurrences = hashMapOf<Posted, Int>()
            for (turn in snapshot) {
                val count = (occurrences[turn] ?: 0) + 1
                occurrences[turn] = count
                if (count <= (maxOccurrences[turn] ?: 0)) continue
                maxOccurrences[turn] = count
                turn.toDisplay()?.let { rows += turn.at to it }
            }
        }
        return rows.sortedBy { it.first }.takeLast(LIMIT).map { it.second }
            .takeIf { it.isNotEmpty() }?.let(::Partial)
    }
}
