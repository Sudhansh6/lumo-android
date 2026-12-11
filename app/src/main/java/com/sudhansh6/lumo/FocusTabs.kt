package com.sudhansh6.lumo

/** Home and Notes share the same identity, order and visibility rule. Null is always Home. */
internal object FocusTabs {
    data class Snapshot(val focuses: List<Focus> = emptyList(), val selected: String? = null) {
        val stops: List<String?> = listOf(null) + focuses.map(Focus::id)
    }

    /** Saved order is stable. Keep the selected unpinned Focus at the end until the user leaves it. */
    fun <T> ordered(saved: List<T>, selected: String?, id: (T) -> String, pinned: (T) -> Boolean): List<T> {
        val distinct = saved.distinctBy(id)
        return distinct.filter(pinned) + listOfNotNull(distinct.firstOrNull { id(it) == selected && !pinned(it) })
    }

    fun snapshot(saved: List<Focus>, selected: String?): Snapshot =
        Snapshot(ordered(saved, selected, Focus::id, Focus::pinned), selected?.takeIf { id -> saved.any { it.id == id } })

    /** Revalidate a queued directional gesture against the latest real scope and pin order. */
    fun neighbor(snapshot: Snapshot, from: String?, step: Int): Settled? {
        if (snapshot.selected != from || step !in listOf(-1, 1)) return null
        val index = snapshot.stops.indexOf(from)
        return settle(snapshot.stops, snapshot.stops, index, index + step)
    }

    data class Settled(val selected: String?)

    /** Do not commit a no-op drag or an index made stale by a Focus edit/revocation. */
    fun settle(before: List<String?>, now: List<String?>, start: Int, end: Int): Settled? =
        if (before != now || start == end || start !in before.indices || end !in now.indices) null else Settled(now[end])
}
