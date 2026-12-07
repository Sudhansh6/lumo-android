package com.sudhansh6.lumo

import com.sudhansh6.lumo.BixbyGestureDetector.Gesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Timings are from real presses on the S9 (logcat edges). */
class BixbyGestureDetectorTest {
    private fun BixbyGestureDetector.feed(vararg times: Long) = times.map(::onEdge)

    @Test
    fun singlePressIsNotAGesture() {
        assertEquals(listOf(null, null), BixbyGestureDetector().feed(6_365, 6_572))
    }

    @Test
    fun doublePressFiresOnTheSecondPressDown() {
        assertEquals(listOf(null, null, Gesture.DOUBLE, null), BixbyGestureDetector().feed(10_722, 10_885, 10_984, 11_129))
    }

    @Test
    fun triplePressIsStillOneDouble() {
        val out = BixbyGestureDetector().feed(1_000, 1_150, 1_250, 1_400, 1_500, 1_650)
        assertEquals(1, out.count { it == Gesture.DOUBLE })
    }

    @Test
    fun twoSeparateSinglesAreNotADouble() {
        val gap = BixbyGestureDetector.BURST_GAP_MS
        assertEquals(listOf(null, null, null, null), BixbyGestureDetector().feed(1_000, 1_200, 1_200 + gap, 1_400 + gap))
    }

    @Test
    fun holdIsNotAGesture() {
        // Edges ~500 ms apart while held; the screen sleeps.
        assertEquals(listOf(null, null, null), BixbyGestureDetector().feed(14_644, 15_143, 15_650))
    }

    @Test
    fun screenOffDoublePressIsADouble() {
        // Down while asleep, up ~225 ms later after the screen woke, then the second press.
        assertEquals(Gesture.DOUBLE, BixbyGestureDetector().feed(59_375, 59_600, 59_720).last())
    }

    @Test
    fun aMissedEdgeNeverSticks() {
        val d = BixbyGestureDetector()
        assertNull(d.onEdge(1_000)) // its up line was lost
        assertEquals(listOf(null, null, Gesture.DOUBLE), d.feed(5_000, 5_150, 5_260))
    }
}
