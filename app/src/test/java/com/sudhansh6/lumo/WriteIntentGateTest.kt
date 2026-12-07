package com.sudhansh6.lumo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WriteIntentGateTest {
    @Test fun pillTapFocuses() {
        val gate = WriteIntentGate()
        gate.tapped()
        assertTrue(gate.settled(open = true))
    }

    @Test fun swipeStartedOnThePillFocuses() {
        val gate = WriteIntentGate()
        gate.fingerOnPill = true
        gate.dragStarted()
        assertTrue(gate.settled(open = true))
    }

    @Test fun midHomeSwipeNeverFocusesEvenRightAfterTouchingThePill() {
        val gate = WriteIntentGate()
        gate.fingerOnPill = true // touched the pill (e.g. a sideways swipe), no tap
        gate.fingerOnPill = false
        gate.dragStarted() // then a plain upward swipe mid-Home (QA Q40)
        assertFalse(gate.settled(open = true))
    }

    @Test fun cardOpensDoNotFocusAndCancelAnUnsettledPillSwipe() {
        val gate = WriteIntentGate()
        gate.fingerOnPill = true
        gate.dragStarted() // pill swipe that fell back closed: no settle emitted
        gate.fingerOnPill = false
        gate.otherOpen() // later: a Home card opens Notes
        assertFalse(gate.settled(open = true))
    }

    @Test fun everySettleDisarms() {
        val gate = WriteIntentGate()
        gate.tapped()
        assertTrue(gate.settled(open = true))
        assertFalse(gate.settled(open = false))
        assertFalse(gate.settled(open = true))
    }
}
