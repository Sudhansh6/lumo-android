package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRecycleTest {
    @Test fun `Write hold listens once and never competes with a capture or active session`() {
        fun allowed(hold: Boolean = true, capture: Boolean = false, offered: Boolean = false,
            locked: Boolean = false, finishing: Boolean = false, active: Boolean = false) =
            LiveActivity.shouldListenOnEntry(hold, capture, offered, locked, finishing, active)
        assertTrue(allowed())
        assertFalse(allowed(hold = false))
        assertFalse(allowed(capture = true))
        assertFalse(allowed(offered = true))
        assertFalse(allowed(locked = true))
        assertFalse(allowed(finishing = true))
        assertFalse(allowed(active = true))
    }

    @Test fun `local Focus cards have an explicit route and never speak or display photo details`() = runBlocking {
        val model = FocusModel(Focus("focus-1", "Kyoto", 0), items = listOf(FocusItem("p", FocusKind.PHOTO, "Private photograph")) +
            (1..5).map { FocusItem("t-$it", FocusKind.FLIGHT, "Trip item $it", "Local detail $it") })
        val reply = checkNotNull(LiveOfflineReply.focus("Show my Kyoto focus") { name ->
            assertEquals("Kyoto", name)
            model
        })
        assertEquals(LiveLocalTools.Cue.OpenFocus("focus-1", "Kyoto"), reply.cue)
        assertEquals(listOf("Trip item 1", "Trip item 2", "Trip item 3", "Trip item 4"), reply.card?.rows?.map { it.title })
        assertFalse(reply.display.contains("Private photograph"))
        assertEquals("Your Focus is on screen.", reply.spoken)
    }

    @Test fun `explicit Focus miss stays local while an ambiguous miss can use Search`() = runBlocking {
        assertNull(LiveOfflineReply.focus("Show my itinerary") { null })
        val missing = LiveOfflineReply.focus("Show my Kyoto focus") { null }
        assertNotNull(missing)
        assertNull(missing?.cue)
        assertTrue(missing!!.display.contains("couldn’t find"))
    }
}
