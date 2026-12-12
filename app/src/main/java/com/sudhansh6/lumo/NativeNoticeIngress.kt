package com.sudhansh6.lumo

/** Collapse duplicate evidence before the Mind's durable wake. The live notification UI remains immediate. */
internal class NativeNoticeIngress(private val capacity: Int = 256) {
    private data class Evidence(val revision: String, val messageAt: Long?, val outgoing: Boolean, val priority: Int)
    private val recent = object : LinkedHashMap<String, Evidence>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Evidence>?): Boolean = size > capacity
    }

    @Synchronized fun posted(item: LumoNotificationItem?): Boolean {
        // Unknown is not evidence of a duplicate. Preserve the existing refresh path.
        if (item == null) return true
        if (ContextBuilder.isSystemStatus(item)) return recent.remove(item.key) != null
        // Timer, transport and navigation controls can change meaning without changing words.
        if (item.ongoing) return true
        // Only an actual source timestamp justifies treating a repost as the same message.
        val stable = item.sourceMessageAt?.let { item.copy(postTime = it) } ?: item
        val current = Evidence(NotificationTap.revision(stable), item.sourceMessageAt, item.outgoingMessage, item.importance)
        return recent.put(item.key, current) != current
    }

    @Synchronized fun removed(key: String, item: LumoNotificationItem?): Boolean {
        val prior = recent.remove(key)
        // Revocation of previous evidence always wins, even after a status update.
        return prior != null || item?.let(ContextBuilder::isSystemStatus) != true
    }

    @Synchronized fun clear() = recent.clear()

    companion object { const val DISPLAY_CHANGED = "notification.display.changed" }
}
