package com.sudhansh6.lumo

import org.junit.Test

class MindCompanionWireTest {
    private val id = "44626865-c2bc-4737-a63f-00efa98d0f15"
    private val raw = "LM1|W|$id|5|9|1740000001000|NATIVE_NOTICE_REVIEW|NOTICE|FRESH"
    private val reply = "LM1|R|$id|5|9|1740000001000|EVALUATED"

    @Test fun closedSchemaMatchesCompanion() {
        val decoded = requireNotNull(MindCompanionWire.wake(raw))
        check(MindCompanionWire.renderWake(decoded) == raw)
        check(MindCompanionWire.receipt(reply)?.outcome == MindCompanionWire.Outcome.EVALUATED)
        check(MindCompanionWire.wake(reply) == null && MindCompanionWire.receipt(raw) == null)
        val wrong = listOf(raw + "|message", raw + "\n", raw.replace("LM1", "LM2"),
            raw.replace("NOTICE|FRESH", "NOTICE|UNKNOWN"), raw.replace('|', '：'), raw.replace(id, id.uppercase()),
            raw.replace("|5|", "|05|"), raw.replace("|5|", "|+5|"), raw.replace("|5|", "|9007199254740992|"))
        check(wrong.all { MindCompanionWire.wake(it) == null })
        check(MindCompanionWire.receipt(reply.replace("EVALUATED", "SEND_MESSAGE")) == null)
    }

    @Test fun receiptCannotEscapeItsPendingPolicyAndTime() {
        val pending = requireNotNull(MindCompanionWire.wake(raw))
        val ok = requireNotNull(MindCompanionWire.receipt(reply))
        val created = pending.expiry - 1000
        fun checkReply(r: MindCompanionWire.Receipt = ok, current: MindCompanionWire.Scope = pending.scope,
                       now: Long = created, consumed: Boolean = false, started: Long = created) =
            MindCompanionWire.matches(r, pending, current, started, now, consumed)
        check(checkReply())
        check(!checkReply(consumed = true))
        check(!checkReply(current = pending.scope.copy(generation = 6)))
        check(!checkReply(current = pending.scope.copy(revision = 10)))
        check(!checkReply(now = pending.expiry))
        check(!checkReply(now = created - 1))
        check(!checkReply(started = pending.expiry - 600_001))
        check(!checkReply(r = ok.copy(expiry = ok.expiry + 1)))
        check(!checkReply(r = ok.copy(occurrence = id.dropLast(1) + "6")))
    }
}
