package com.sudhansh6.lumo

import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class FocusAskItemsTest {
    @Test fun `a Focus question sees every item with its dates`() {
        val zone = ZoneId.of("America/Los_Angeles")
        val start = ZonedDateTime.of(2026, 12, 28, 16, 0, 0, 0, zone).toInstant().toEpochMilli()
        val end = ZonedDateTime.of(2026, 12, 29, 11, 0, 0, 0, zone).toInstant().toEpochMilli()
        val text = IntentRuntime.focusItems("Trip", listOf(
            FocusItem("1", FocusKind.STAY, "Stay at Canyon Lodge", start = start, end = end),
            FocusItem("2", FocusKind.TODO, "Pack boots")), zone)
        assertTrue(text, text.contains("Stay: Stay at Canyon Lodge · Mon Dec 28, 4:00 PM – Tue Dec 29, 11:00 AM"))
        assertTrue(text, text.contains("To-do: Pack boots"))
    }
}
