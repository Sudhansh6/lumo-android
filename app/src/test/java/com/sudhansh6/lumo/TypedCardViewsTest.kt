package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TypedCardViewsTest {
    private val book = CardCta("Book", action = "ride.book", id = "[Test] ride")
    private val dead = CardCta("[Test] nothing")

    @Test fun footerCtasDropOnesThatDoNothing() {
        val ride = TypedCard.Ride("[Test] Home", "[Test] Office", ctas = listOf(book, dead))
        assertEquals(listOf(book), TypedCardViews.ctas(ride))
        val bill = TypedCard.Bill("[Test] Power", "Due Friday", CardCta("Open", uri = "https://example.com/bill"), "From a [Test] notification")
        assertEquals(1, TypedCardViews.ctas(bill).size)
    }

    @Test fun onlyDoneAndRideCompareCarryAPrimaryPill() {
        val undo = CardCta("Undo", action = "ask.undo", id = "7")
        assertEquals(undo, TypedCardViews.primary(TypedCard.Done("[Test] Done", pill = undo)))
        assertNull(TypedCardViews.primary(TypedCard.Ride("a", "b", ctas = listOf(book))))
        assertNull(TypedCardViews.primary(TypedCard.Done("[Test] Done", pill = dead)))
    }

    @Test fun flightColumnsMatchTheHtmlRendererAndSkipUnknownFields() {
        val flight = TypedCard.Flight("[Test] BLR", "[Test] DEL", departs = "09:10", fromCode = "BLR", gate = "12")
        assertEquals(listOf("09:10" to "BLR", "—" to "Gate 12"), TypedCardViews.flightColumns(flight))
        assertEquals(emptyList<Pair<String, String>>(), TypedCardViews.flightColumns(TypedCard.Flight("[Test] A", "[Test] B")))
        assertEquals("the flight [Test] BLR [Test] DEL", TypedCardViews.follow(flight))
    }
}
