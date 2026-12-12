package com.sudhansh6.lumo

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MindReasoningTest {
    private val now = 1_800_000_000_100L
    private fun plan(stage: MindReasoning.Stage) = MindReasoning.Plan(UUID.randomUUID(), now - 5, stage)
    private fun at() = now

    @Test fun eachClientOnlyInvokesItsExistingProviderOncePerClaim() = runBlocking {
        for (stage in listOf(MindReasoning.Stage.CHAT, MindReasoning.Stage.HOME_AUTO, MindReasoning.Stage.VOICE)) {
            val plan = plan(stage)
            var calls = 0
            var claimed = false
            val step: suspend (MindCompanionWire.Wake) -> MindCompanionWire.Outcome? = { wake ->
                assertEquals(plan.id.toString(), wake.occurrence)
                when (wake.kind) {
                    stage.kind -> if (claimed) MindCompanionWire.Outcome.REASON_WITHHELD
                        else MindCompanionWire.Outcome.REASON_PERMIT.also { claimed = true }
                    MindCompanionWire.Kind.REASON_RETURNED -> null // Provider done but the Android acknowledgement was lost.
                    else -> error("Unexpected frame")
                }
            }
            assertEquals(MindReasoning.Result.Returned("synthetic result"),
                MindReasoning.execute(plan, ::at, { true }, step) { calls++; "synthetic result" })
            assertEquals(MindReasoning.Result.Unavailable,
                MindReasoning.execute(plan, ::at, { true }, step) { calls++; "duplicate" })
            assertEquals(1, calls)
        }
    }

    @Test fun revokedConsentAfterAdmissionAndLostPermitNeverReachProvider() = runBlocking {
        val plan = plan(MindReasoning.Stage.CHAT_REPAIR)
        var consent = true
        val steps = mutableListOf<MindCompanionWire.Kind>()
        val result = MindReasoning.execute(plan, ::at, { consent }, { wake ->
            steps += wake.kind
            consent = false
            if (wake.kind == plan.stage.kind) MindCompanionWire.Outcome.REASON_PERMIT
            else MindCompanionWire.Outcome.REASON_INTERRUPTED
        }) { error("No call after revocation") }
        assertEquals(MindReasoning.Result.Unavailable, result)
        assertEquals(listOf(plan.stage.kind, MindCompanionWire.Kind.REASON_INTERRUPTED), steps)
        assertEquals(MindReasoning.Result.Unavailable,
            MindReasoning.execute(plan, ::at, { true }, { null }) { error("Lost permit") })
    }

    @Test fun cancellationIsPropagatedAndBackgroundIdentitySurvivesRestart() = runBlocking {
        val parent = UUID.randomUUID().toString()
        val plan = MindReasoning.backgroundPlan(parent, now - 10)
        assertEquals(plan, MindReasoning.backgroundPlan(parent, now - 10))
        assertNotEquals(parent, plan.id.toString())
        val steps = mutableListOf<MindCompanionWire.Kind>()
        try {
            MindReasoning.execute(plan, ::at, { true }, {
                steps += it.kind
                if (it.kind == plan.stage.kind) MindCompanionWire.Outcome.REASON_PERMIT
                else MindCompanionWire.Outcome.REASON_INTERRUPTED
            }) { throw CancellationException("explicit stop") }
            fail("Cancellation must remain visible")
        } catch (_: CancellationException) { }
        assertEquals(listOf(plan.stage.kind, MindCompanionWire.Kind.REASON_INTERRUPTED), steps)
    }
}
