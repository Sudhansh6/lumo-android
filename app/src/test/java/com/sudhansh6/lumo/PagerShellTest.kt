package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * In-place modes over Home (5 Dec: no sideways pages). Index -1 is Ask (the chat), 1 is Search; the
 * `page` spring's offset is their reveal progress, nothing translates sideways.
 */
class PagerShellTest {
    private val w = 1080f

    @Test
    fun homeAtRestShowsOnlyHome() {
        assertEquals(0f, pageReveal(-1, 0f, w), 0.001f)
        assertEquals(1f, pageReveal(0, 0f, w), 0.001f)
        assertEquals(0f, pageReveal(1, 0f, w), 0.001f)
    }

    @Test
    fun askReplacesHomeInPlace() {
        assertEquals(1f, pageReveal(-1, w, w), 0.001f)
        assertEquals(1f, pageReveal(0, w, w), 0.001f) // Ask is a sheet over Home; Home stays under it
        assertEquals(1f, pageReveal(0, w / 2, w), 0.001f)
    }

    @Test
    fun searchRisesOverAnUnchangedHome() {
        assertEquals(1f, pageReveal(1, -w, w), 0.001f)
        assertEquals(1f, pageReveal(0, -w, w), 0.001f) // Search paints its own canvas; Home is parked once covered
        assertEquals(0.5f, pageReveal(1, -w / 2, w), 0.001f)
        assertEquals(0f, pageReveal(1, 0f, 0f), 0.001f) // before layout
    }

    @Test
    fun hiddenPagesAreParkedSoTheyNeitherDrawNorTakeTaps() {
        // At rest on Home: both side pages are hidden (pre-composed, not drawn), Home shows.
        assertTrue(pageHidden(-1, 0f, w) && pageHidden(1, 0f, w))
        assertFalse(pageHidden(0, 0f, w))
        // Mid-swipe the moving pair shows, the far page stays hidden.
        assertFalse(pageHidden(1, -w / 3, w)); assertFalse(pageHidden(0, -w / 3, w)); assertTrue(pageHidden(-1, -w / 3, w))
        assertFalse(pageHidden(-1, w / 3, w)); assertTrue(pageHidden(1, w / 3, w))
        // A side page fully open covers Home.
        assertTrue(pageHidden(0, -w, w)); assertTrue(pageHidden(0, w, w))
    }

    @Test
    fun settleIsCriticallyDampedAndNeverOvershootsEvenOnAHardFling() {
        val spec = CriticalSpring(380f)
        // Released 100 px short of Search's anchor with a 6000 px/s fling toward it (an uncapped
        // critically damped spring crosses when v0 > ω·|x0| ≈ 1950 px/s).
        val from = -w + 100f
        val to = -w
        var t = 0L
        var min = Float.MAX_VALUE
        while (t < spec.getDurationNanos(from, to, -6000f)) {
            min = minOf(min, spec.getValueFromNanos(t, from, to, -6000f))
            t += 4_000_000L
        }
        assertTrue("overshot to $min", min >= to - 0.5f)
        assertEquals(to, spec.getValueFromNanos(spec.getDurationNanos(from, to, -6000f), from, to, -6000f), 1f)
        // A slow release keeps its velocity; a fling away from the target (a cancel) is untouched.
        assertEquals(-500f, noOvershootVelocity(-500f, -100f, sqrt(380f)), 0.01f)
        assertEquals(3000f, noOvershootVelocity(3000f, -100f, sqrt(380f)), 0.01f)
        assertEquals(0f, noOvershootVelocity(800f, 0f, sqrt(380f)), 0.01f)
    }

    @Test
    fun shadeScrimIsOpaqueWhenOpenAndLeadsThePull() {
        assertEquals(0f, shadeScrimAlpha(0f), 0.001f)
        // Q23: open = opaque; at 0.95 Notes' journal text still read through Control.
        assertEquals(1f, shadeScrimAlpha(1f), 0.001f)
        // Eased: already 0.75 at half pull, so Home's rows stop competing with the cards early.
        assertEquals(0.75f, shadeScrimAlpha(0.5f), 0.001f)
        assertEquals(1f, shadeScrimAlpha(1.4f), 0.001f)
    }

