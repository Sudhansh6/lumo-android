package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Invented coordinates and "[Test]" places only: no real city, airport or fare is built into the app or its tests. */
class RideCompareTest {
    private val noon = ZonedDateTime.of(2026, 11, 19, 12, 0, 0, 0, ZoneOffset.UTC)
    private val pickup = LatLng(10.0, 20.0)
    private val place = RidePlace("[Test] Riverside Hall", LatLng(10.05, 20.05))
    private val all: (String) -> Boolean = { true }
    private val uberLive = RideFare.Live(listOf(RideQuote("Go", "₹312", 312.0), RideQuote("Auto", "₹140", 140.0)), noon.toInstant().toEpochMilli() - 120_000)
    private val olaLive = RideFare.Live(listOf(RideQuote("Mini", "₹290", 290.0)), noon.toInstant().toEpochMilli())

    private fun inputs(
        pickup: LatLng? = this.pickup, resolve: (String) -> RidePlace? = { place }, signedIn: Set<String> = setOf("uber", "ola"),
        fare: (RideService) -> RideFare = { if (it.id == "uber") uberLive else olaLive }
    ) = RideCompare.Inputs(pickup, resolve, { it.id in signedIn }, { s, _, _ -> fare(s) }, noon.toInstant().toEpochMilli())

    @Test fun showsTheResolvedPlaceAndDistanceAndLiveFaresCheapestFirst() {
        val card = RideCompare.compare(inputs(), all, "riverside hall", noon)!!
        assertTrue(card.header, card.header.startsWith("To [Test] Riverside Hall · ") && card.header.endsWith(" km straight-line"))
        assertEquals("[Test] Riverside Hall", card.place)
        assertEquals("riverside hall", card.query)
        assertTrue(card.resolved)
        assertNull(card.note)
        assertEquals(listOf("Ola", "Uber", "Lyft", "Namma Yatri", "Rapido"), card.rows.map { it.app })
        val uber = card.rows[1]
        assertEquals("₹312", uber.fare)
        assertEquals("Go · live from Uber, 2 min ago", uber.detail)
        assertEquals("Auto ₹140", uber.also)
        assertFalse(uber.cheapest)
        assertTrue(card.rows.first().cheapest)
        assertEquals("standard car · INR", card.comparison)
        assertEquals("Open Ola app · ₹290", card.primary?.label)
        assertEquals(listOf(null, null, null), card.rows.drop(2).map { it.fare })
        assertTrue(card.rows.drop(2).all { it.detail.endsWith("shows its fare in its app") && it.signIn == null })
    }

    @Test fun noSignInMeansNoFareJustSignIn() {
        val card = RideCompare.compare(inputs(signedIn = emptySet()), all, "riverside hall", noon)!!
        val web = card.rows.filter { it.app in setOf("Uber", "Ola") }
        assertTrue(web.all { it.fare == null && it.detail.contains("website") && it.signIn?.action == "ride.signin" && it.signIn?.label == "Sign in to site" && it.book.label == "Open app" })
        assertEquals(listOf("uber", "ola"), web.map { it.signIn!!.id })
        assertNull(card.primary)
        assertTrue(card.rows.none { it.cheapest })
        val pending = RideCompare.compare(inputs(fare = { RideFare.Pending }), all, "riverside hall", noon)!!
        assertEquals("Getting the live fare…", pending.rows.first().detail)
        val none = RideCompare.compare(inputs(fare = { RideFare.Unavailable }), all, "riverside hall", noon)!!
        assertTrue(none.rows.all { it.fare == null })
    }

    @Test fun unplacedWordsOrNoPickupSayWhatIsMissing() {
        val lost = RideCompare.compare(inputs(resolve = { null }), all, "[Test] nowhere", noon)!!
        assertEquals("To [Test] nowhere", lost.header)
        assertFalse(lost.resolved)
        assertTrue(lost.note!!.startsWith("Couldn't find"))
        assertTrue(lost.rows.all { it.fare == null })
        val noFix = RideCompare.compare(inputs(pickup = null), all, "riverside hall", noon)!!
        assertEquals("To [Test] Riverside Hall", noFix.header)
        assertFalse(noFix.resolved)
        assertEquals("Turn on location to see the distance and live fares.", noFix.note)
        val neither = RideCompare.compare(inputs(pickup = null, resolve = { null }), all, "[Test] nowhere", noon)!!
        assertEquals("Couldn't find “[Test] nowhere”. Turn on location for live fares, or change it below.", neither.note)
        assertNull(RideCompare.compare(inputs(), { false }, "riverside hall", noon))
    }

    @Test fun onlyServicesThatRunInThisCountryGetARow() {
        val us = RideCompare.compare(inputs().copy(country = "us"), all, "riverside hall", noon)!!
        assertEquals(listOf("Uber", "Lyft"), us.rows.map { it.app })
        val india = RideCompare.compare(inputs().copy(country = "IN"), all, "riverside hall", noon)!!
        assertEquals(listOf("Ola", "Uber", "Namma Yatri", "Rapido"), india.rows.map { it.app })
        val lyft = RideCompare.services.first { it.id == "lyft" }
        assertNull("Lyft has no web booking", RideCompare.quoteUrl(lyft, pickup, place.at))
        assertEquals("lyft://ridetype?id=lyft&pickup[latitude]=10.0&pickup[longitude]=20.0&destination[latitude]=10.05&destination[longitude]=20.05",
            RideCompare.bookingLink(lyft, "[Test] Hall", pickup, place.at))
        assertEquals("lyft://ridetype?id=lyft&destination[latitude]=10.05&destination[longitude]=20.05", RideCompare.bookingLink(lyft, "[Test] Hall", null, place.at))
    }

