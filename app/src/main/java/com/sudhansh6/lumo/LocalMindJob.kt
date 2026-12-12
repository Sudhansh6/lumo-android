package com.sudhansh6.lumo

/** Shared durable local job transport. It never grants permission to run the Android capability. */
internal object LocalMindJob {
    const val GENERATION = 3L
    const val TRANSPORT_TTL = 120_000L
    const val MAX_AGE = 86_400_000L

    fun accepts(wake: MindCompanionWire.Wake, now: Long): Boolean =
        wake.purpose in setOf(MindCompanionWire.Purpose.SOURCE_JOB, MindCompanionWire.Purpose.HOME_JOB, MindCompanionWire.Purpose.MEMORY_JOB, MindCompanionWire.Purpose.REASON_JOB) &&
            wake.scope.generation == GENERATION && live(wake.scope.revision, now) &&
            wake.expiry in (now + 1)..(now + TRANSPORT_TTL)

    fun live(created: Long, now: Long): Boolean = created in (now - MAX_AGE + 1)..now && created > 0

    fun frame(id: String, created: Long, purpose: MindCompanionWire.Purpose, kind: MindCompanionWire.Kind, now: Long) =
        MindCompanionWire.Wake(id, MindCompanionWire.Scope(GENERATION, created), now + TRANSPORT_TTL, purpose,
            kind, MindCompanionWire.Freshness.FRESH)
}
