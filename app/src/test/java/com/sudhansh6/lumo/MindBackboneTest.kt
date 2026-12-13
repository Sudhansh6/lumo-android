package com.sudhansh6.lumo

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MindBackboneTest {
    @Test fun heartbeatAndContextAreDistinctWithoutChangingCadence() {
        val tick = LauncherWake.from("time.tick")!!
        val clock = LauncherWake.from("clock.changed")!!
        val source = LauncherWake.from(MindSourceEvidence.Kind.WEBSITE.topic)!!
        assertEquals(MindBackbone.Trigger.HEARTBEAT, MindBackbone.Trigger.home(tick))
        assertEquals(MindBackbone.Trigger.CLOCK, MindBackbone.Trigger.home(clock))
        assertEquals(MindBackbone.Trigger.SOURCE, MindBackbone.Trigger.home(source))
        val budget = HomeWakeBudget().also { it.started(100L) }
        assertEquals(budget.waitFor(setOf(clock), 150L), budget.waitFor(setOf(tick), 150L))
    }

    @Test fun honestOutcomesDistinguishAdmissionAndCompletion() {
        assertEquals(MindBackbone.Status.STARTED, MindBackbone.status(MindCompanionWire.Outcome.RUN_LOCAL))
        assertEquals(MindBackbone.Status.AUTHORIZED, MindBackbone.status(MindCompanionWire.Outcome.REASON_PERMIT))
        assertEquals(MindBackbone.Status.BACKOFF, MindBackbone.status(MindCompanionWire.Outcome.HOME_BACKOFF))
        assertEquals(MindBackbone.Status.BLOCKED, MindBackbone.status(MindCompanionWire.Outcome.SOURCE_BLOCKED))
        assertEquals(MindBackbone.Status.FINISHED, MindBackbone.status(MindCompanionWire.Outcome.HOME_APPLIED))
        assertNull(MindBackbone.status(MindCompanionWire.Outcome.EVALUATED))
    }

    @Test fun historyIsBoundedAndCorruptDataIsNotDisplayed() {
        val now = 1_800_000_000_000L
        val entry = MindBackbone.Entry(now, MindBackbone.Client.HOME, setOf(MindBackbone.Trigger.HEARTBEAT),
            MindBackbone.Status.FINISHED, false)
        val rows = listOf(entry.copy(at = now + 1), entry.copy(at = now - MindBackbone.AGE)) +
            List(MindBackbone.LIMIT + 5) { entry.copy(at = now - it) }
        val current = MindBackbone.recent(rows, now)
        assertEquals(MindBackbone.LIMIT, current.size)
        assertEquals(entry, current.first())
        assertEquals(current, MindBackbone.decode(Json.encodeToString(current)))
        assertTrue(MindBackbone.decode("{").isEmpty())
        assertTrue(MindBackbone.decode(" ".repeat(32_001)).isEmpty())
    }
}
