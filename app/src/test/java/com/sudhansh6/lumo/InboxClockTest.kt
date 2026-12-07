package com.sudhansh6.lumo

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DES-7: Notification Center's side of the one shell clock: its band, its scroll, its rail and its face. */
class InboxClockTest {
    @Test
    fun bandFitsTheClockAtAnyFontScale() {
        // At scale 1 it is the shell's contract; a larger font grows the band instead of overlapping the sentence.
        assertEquals(ClockHeight, InboxMetrics.clockBand(1f))
        assertEquals((61f * 1.3f).dp, InboxMetrics.clockBand(1.3f))
        assertTrue(InboxMetrics.clockBand(1.3f) > ClockHeight)
    }

    @Test
    fun clockScrollsContinuouslyUntilAboveTheScreen() {
        val band = 200f
        val top = 100f
        val path = listOf(0, -120, -199, -200, -240, -260, -299, null)
            .map { offset -> InboxMetrics.clockScroll(offset, band, top)!! }
        assertEquals(listOf(0f, 120f, 199f, 200f, 240f, 260f, 299f, 300f), path)
        // The short identity and section header may BOTH have left beforeContentPadding by now.
        assertEquals(260f, InboxMetrics.clockScroll(-260, band, top))
        path.zipWithNext().forEach { (a, b) -> assertTrue("monotonic $a → $b", b >= a) }
        // Clamped where the clock is just above the screen: top − scroll = −band, and the clock is shorter than its band.
        assertEquals(-band, top - path.last())
    }

    @Test
    fun beforeMeasuringItFallsBackToTheShellsGonePose() {
        assertEquals(40f, InboxMetrics.clockScroll(-40, 0f, 0f))
        assertNull(InboxMetrics.clockScroll(null, 0f, 0f))
    }

    @Test
    fun oneClockFaceEverywhere() {
        // Home, NC, Control and the lock share the Fraunces face.
        assertEquals(LumoType.largeTitle.fontFamily, LumoType.lockClock.fontFamily)
    }
}
