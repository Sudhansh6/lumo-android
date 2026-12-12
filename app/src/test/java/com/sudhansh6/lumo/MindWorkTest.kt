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

    @Test fun deviceReceiverAcceptsFreshProductionReceiptsBeforeTheHealthWindowWouldStart() {
        val event = MindWorkContract.build(MindWorkContract.Event.SOURCES, revision, time)!!
        val at = event.expiry - 500_000
        val receipt = MindCompanionWire.Receipt(event.occurrence, event.scope, event.expiry, MindCompanionWire.Outcome.EVALUATED)
        assertTrue(MindDeviceRuntime.receiptMatches(receipt, event, at))
        assertFalse(MindDeviceRuntime.receiptMatches(receipt, event, event.expiry))
        val health = event.copy(purpose = MindCompanionWire.Purpose.RECIPE_HEALTH_REVIEW,
            kind = MindCompanionWire.Kind.NONE, freshness = MindCompanionWire.Freshness.UNKNOWN)
        assertFalse(MindDeviceRuntime.receiptMatches(receipt, health, at))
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
