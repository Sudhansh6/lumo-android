package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class MindWorkTest {
    private val time = 1_796_000_100_000L
    private val revision = 42L

    @Test fun colocatedAppEventsUseOneTypedAndBoundedContract() {
        for (event in MindWorkContract.Event.entries) {
            val frame = MindWorkContract.build(event, revision, time)!!
            assertEquals(MindCompanionWire.Purpose.APP_WORK, frame.purpose)
            assertEquals(event.wire, frame.kind)
            assertEquals(frame, MindCompanionWire.wake(MindCompanionWire.renderWake(frame)!!))
            assertNull(MindCompanionWire.renderWake(frame.copy(kind = MindCompanionWire.Kind.NOTICE)))
            val result = MindCompanionWire.Receipt(frame.occurrence, frame.scope, frame.expiry, MindCompanionWire.Outcome.EVALUATED)
            assertTrue(MindCompanionWire.matches(result, frame, frame.scope, frame.expiry - MindWorkContract.TTL_MS, time, false))
            assertFalse(MindCompanionWire.matches(result, frame, frame.scope, frame.expiry - MindWorkContract.TTL_MS, frame.expiry, false))
        }
    }

    @Test fun stormCoalescesWithoutConfusingAnEditOrDifferentClient() {
        val home = MindWorkContract.Event.HOME
        val a = MindWorkContract.build(home, revision, time)!!
        assertEquals(a, MindWorkContract.build(home, revision, time + 100))
        assertNotEquals(a.occurrence, MindWorkContract.build(home, revision + 1, time)!!.occurrence)
        assertNotEquals(a.occurrence, MindWorkContract.build(home, revision, time + 300_000)!!.occurrence)
        assertNotEquals(a.occurrence, MindWorkContract.build(MindWorkContract.Event.SOURCES, revision, time)!!.occurrence)
        assertNull(MindWorkContract.build(home, 0, time))
    }
}
