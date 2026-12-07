package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

/** Synthetic inputs only. No Android services, location, ride sites or model calls. */
class AskTravelTest {
    private val named = AskTrip("River Hall", "East Gate")
    private val start = LatLng(12.0, 42.0)
    private val drop = RidePlace("River Hall", LatLng(12.1, 42.1))





    @Test fun explicitPickupNeverReadsPhoneAndMapsIsAHandoffNotAnEstimate() {
        val plan = AskTravel.plan(named, { error("don't read current location") }, { _, _ -> AskTravel.Match.Missing }) as AskTravel.Plan.Route
        assertEquals("East Gate", plan.pickupLabel)
        assertNull(plan.pickup); assertNull(plan.drop)
        assertTrue(plan.url.contains("travelmode=driving&origin=East+Gate&destination=River+Hall"))
        val ambiguous = AskTravel.plan(named, { error("no current pickup") }) { words, _ -> if (words == named.origin) AskTravel.Match.One(RidePlace(words, start)) else AskTravel.Match.Many }
        assertTrue(ambiguous is AskTravel.Plan.Clarify && !ambiguous.question.pickup)
        val physical = AskTravel.plan(AskTrip("River Hall"), { start }, { _, bias -> assertEquals(start, bias); AskTravel.Match.One(drop) }) as AskTravel.Plan.Route
        assertEquals("Recent phone location", physical.pickupLabel)
    }
    @Test fun requireTwoRealComparableServicesWithConsistentNumbersAndCurrency() {
        val now = 600_000L
        val a = RideQuote("Go", "₹300", 300.0)
        val b = RideQuote("Mini", "₹290", 290.0)
        fun live(q: RideQuote, age: Long = 0) = RideFare.Live(listOf(q), now-age)
        fun comparison(q: RideQuote = b, age: Long = 0L) = RidePrices.compare(mapOf("uber" to live(a), "ola" to live(q, age)), now)
        assertEquals(2, comparison()?.offers?.size)
        assertNull(comparison(age = RidePrices.FRESH_MS)); assertNull(comparison(age = -1)); assertNull(comparison(b.copy(product = "Auto")))
        assertNull(comparison(b.copy(price = "€290"))); assertNull(comparison(b.copy(amount = 1.0))); assertNull(comparison(b.copy(price = "₹290–320")))
        assertNull(comparison(b.copy(currency = "USD"))); assertNull(comparison(b.copy(product = "Shared")))
        assertNull(RidePrices.compare(mapOf("uber" to RideFare.Live(listOf(a, a), now)), now))
        assertNull(RidePrices.compare(mapOf("uber" to RideFare.Live(emptyList(), now)), now))
        assertNull(RidePrices.compare(mapOf("uber" to live(a.copy(price = "$300")), "ola" to live(b.copy(price = "$290"))), now))
        assertNotEquals(RideQuotes.tripKey(RideCompare.services.first(), start, drop.at), RideQuotes.tripKey(RideCompare.services.first(), start.copy(lat = start.lat + 0.0001), drop.at))
    }
}
