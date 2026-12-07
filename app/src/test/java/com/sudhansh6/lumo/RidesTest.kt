package com.sudhansh6.lumo

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** R13: ride services are rides.json data; these links are what the removed Kotlin builders produced. */
class RidesTest {
    private val pickup = LatLng(10.0, 20.0)
    private val drop = LatLng(10.05, 20.05)
    private fun service(id: String) = Rides.services.first { it.id == id }

    @Test fun bookingAndQuoteLinksMatchEachServicesDocumentedFormat() {
        assertEquals("https://m.uber.com/ul/?action=setPickup&pickup%5Blatitude%5D=10.0&pickup%5Blongitude%5D=20.0" +
            "&dropoff%5Blatitude%5D=10.05&dropoff%5Blongitude%5D=20.05&dropoff%5Bnickname%5D=Test%20Hall&dropoff%5Bformatted_address%5D=Test%20Hall",
            Rides.book(service("uber"), "Test Hall", pickup, drop))
        assertEquals("https://m.uber.com/ul/?action=setPickup&pickup=my_location&dropoff%5Bnickname%5D=Test%20Hall&dropoff%5Bformatted_address%5D=Test%20Hall",
            Rides.book(service("uber"), "Test Hall", null, null))
        assertEquals("olacabs://app/launch?landing_page=bk&lat=10.0&lng=20.0&drop_lat=10.05&drop_lng=20.05", Rides.book(service("ola"), "Test Hall", pickup, drop))
        assertNull("Ola's link needs a drop-off point", Rides.book(service("ola"), "Test Hall", pickup, null))
        assertEquals("https://m.uber.com/go/product-selection?pickup=" + TypedCardRules.enc("""{"latitude":10.0,"longitude":20.0}""") +
            "&" + TypedCardRules.enc("drop[0]") + "=" + TypedCardRules.enc("""{"latitude":10.05,"longitude":20.05}"""), Rides.quote(service("uber"), pickup, drop))
        assertNull(Rides.quote(service("rapido"), pickup, drop))
    }

    @Test fun onlyLinksThatCarryWordsServeAnAddressOnlyRide() {
        assertEquals("uber", Rides.addressService()?.id)
        assertNull("Lyft's link has no place words", Rides.addressLink(service("lyft"), "Test Hall"))
        assertNull("Ola needs coordinates", Rides.addressLink(service("ola"), "Test Hall"))
        assertEquals("olacabs://app/launch?", service("ola").linkPrefix)
    }

    @Test fun aNewServiceNeedsOnlyData() {
        val link = RideLink(listOf(JsonPrimitive("https://ride.invalid/go?x=1"), JsonArray(listOf(JsonPrimitive("&to={drop.lat},{drop.lng}"), JsonPrimitive("&q={name}")))))
        assertEquals("https://ride.invalid/go?x=1&to=10.05,20.05", Rides.fill(link, "Hall", null, drop))
        assertEquals("https://ride.invalid/go?x=1&q=Hall", Rides.fill(link, "Hall", null, null))
        assertEquals("https://ride.invalid/go?x=1", Rides.fill(link, null, null, null))
    }
}
