package com.sudhansh6.lumo

import org.junit.Test

class NativeNoticeWorkflowTest {
    @Test fun exactLocalProjectionWithFreshnessAndOptionalRanking() {
        val p = "test.messaging"
        val q = "test.preview"
        val now = 10_000_000L
        val rule = NativeNoticeWorkflow(42L, 20, true).validated()
        fun e(source: String, key: String, revision: String = "one", age: Long? = 50, ready: Boolean = true) =
            NativeNoticeProjection.Evidence(source, key, revision, age?.let { now - it }, ready)
        val snapshot = listOf(e(p, "yes"), e(p, "read-only", ready = false), e(p, "old", age = 1_200_001),
            e(p, "unknown", age = null), e(p, "future", age = -1), e(p, "duplicate"), e(p, "duplicate", "two"), e(q, "spoof"))
        val result = NativeNoticeProjection.evaluate(p, rule, 42L, now, snapshot)
        check(result.available && result.active == 7 && result.replyReviewable == 1 && result.staleOrUnknown == 5)
        check(result.eligible == mapOf("yes" to "one", "read-only" to "one"))
        check(result.rankBoost == mapOf("yes" to 1.25))
        check(result.nextExpiry == now - 50 + 1_200_001L)
        val unranked = NativeNoticeProjection.evaluate(p, rule.copy(replyFirst = false), 42L, now, snapshot)
        check(unranked.eligible == result.eligible && unranked.rankBoost.isEmpty())
        check(!NativeNoticeProjection.evaluate(p, rule, 43L, now, snapshot).available)
        check(!NativeNoticeProjection.evaluate(p, rule, 42L, now, null).available)
        check(!NativeNoticeProjection.evaluate(p, rule, 42L, now, List(201) { e(p, "key-$it") }).available)
    }
}
