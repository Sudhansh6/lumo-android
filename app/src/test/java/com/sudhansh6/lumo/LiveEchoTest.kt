package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R36: while Lumo is audible on the loudspeaker the mic sends silence, so the provider never hears Lumo's own voice. */
class LiveEchoTest {
    @Test fun theMicIsSilentWhileLumoIsAudibleOnTheLoudspeaker() {
        assertEquals(1_000L, LiveEcho.playMs(48_000))
        assertTrue(LiveEcho.silenced(now = 1_000, audibleUntil = 1_200, headset = false))
        assertTrue(LiveEcho.silenced(now = 1_500, audibleUntil = 1_200, headset = false)) // the room still rings
        assertFalse(LiveEcho.silenced(now = 1_600, audibleUntil = 1_200, headset = false))
        assertFalse(LiveEcho.silenced(now = 1_000, audibleUntil = 1_200, headset = true))
        assertFalse(LiveEcho.silenced(now = 1_000, audibleUntil = 0, headset = false))
    }
}
