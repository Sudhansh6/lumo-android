package com.sudhansh6.lumo

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** P0 "can't swipe through Focus cards": generative-UI rows scroll before the shell pager turns. */
class NestedHorizontalTest {
    private val slop = 8f
    // The Focus row: 16..376 css px wide, at document y 300..420; mid-scroll by default.
    private fun row(atStart: Boolean = false, atEnd: Boolean = false) = HRow(16f, 300f, 376f, 420f, atStart, atEnd)

    private var registered: NestedHorizontal.Source? = null
    @After fun tearDown() { registered?.let(NestedHorizontal::unregister) }

    @Test
    fun parsesThePagesReportAndDropsMalformedRows() {
        val rows = NestedHorizontal.parse("16,300,376,420,1,0;0,40,360,90,0,1;bad;5,5,5,9,1,1;1,2,3")
        assertEquals(listOf(HRow(16f, 300f, 376f, 420f, true, false), HRow(0f, 40f, 360f, 90f, false, true)), rows)
        assertEquals(emptyList<HRow>(), NestedHorizontal.parse(""))
        assertEquals(32, NestedHorizontal.parse(List(50) { "0,$it,10,${it + 1},0,0" }.joinToString(";")).size)
    }

    @Test
    fun hitTestsInPageCoordinates() {
        val outer = HRow(0f, 0f, 400f, 600f, false, false)
        val inner = row()
        assertEquals(inner, NestedHorizontal.hit(listOf(outer, inner), 100f, 350f)) // innermost wins
        assertEquals(outer, NestedHorizontal.hit(listOf(outer, inner), 100f, 500f))
        assertNull(NestedHorizontal.hit(listOf(inner), 100f, 299f))
        assertNull(NestedHorizontal.hit(listOf(inner), 376f, 350f)) // right edge exclusive
    }

    @Test
    fun theRowKeepsDragsItCanStillScroll() {
        assertTrue(NestedHorizontal.pagerMayTake(null, 30f))       // off any row: the pager's
        assertFalse(NestedHorizontal.pagerMayTake(row(), 30f))      // mid-row, either way: the row's
        assertFalse(NestedHorizontal.pagerMayTake(row(), -30f))
        assertTrue(NestedHorizontal.pagerMayTake(row(atStart = true), 30f))   // at the start, finger right: nothing left to show
        assertFalse(NestedHorizontal.pagerMayTake(row(atStart = true), -30f)) // but it still scrolls on
        assertTrue(NestedHorizontal.pagerMayTake(row(atEnd = true), -30f))
        assertFalse(NestedHorizontal.pagerMayTake(row(atEnd = true), 30f))
    }

    @Test
    fun theRegistryMapsWindowPointsAndReadsEdgesLive() {
        var rows = listOf(row())
        // A WebView at window (0, 200), density 2, scrolled 100 px: window y = 200 + (doc*2 - 100).
        val source = NestedHorizontal.Source(
            toPage = { x, y -> if (y < 200f) null else x / 2f to (y - 200f + 100f) / 2f },
            rows = { rows }
        ).also { registered = it; NestedHorizontal.register(it) }
        assertNull(NestedHorizontal.at(100f, 150f))           // above the WebView
        assertNull(NestedHorizontal.at(100f, 200f))           // on the page but not a row (doc y 50)
        val live = NestedHorizontal.at(100f, 200f + 700f - 100f)!! // doc (50, 350): the Focus row
        assertEquals(row(), live())
        rows = listOf(row(atEnd = true))
        assertTrue(live()!!.atEnd)
        NestedHorizontal.unregister(source)
        assertNull(NestedHorizontal.at(100f, 800f))
    }

}
