package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

/** Synthetic inputs only. No Android services, location, ride sites or model calls. */
class AskTravelTest {
    private val named = AskTrip("River Hall", "East Gate")
    private val start = LatLng(12.0, 42.0)
    private val drop = RidePlace("River Hall", LatLng(12.1, 42.1))





    @Test fun genericVehicleTypesAskForDestinationBeforeUsingPickupOrGeocoder() {
        listOf("", "cab", "a taxi", "rides", "Ride-share!").forEach { candidate ->
            val plan = AskTravel.plan(AskTrip(candidate, "East Gate"), { error("Do not read GPS") },
                { _, _ -> error("Do not geocode an unspecified destination") }) as AskTravel.Plan.Clarify
            assertEquals(AskTrip("", "East Gate"), plan.question.trip)
            assertFalse(plan.question.pickup)
            assertTrue(plan.question.text.startsWith("Where are you going?"))
        }
    }

    @Test fun correctingMissingDestinationPreservesNamedPickupAndAcceptsRealPlaceWithVehicleWord() {
        val question = AskTravel.Question(AskTrip("", "East Gate"), false, "Where to?")
        val retry = AskTravel.clarify(question, "a ride") as AskTravel.Clarification.Continue
        assertEquals(question.trip, retry.trip)
        val corrected = AskTravel.clarify(question, "Cab House Gallery") as AskTravel.Clarification.Continue
        val asked = mutableListOf<String>()
        val route = AskTravel.plan(corrected.trip, { error("Named pickup must not read GPS") }) { words, _ ->
            asked += words
            AskTravel.Match.One(if (words == "East Gate") RidePlace(words, start) else drop.copy(name = words))
        } as AskTravel.Plan.Route
        assertEquals(listOf("East Gate", "Cab House Gallery"), asked)
        assertEquals("Cab House Gallery", route.drop?.name)
        assertEquals(start, route.pickup)
    }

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
    @Test fun pickupClarificationRetainsDestinationAndNeverReadsCurrentLocation() {
        val question = AskTravel.Question(AskTrip("River Hall"), true, "Where from?")
        val corrected = AskTravel.clarify(question, "37.7955, -122.3937") as AskTravel.Clarification.Continue
        assertEquals(AskTrip("River Hall", "37.7955, -122.3937"), corrected.trip)
        val route = AskTravel.plan(corrected.trip, { error("No GPS needed") }) { place, _ ->
            AskTravel.Match.One(if (place == "River Hall") drop else RidePlace("Pickup", start))
        } as AskTravel.Plan.Route
        assertEquals(start, route.pickup)
        assertEquals(drop, route.drop)
    }

    @Test fun destinationClarificationDoesNotReplacePickupOrTriggerFareComparison() {
        val original = named.copy(compareFares = false)
        val question = AskTravel.Question(original, false, "Where to?")
        val corrected = AskTravel.clarify(question, "   New  Hall  ") as AskTravel.Clarification.Continue
        assertEquals(original.copy(destination = "New Hall"), corrected.trip)
        assertEquals(AskTravel.Clarification.Cancel, AskTravel.clarify(question, "Cancel"))
        assertNull(AskTravel.clarify(question, "What is my battery?"))
        assertNull(AskTravel.clarify(question, "https://example.invalid/place"))
        assertNull(AskTravel.clarify(question, "${TestData.TEST_PREFIX} fake place"))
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
