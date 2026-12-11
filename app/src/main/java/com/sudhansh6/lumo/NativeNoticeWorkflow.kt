package com.sudhansh6.lumo

import kotlinx.serialization.Serializable

/** A reviewed local rule for active native notifications, not a provider-native unread feed or send grant. */
@Serializable
data class NativeNoticeWorkflow(val installedAt: Long, val maxAgeMinutes: Int, val replyFirst: Boolean = false) {
    fun validated(): NativeNoticeWorkflow = apply { require(installedAt > 0 && maxAgeMinutes in 5..1440) }
    companion object {
        internal fun validPackage(key: String) = key.length <= 180 && Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+").matches(key)
    }
}

internal object NativeNoticeProjection {
    data class Evidence(val source: String, val key: String, val revision: String, val time: Long?, val replyCapable: Boolean)
    data class Result(val eligible: Map<String, String>, val rankBoost: Map<String, Double>,
                      val active: Int, val replyReviewable: Int, val staleOrUnknown: Int, val available: Boolean, val nextExpiry: Long? = null,
                      val state: WorkflowReceipts.State = WorkflowReceipts.State.EVALUATED,
                      val metrics: WorkflowReceipts.Metrics = WorkflowReceipts.Metrics()) {
        companion object {
            val UNAVAILABLE = Result(emptyMap(), emptyMap(), 0, 0, 0, false, state = WorkflowReceipts.State.UNAVAILABLE)
        }
    }

    fun evaluate(source: String, rule: NativeNoticeWorkflow, currentInstall: Long?, now: Long,
                 evidence: List<Evidence>?): Result {
        if (rule.installedAt != currentInstall)
            return Result.UNAVAILABLE.copy(state = WorkflowReceipts.State.SOURCE_CHANGED)
        if (evidence == null) return Result.UNAVAILABLE
        val bounded = evidence.asSequence().filter { it.source == source }.take(201).toList()
        if (bounded.size > 200) return Result.UNAVAILABLE.copy(state = WorkflowReceipts.State.OVER_LIMIT)
        val exact = bounded.groupBy { it.key }.values.mapNotNull { it.distinct().singleOrNull() }
        val age = rule.maxAgeMinutes * 60_000L
        val fresh = exact.filter { it.time != null && it.time in 1..now && now - it.time <= age }
        val unknownTime = exact.count { it.time == null || it.time !in 1..now }
        val replyCount = fresh.count { it.replyCapable }
        val metrics = WorkflowReceipts.Metrics(bounded.size, fresh.size, replyCount,
            exact.size - fresh.size - unknownTime, unknownTime, bounded.size - exact.size)
        return Result(fresh.associate { it.key to it.revision },
            if (rule.replyFirst) fresh.filter { it.replyCapable }.associate { it.key to 1.25 } else emptyMap(),
            bounded.size, replyCount, bounded.size - fresh.size, true,
            fresh.mapNotNull { row -> row.time?.takeIf { it < Long.MAX_VALUE - age }?.plus(age + 1) }.minOrNull(),
            metrics = metrics)
    }
}
