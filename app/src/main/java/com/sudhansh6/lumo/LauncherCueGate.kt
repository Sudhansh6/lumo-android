package com.sudhansh6.lumo

/** One physical Home tap, from before the IO read through the foreground handoff. Never hold a disk lock on Main.
 * Source writers invalidate before changing a grant under their own lock; a later reader sees their new state.
 * A notification update invalidates only a tap on that key. No event log or evidence cache is needed.
 */
internal sealed interface LauncherEvidenceId {
    data class Calendar(val id: Long, val start: Long, val end: Long) : LauncherEvidenceId
    data class Notification(val key: String, val posted: Long) : LauncherEvidenceId {
        fun isRevision(activeKey: String, activePostTime: Long) = activeKey == key && activePostTime == posted
    }
    data class Web(val key: String, val posted: Long) : LauncherEvidenceId
    data object Battery : LauncherEvidenceId
    data class Time(val from: Long) : LauncherEvidenceId
}

internal class LauncherCueGate {
    class Tap(val evidence: LauncherEvidenceId)
    private var pending: Tap? = null

    @Synchronized fun begin(evidence: LauncherEvidenceId) = Tap(evidence).also { pending = it }

    @Synchronized fun invalidate(affected: (LauncherEvidenceId) -> Boolean = { true }) {
        if (pending?.evidence?.let(affected) == true) pending = null
    }

    fun calendarChanged() = invalidate { it is LauncherEvidenceId.Calendar }
    fun webChanged(id: String) = invalidate { it is LauncherEvidenceId.Web && WebMessages.sourceId(it.key) == id }
    fun notificationChanged(key: String) = invalidate { it is LauncherEvidenceId.Notification && it.key == key }

    @Synchronized fun finish(tap: Tap, dispatch: () -> Boolean = { false }): Boolean {
        if (pending !== tap) return false
        pending = null
        return dispatch()
    }
}

internal val launcherCueGate = LauncherCueGate()
