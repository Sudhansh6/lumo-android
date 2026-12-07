package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LockActionsTest {
    @Test fun eventsLandOnHomeAndEverythingElseOpensNotificationCenter() {
        assertNull(LockActions.shadeFor(LockLine("e", LockKind.EVENT, "Dentist", "9:30")))
        LockKind.entries.filter { it != LockKind.EVENT }.forEach {
            assertEquals(it.name, MainActivity.SHADE_NOTIFICATIONS, LockActions.shadeFor(LockLine("k", it, "2 messages")))
        }
    }
}
