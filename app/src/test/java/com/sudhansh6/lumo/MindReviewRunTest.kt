package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MindReviewRunTest {
    @Test fun restartAcknowledgesTheCheckpointInsteadOfReviewingTwice() = runBlocking {
        var calls = 0
        var checkpoint: MindCompanionWire.Kind? = null
        val start: suspend (MindCompanionWire.Kind) -> MindCompanionWire.Outcome? = {
            if (it == MindCompanionWire.Kind.MEMORY_BEGIN) MindCompanionWire.Outcome.RUN_LOCAL else null
        }
        assertEquals(MindReviewRun.Result.RETRY, MindReviewRun.execute(null, { true }, { true }, start,
            { calls++; true }, { checkpoint = it; true }))
        assertEquals(1, calls)
        val finish: suspend (MindCompanionWire.Kind) -> MindCompanionWire.Outcome? = {
            if (it == MindCompanionWire.Kind.MEMORY_BEGIN) MindCompanionWire.Outcome.RUN_LOCAL
            else MindCompanionWire.Outcome.valueOf(it.name)
        }
        assertEquals(MindReviewRun.Result.REVIEWED, MindReviewRun.execute(checkpoint, { true }, { true }, finish,
            { error("Already reviewed") }, { error("Already checkpointed") }))
        assertEquals(MindReviewRun.Result.REVIEWED, MindReviewRun.execute(checkpoint, { true }, { false },
            { MindCompanionWire.Outcome.MEMORY_REVIEWED }, { error("Already reviewed") }, { error("Already checkpointed") }))
    }

    @Test fun denialSkipsLocalDataAndLockNeverTouchesTheHarness() = runBlocking {
        val step: suspend (MindCompanionWire.Kind) -> MindCompanionWire.Outcome? = {
            if (it == MindCompanionWire.Kind.MEMORY_BEGIN) MindCompanionWire.Outcome.RUN_LOCAL
            else MindCompanionWire.Outcome.valueOf(it.name)
        }
        assertEquals(MindReviewRun.Result.SKIPPED, MindReviewRun.execute(null, { true }, { false }, step,
            { error("Revoked") }, { assertEquals(MindCompanionWire.Kind.MEMORY_SKIPPED, it); true }))
        assertEquals(MindReviewRun.Result.RETRY, MindReviewRun.execute(null, { false }, { error("Locked") },
            { error("Locked") }, { error("Locked") }, { error("Locked") }))
    }
}
