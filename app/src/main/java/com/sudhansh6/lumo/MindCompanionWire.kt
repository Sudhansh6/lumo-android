package com.sudhansh6.lumo

/** P0 metadata contract. Neither parser authorizes a network connection, provider access, or phone effect. */
internal object MindCompanionWire {
    const val MAX_TTL_MS = 600_000L
    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

    enum class Purpose { NATIVE_NOTICE_REVIEW, RECIPE_HEALTH_REVIEW, APP_WORK, SOURCE_JOB, HOME_JOB, MEMORY_JOB, REASON_JOB }
    enum class Kind { NOTICE, NONE, HOME_REVIEW, SOURCE_REFRESH, CHAT_EDIT, SOURCE_BEGIN, SOURCE_SYNCED, SOURCE_BLOCKED, SOURCE_FAILED, SOURCE_SKIPPED, HOME_BEGIN, HOME_APPLIED, HOME_QUIET, HOME_SUPERSEDED, MEMORY_BEGIN, MEMORY_REVIEWED, MEMORY_SKIPPED, REASON_CHAT, REASON_REPAIR, REASON_HOME_MANUAL, REASON_HOME_AUTO, REASON_VOICE, REASON_RETURNED, REASON_INTERRUPTED }
    enum class Freshness { FRESH, UNKNOWN }
    enum class Outcome { EVALUATED, NEEDS_REVIEW, NO_CHANGE, RUN_LOCAL, SOURCE_SYNCED, SOURCE_BLOCKED, SOURCE_FAILED, SOURCE_SKIPPED, HOME_APPLIED, HOME_QUIET, HOME_BACKOFF, HOME_SUPERSEDED, MEMORY_REVIEWED, MEMORY_SKIPPED, REASON_PERMIT, REASON_WITHHELD, REASON_RETURNED, REASON_INTERRUPTED }

    private val sourceJobKinds = setOf(Kind.SOURCE_BEGIN, Kind.SOURCE_SYNCED, Kind.SOURCE_BLOCKED,
        Kind.SOURCE_FAILED, Kind.SOURCE_SKIPPED)

    private val homeJobKinds = setOf(Kind.HOME_BEGIN, Kind.HOME_APPLIED, Kind.HOME_QUIET, Kind.HOME_SUPERSEDED)

    private val memoryJobKinds = setOf(Kind.MEMORY_BEGIN, Kind.MEMORY_REVIEWED, Kind.MEMORY_SKIPPED)

    private val reasonJobKinds = setOf(Kind.REASON_CHAT, Kind.REASON_REPAIR, Kind.REASON_HOME_MANUAL,
        Kind.REASON_HOME_AUTO, Kind.REASON_VOICE, Kind.REASON_RETURNED, Kind.REASON_INTERRUPTED)

    data class Scope(val generation: Long, val revision: Long)
    data class Wake(val occurrence: String, val scope: Scope, val expiry: Long, val purpose: Purpose, val kind: Kind, val freshness: Freshness)
    data class Receipt(val occurrence: String, val scope: Scope, val expiry: Long, val outcome: Outcome)

    private fun parts(raw: String, type: String, count: Int): List<String>? {
        if (raw.length !in 1..128 || raw.any { it.code !in 33..126 }) return null
        return raw.split('|').takeIf { it.size == count && it[0] == "LM1" && it[1] == type && uuid.matches(it[2]) }
    }

    private fun number(text: String): Long? = text.toLongOrNull()?.takeIf { it in 1..MAX_SAFE_INTEGER && it.toString() == text }
    private fun scope(row: List<String>): Scope? {
        return Scope(number(row[3]) ?: return null, number(row[4]) ?: return null)
    }
    private inline fun <reified T : Enum<T>> enumCode(text: String): T? = enumValues<T>().firstOrNull { it.name == text }

    fun wake(raw: String): Wake? {
        val row = parts(raw, "W", 9) ?: return null
        val purpose = enumCode<Purpose>(row[6]) ?: return null
        val kind = enumCode<Kind>(row[7]) ?: return null
        val freshness = enumCode<Freshness>(row[8]) ?: return null
        if (purpose == Purpose.NATIVE_NOTICE_REVIEW && (kind != Kind.NOTICE || freshness != Freshness.FRESH)) return null
        if (purpose == Purpose.RECIPE_HEALTH_REVIEW && (kind != Kind.NONE || freshness != Freshness.UNKNOWN)) return null
        if (purpose == Purpose.APP_WORK && (kind !in setOf(Kind.HOME_REVIEW, Kind.SOURCE_REFRESH, Kind.CHAT_EDIT) ||
                freshness != Freshness.FRESH)) return null
        if (purpose == Purpose.SOURCE_JOB && (kind !in sourceJobKinds || freshness != Freshness.FRESH)) return null
        if (purpose == Purpose.HOME_JOB && (kind !in homeJobKinds || freshness != Freshness.FRESH)) return null
        if (purpose == Purpose.MEMORY_JOB && (kind !in memoryJobKinds || freshness != Freshness.FRESH)) return null
        if (purpose == Purpose.REASON_JOB && (kind !in reasonJobKinds || freshness != Freshness.FRESH)) return null
        return Wake(row[2], scope(row) ?: return null, number(row[5]) ?: return null, purpose, kind, freshness)
    }

    fun receipt(raw: String): Receipt? {
        val row = parts(raw, "R", 7) ?: return null
        return Receipt(row[2], scope(row) ?: return null, number(row[5]) ?: return null, enumCode<Outcome>(row[6]) ?: return null)
    }

    fun renderWake(event: Wake): String? = listOf("LM1", "W", event.occurrence, event.scope.generation,
        event.scope.revision, event.expiry, event.purpose, event.kind, event.freshness).joinToString("|").takeIf { wake(it) == event }

    /** Check against a persisted pending wake in an authenticated pairing transaction.
     * The same transaction must mark it consumed. This predicate does not consume or perform actions. */
    fun matches(reply: Receipt, pending: Wake, current: Scope, createdAt: Long, now: Long, alreadyConsumed: Boolean): Boolean =
        !alreadyConsumed && current == pending.scope && reply.scope == pending.scope &&
            reply.occurrence == pending.occurrence && reply.expiry == pending.expiry &&
            createdAt > 0 && now >= createdAt && now < pending.expiry && pending.expiry - createdAt in 1..MAX_TTL_MS
}