    @Test
    fun ncCardsStaggerBehindEachOtherAndAllLandTogether() {
        assertEquals(0f, GestureMotion.staggered(0f, 0), 0.001f)
        // Every card is fully in at the end of the pull, the last one included.
        assertEquals(1f, GestureMotion.staggered(1f, 0), 0.001f)
        assertEquals(1f, GestureMotion.staggered(1f, 9), 0.001f)
        // Mid-pull, earlier cards lead later ones.
        val mid = (0..5).map { GestureMotion.staggered(0.5f, it) }
        assertEquals(mid.sortedDescending(), mid)
        assertTrue(mid.first() > mid.last())
        // A card past the cap moves like the last staggered one.
        assertEquals(GestureMotion.staggered(0.7f, 5), GestureMotion.staggered(0.7f, 12), 0.001f)
    }

    @Test
    fun swipeDownSplitsLeftHalfToNotificationsRightHalfToControls() {
        assertEquals(ShadeSurface.NOTIFICATIONS, shadeFor(0.1f))
        assertEquals(ShadeSurface.NOTIFICATIONS, shadeFor(0.49f))
        assertEquals(ShadeSurface.CONTROLS, shadeFor(0.5f))
        assertEquals(ShadeSurface.CONTROLS, shadeFor(0.9f))
    }

    // Release rule (DES-3): Home = 0, Ask = +w, Search = -w; fling threshold 3000 px/s.
    private val fling = 3000f
    private fun fromHome(offset: Float, v: Float) = releaseTarget(0f, offset, below = -w, above = w, velocity = v, fling = fling, positional = 0.35f)

    @Test
    fun aFlingGoesTheWayItPointsOneStopAtMost() {
        assertEquals(w, fromHome(0.1f * w, 4000f), 0f)          // a short fast swipe right turns to Ask
        assertEquals(-w, fromHome(-0.1f * w, -4000f), 0f)       // and left to Search
        assertEquals(0f, fromHome(0.8f * w, -4000f), 0f)         // flung back: Home, however far it came
        assertEquals(w, fromHome(0f, 4000f), 0f)                 // caught mid-settle at rest, flung
        // At an end stop there is nowhere further: a fling past Ask stays on Ask.
        assertEquals(w, releaseTarget(w, w - 10f, below = 0f, above = null, velocity = -100f, fling = fling, positional = 0.35f), 0f)
        assertEquals(w, releaseTarget(w, w, below = 0f, above = null, velocity = 5000f, fling = fling, positional = 0.35f), 0f)
    }

    @Test
    fun reversingTheFingerReversesTheSurface() {
        // Dragged 60% toward Ask, then eased back: still moving toward Home at lift → Home, not Ask.
        assertEquals(0f, fromHome(0.6f * w, -0.3f * fling), 0f)
        // Barely moving back (below the reversal speed) is a stop: positional decides.
        assertEquals(w, fromHome(0.6f * w, -0.1f * fling), 0f)
        // Reversed all the way past Home into Search within one gesture: Search side rules.
        assertEquals(-w, fromHome(-0.5f * w, -0.3f * fling), 0f)
    }

    @Test
    fun aSlowReleaseTurnsOnlyPast35Percent() {
        assertEquals(w, fromHome(0.36f * w, 0f), 0f)
        assertEquals(0f, fromHome(0.34f * w, 0f), 0f)
        assertEquals(0f, fromHome(0.2f * w, 0.5f * fling), 0f)  // still moving on, but short and slow
        assertEquals(0f, fromHome(0f, 0f), 0f)
        // From Ask back toward Home, the same rule mirrored.
        assertEquals(0f, releaseTarget(w, 0.6f * w, below = 0f, above = null, velocity = 0f, fling = fling, positional = 0.35f), 0f)
        assertEquals(w, releaseTarget(w, 0.7f * w, below = 0f, above = null, velocity = 0f, fling = fling, positional = 0.35f), 0f)
    }

    @Test
    fun theTwoStopSheetsUseTheSameRule() {
        // Notes: OPEN = 0, CLOSED = h (y grows downward); opened with an upward pull from CLOSED.
        val h = 2000f
        fun fromClosed(offset: Float, v: Float) = releaseTarget(h, offset, below = 0f, above = null, velocity = v, fling = fling, positional = 0.3f)
        assertEquals(0f, fromClosed(0.6f * h, -4000f), 0f)       // flung up: open
        assertEquals(h, fromClosed(0.4f * h, 0.3f * fling), 0f)   // pulled 60% open, then dragged back down: closes
        assertEquals(0f, fromClosed(0.65f * h, 0f), 0f)          // 35% open and let go: open (past 30%)
    }
}
