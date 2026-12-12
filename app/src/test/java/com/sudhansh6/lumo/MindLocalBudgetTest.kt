package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class MindLocalBudgetTest {
    @Test fun repeatedMinuteTicksDoNotEachWakeTheMind() {
        val budget = HomeWakeBudget()
        assertTrue(budget.shouldSignal("time.tick", 1L))
        repeat(4) { assertFalse(budget.shouldSignal("time.tick", 1L + (it + 1) * 60_000L)) }
        assertTrue(budget.shouldSignal("clock.changed", 270_000))
        assertTrue(budget.shouldSignal("time.tick", 300_001))
    }

    @Test fun ordinaryBurstsWaitWhileExpeditedSignalsStayFast() {
        val budget = HomeWakeBudget()
        assertEquals(0L, budget.waitFor(setOf(LauncherWake.START), 30))
        budget.started(500)
        assertEquals(29_500L, budget.waitFor(setOf(LauncherWake.SOURCE), 1_000))
        assertEquals(500L, budget.waitFor(setOf(LauncherWake.CONFIG), 1_000))
        assertEquals(0L, budget.waitFor(setOf(LauncherWake.SOURCE), 30_501))
    }

    @Test fun onceApprovedMemoryJobUsesTheSameTypedPrivateTransport() {
        val now = 1_800_000_010_000L
        val frame = LocalMindJob.frame("8b0cac16-045a-4216-baa2-aa354ead55ed", now - 10,
            MindCompanionWire.Purpose.MEMORY_JOB, MindCompanionWire.Kind.MEMORY_BEGIN, now)
        val encoded = MindCompanionWire.renderWake(frame)
        assertNotNull(encoded)
        assertEquals(frame, MindCompanionWire.wake(encoded!!))
        assertTrue(LocalMindJob.accepts(frame, now))
        assertNull(MindCompanionWire.renderWake(frame.copy(kind = MindCompanionWire.Kind.HOME_APPLIED)))
        assertFalse(LocalMindJob.accepts(frame, now + LocalMindJob.TRANSPORT_TTL))
        assertTrue(MindMemoryJobs.isReviewRequest("Review my memories?"))
        assertFalse(MindMemoryJobs.isReviewRequest("don't review my memories"))
        assertFalse(MindMemoryJobs.isReviewRequest("review my memories and send them"))
    }
}