    @Test fun theNearestGeocoderResultWithinRangeWins() {
        val far = RidePlace("[Test] Far", LatLng(14.0, 24.0))
        val near = RidePlace("[Test] Near", LatLng(10.02, 20.01))
        assertEquals(near, RideCompare.nearest(listOf(far, near), pickup))
        assertNull(RideCompare.nearest(listOf(far), pickup))
        assertEquals(far, RideCompare.nearest(listOf(far, near), null))
        assertEquals("Riverside Hall, Testville", RideCompare.placeName("Riverside Hall", "Testville", "1 Test Rd", "x"))
        assertEquals("Testville", RideCompare.placeName("12-4", "Testville", "12-4 Test Rd", "x"))
        assertEquals("1 Test Rd", RideCompare.placeName(null, null, "1 Test Rd", "x"))
        assertEquals(LatLng(10.123, 20.456), RideCompare.coordinates("meet at 10.123, 20.456 please"))
        assertEquals(5.5, RideCompare.haversineKm(LatLng(0.0, 0.0), LatLng(0.0, 0.0495)), 0.1)
    }

    @Test fun bookOpensTheServiceAtThisTrip() {
        val card = RideCompare.compare(inputs(), all, "riverside hall", noon)!!
        val uber = RideCompare.cue(card.rows.first { it.app == "Uber" }.book.id, pickup)!!
        assertEquals("com.ubercab", uber.packageName)
        assertTrue(uber.deepLink!!.contains("dropoff%5Blatitude%5D=10.05"))
        assertTrue(uber.deepLink!!.contains("dropoff%5Bnickname%5D=%5BTest%5D+Riverside+Hall") || uber.deepLink!!.contains("dropoff%5Bnickname%5D=%5BTest%5D%20Riverside%20Hall"))
        val ola = RideCompare.cue(card.rows.first { it.app == "Ola" }.book.id, pickup)!!
        assertEquals("olacabs://app/launch?landing_page=bk&lat=10.0&lng=20.0&drop_lat=10.05&drop_lng=20.05", ola.deepLink)
        assertNull("Namma Yatri: launch + copy", RideCompare.cue(card.rows.first { it.app == "Namma Yatri" }.book.id, pickup)!!.deepLink)
        assertEquals("Open app", card.rows.first().book.label)
        val uberSite = RideCompare.services.first { it.id == "uber" }
        assertTrue(RideCompare.quoteUrl(uberSite, pickup, place.at)!!.startsWith("https://m.uber.com/"))
        assertNull(RideCompare.quoteUrl(RideCompare.services.first { it.id == "rapido" }, pickup, place.at))
    }

    @Test fun websiteHandoffIsSeparateAndPreservesTheQuotedTrip() {
        val card = RideCompare.compare(inputs(), all, "riverside hall", noon)!!
        val native = card.rows.single { it.app == "Uber" }
        val site = requireNotNull(RideCompare.websiteRow(native))
        assertEquals("ride.book", native.book.action)
        assertEquals("ride.site", site.book.action)
        assertEquals("Open fare site", site.book.label)
        assertEquals(native.book.id, site.book.id)
        assertNull(site.signIn)
        val target = requireNotNull(RideCompare.websiteTarget(site.book.id))
        assertEquals("uber", target.service.id)
        assertEquals(RideCompare.quoteUrl(target.service, pickup, place.at), target.url)
        assertNull(RideCompare.websiteTarget(site.book.id.replace("app=uber", "app=other")))
        assertNull(RideCompare.websiteTarget(RideCompare.bookId(target.service, place.name, place.at, null)))
    }

    @Test fun aBrokenRecipeSaysFixingAndLiveQuotesShowTheirPickupTime() {
        val fixing = RideCompare.compare(inputs(fare = { if (it.id == "uber") RideFare.Fixing else olaLive }), all, "riverside hall", noon)!!
        assertEquals("Uber prices unavailable: fixing", fixing.rows.first { it.app == "Uber" }.detail)
        assertNull(fixing.rows.first { it.app == "Uber" }.fare)
        val eta = RideFare.Live(listOf(RideQuote("Go", "₹312", 312.0, etaMin = 4)), noon.toInstant().toEpochMilli())
        val card = RideCompare.compare(inputs(fare = { if (it.id == "uber") eta else RideFare.Unavailable }), all, "riverside hall", noon)!!
        assertEquals("Go · Pickup in 4 min · live from Uber, just now", card.rows.first().detail)
    }

    @Test fun pickupFixesMustBeRecentAndPrecise() {
        assertTrue(RideCompare.usableFix(10_000_000_000, 50f))
        assertFalse(RideCompare.usableFix(901_000_000_000, 50f))
        assertFalse(RideCompare.usableFix(10_000_000_000, 5_000f))
        assertFalse(RideCompare.usableFix(-1, 50f))
    }



    @Test fun rendersThePlaceWithDistinctSignInAndAppActions() {
        val html = HomeRenderer.typed(RideCompare.compare(inputs(signedIn = setOf("uber")), all, "riverside hall", noon)!!)
        assertTrue(html.contains("<form class=\"tc-ride-to\" data-ride=\"riverside hall\"><input name=\"to\" value=\"[Test] Riverside Hall\""))
        assertTrue(html.contains("data-action=\"ride.signin\" data-id=\"ola\">Sign in to site</button>"))
        assertTrue(html.contains(">Open app</button>"))
        assertFalse(html.contains(">Book</button>"))
        assertTrue(html.contains("Where fares come from"))
        assertFalse(html.contains("est."))
        val shell = File("src/main/assets/genui/shell.html").readText()
        assertTrue(shell.contains("window.Lumo.action('ride.retarget'"))
    }


}
