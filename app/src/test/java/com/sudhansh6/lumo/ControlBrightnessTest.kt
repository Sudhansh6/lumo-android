package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class ControlBrightnessTest {
    @Test fun `drag previews each frame throttles writes and flushes before clearing on release or close`() {
        val previews = mutableListOf<Float>()
        val writes = mutableListOf<Float>()
        val events = mutableListOf<String>()
        val drag = ControlCenterState.BrightnessDrag(previews::add, { writes.add(it); events.add("write") }, { events.add("clear") })
        drag.update(.2f, 1_000)
        drag.update(.4f, 1_010)
        drag.update(.6f, 1_100)
        drag.update(.8f, 1_150)
        assertEquals(listOf(.2f, .4f, .6f, .8f), previews)
        assertEquals(listOf(.2f, .6f), writes)
        assertTrue(drag.active)
        drag.finish()
        assertEquals(listOf(.2f, .6f, .8f), writes)
        assertEquals(listOf("write", "write", "write", "clear"), events)
        assertFalse(drag.active)
        drag.finish()
        assertEquals(4, events.size)
    }
}
