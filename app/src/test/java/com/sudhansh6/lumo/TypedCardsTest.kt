package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TypedCardsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 11, 19, 9, 0, 0, 0, zone)

    @Test fun picksCardKindsFromIntentWords() {
        assertEquals(TypedCardRules.Kind.FLIGHT, TypedCardRules.kind("when is my flight"))
        assertEquals(TypedCardRules.Kind.TRIP, TypedCardRules.kind("show my Springfield trip"))
        assertEquals(TypedCardRules.Kind.PACKAGE, TypedCardRules.kind("where is my package"))
        assertEquals(TypedCardRules.Kind.RESTAURANT, TypedCardRules.kind("where is dinner tonight"))
        assertEquals(TypedCardRules.Kind.PRODUCT, TypedCardRules.kind("buy an Acme anvil"))
        assertNull(TypedCardRules.kind("what did Priya say"))
    }

    @Test fun acceptedTravelReadingExposesExplicitFieldsAndItsOwnCheckInNotice() {
        val item = LumoNotificationItem("[Test] flight", "test.airline", "[Test] Airline", "[Test] Flight LM 101 · TST → FAK",
            "2026-11-19. Departure 13:45. Gate A2.", now.minusMinutes(3).toInstant().toEpochMilli(), false, canOpen = true)
        val normalized = ContextBuilder.notification(item)
        val decision = decisionFixture(normalized, kind = "flight", trip = true)
        val readings = TypedCardRules.readings(listOf(item), now, mapOf(item.key to decision))!!
        val card = readings.getValue(item.key).card as TypedCard.Flight
        assertEquals("13:45", card.departs); assertEquals("A2", card.gate)
        assertNull(card.arrives); assertNotNull(card.day); assertNull(card.ride)
        assertEquals(CardCta("Open flight update", action = "notification.open", id = item.key, primary = true), card.open)
        assertNull(TypedCardRules.readings(listOf(item), now))
        assertNull(TypedCardRules.readings(listOf(item.copy(text = "[Test] revised")), now, mapOf(item.key to decision)))
    }

    @Test fun liveFoodOrderUsesOnlyAcceptedServiceAndTransactionEvidence() {
        val notice = LumoNotificationItem("[Test] meal", TypedCardRules.ZOMATO, "[Test] Food", "[Test] On the way",
            "Order #A1234. 2 items. ETA: 15 min.", now.minusMinutes(5).toInstant().toEpochMilli(), false, canOpen = true)
        val decision = decisionFixture(ContextBuilder.notification(notice), kind = "food")
        val reading = TypedCardRules.classifiedOrder(notice, now, decision)!!
        assertEquals("ETA 15 min · 2 items", (reading.card as TypedCard.Package).detail)
        assertNull(TypedCardRules.classifiedOrder(notice, now))
        assertNull(TypedCardRules.classifiedOrder(notice.copy(text = "[Test] Promotion"), now, decision))
        assertNull(TypedCardRules.classifiedOrder(notice, now.plusHours(2), decision))
    }

    @Test fun aBillShowsStatedTotalAndDateButCannotPrefillAPayment() {
        val bill = LumoNotificationItem("[Test] bill", "test.utility", "[Test] Utility", "[Test] Monthly bill",
            "Amount due: ₹240.00. Due on 2026-11-22.", now.toInstant().toEpochMilli(), false, canOpen = true)
        val decision = decisionFixture(ContextBuilder.notification(bill), kind = "bill")
        val card = TypedCardRules.classifiedBill(bill, now, decision)!!
        assertTrue(card.due.startsWith("₹240.00"))
        assertEquals("notification.open", card.open.action)
        assertNull(TypedCardRules.classifiedBill(bill, now))
        assertEquals(TypedCardRules.Kind.BILL, TypedCardRules.kind("What bills are due?"))
    }

    @Test fun parsesAFlightNotificationWithoutInventingFields() {
        val e = Evidence(
            "[Test] Flight LM 101 is on time",
            "Springfield to Shelbyville · TST → FAK\nDeparts 9:25 PM, arrives 12:10 AM. Terminal 1 Gate 15",
            app = "Test Air", notificationKey = "k1"
        )
        val card = TypedCardRules.flight(e, now)!!
        assertEquals("TST", card.fromCode); assertEquals("FAK", card.toCode)
        assertEquals("LM 101", card.flightNo)
        assertEquals("9:25 PM", card.departs); assertEquals("12:10 AM", card.arrives)
        assertEquals("1", card.terminal); assertEquals("15", card.gate)
        assertNull("no real departure instant, so no leave-by", card.leaveBy)
        assertEquals("Book a ride", card.ride!!.label)
        assertTrue(card.ride!!.uri.startsWith("https://m.uber.com/ul/"))
        assertEquals("From a Test Air notification", card.source)
    }

    @Test fun calendarFlightGetsAnEstimatedLeaveBy() {
        val departs = now.plusHours(6).toInstant().toEpochMilli()
        val card = TypedCardRules.flight(Evidence("[Test] Flight to Ogdenville", "TST → FAK", app = "Calendar", atMillis = departs), now)!!
        assertEquals("TST", card.fromLine); assertEquals("to FAK", card.toLine)
        assertEquals("3:00 PM", card.departs)
        assertEquals("Leave by 1:00 PM", card.leaveBy)
    }

    @Test fun textWithoutARouteIsNotAFlight() {
        assertNull(TypedCardRules.flight(Evidence("Flight deals", "50% off this weekend"), now))
    }

    private fun item(key: String, title: String, text: String, app: String = "Acme Store", at: Long = 1L) =
        LumoNotificationItem(key, "com.acme.store", app, title, text, at, canReply = false)

    @Test fun notificationCardsComeOnlyFromUnderstanding() {
        val shipped = item("n9", "[Test] Shipped", "Your order of Acme Rocket Skates has shipped")
        // No understanding step registered: no typed card, however the text reads (docs/SPEC.md).
        assertNull(TypedCardRules.understood(TypedCardRules.Kind.PACKAGE, listOf(shipped), now, readings = null))
        // Understood, but as something else: still no Package card; the rules never decide the kind.
        val other = mapOf("n9" to NotificationReading(NotificationTier.INBOX, 0.9f, card = null))
        assertNull(TypedCardRules.understood(TypedCardRules.Kind.PACKAGE, listOf(shipped), now, other))
        // Understood as a package: the reading's fields stay; only its own notification opens; empty fields are filled.
        val pkg = TypedCard.Package("Acme Rocket Skates", steps = listOf("Ordered", "Shipped"), current = 1, ctas = listOf(
            CardCta("Track in app", "https://acme.example/track"), CardCta("Open", action = "notification.open", id = "n9")))
        val read = mapOf("n9" to NotificationReading(NotificationTier.HOME_NOW, 0.82f, card = pkg))
        val card = TypedCardRules.understood(TypedCardRules.Kind.PACKAGE, listOf(shipped), now, read) as TypedCard.Package
        assertEquals("Acme Rocket Skates", card.title)
        assertEquals(1, card.current)
        assertEquals("Acme Store", card.carrier)
        assertEquals(listOf("notification.open"), card.ctas.map { it.action })
    }

    @Test fun understoodFlightGetsEntitiesFromItsOwnTextButNoCrossAppRide() {
        val n = item("f1", "[Test] Flight TS 123", "Springfield SPF → OGD Ogdenville. Departs 6:40 PM, Terminal 2, Gate 14")
        val reading = TypedCard.Flight("Springfield", "to Ogdenville", ride = CardCta("Book a ride", "https://m.uber.com/ul/"))
        val card = TypedCardRules.understood(TypedCardRules.Kind.FLIGHT, listOf(n), now,
            mapOf("f1" to NotificationReading(NotificationTier.HOME_NOW, 0.9f, card = reading))) as TypedCard.Flight
        assertEquals("Springfield", card.fromLine)
        assertEquals("14", card.gate)
        assertEquals("2", card.terminal)
        assertEquals("6:40 PM", card.departs)
        assertNull(card.ride)
        assertNull(TypedCardRules.understood(TypedCardRules.Kind.PACKAGE, listOf(n), now,
            mapOf("f1" to NotificationReading(NotificationTier.HOME_NOW, 0.9f, card = reading))))
    }

    @Test fun productsOnlyFromTheUsersOwnWords() {
        assertEquals("Acme Jet Pack", TypedCardRules.productQuery("buy Acme Jet Pack on Amazon"))
        assertNull(TypedCardRules.productQuery("show my orders"))
    }

    @Test fun restaurantFromACalendarEventOpensDirections() {
        val card = TypedCardRules.restaurant(Evidence("[Test] Dinner at Acme Diner", "1 Test Street, Springfield", app = "Calendar"), zomatoInstalled = true, swiggyInstalled = false)!!
        assertEquals("1 Test Street, Springfield", card.name)
        assertEquals("1 Test Street, Springfield", card.address)
        assertNull(card.cuisine); assertNull(card.distance)
        assertTrue(card.ctas[0].uri.startsWith("https://www.google.com/maps/dir/?api=1&destination=1%20Test%20Street"))
        assertEquals("app.launch", card.ctas[1].action)
        assertNull(TypedCardRules.restaurant(Evidence("Standup", "", app = "Calendar"), true, true))
    }

    @Test fun tripCountsDays() {
        val start = now.minusDays(1).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val end = now.plusDays(2).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val trip = TypedCardRules.trip("[Test] Springfield trip", start, end, listOf(Evidence("[Test] Lard Lad visit", "Main Street", atMillis = now.plusHours(10).toInstant().toEpochMilli())), now)
        assertEquals("Nov 19 · Day 2 of 3", trip.dayLine)
        assertEquals("Thu 7:00 PM", trip.rows.single().time)
    }

    @Test fun rendererDrawsOnlyKnownFieldsAndSafeButtons() {
        val html = HomeRenderer.typed(TypedCard.Flight("Springfield", "to Shelbyville", departs = "9:25 PM", fromCode = "TST", ride = CardCta("Book a ride", "https://m.uber.com/ul/", primary = true), source = "From a Test Air notification"))
        assertTrue(html.contains("tc-route")); assertTrue(html.contains("data-uri=\"https://m.uber.com/ul/\""))
        assertFalse("no gate known, none drawn", html.contains("Gate"))
        assertTrue(html.contains("data-follow="))
        val unsafe = HomeRenderer.typed(TypedCard.Ride("Current location", "Home", ctas = listOf(CardCta("Go", "javascript:alert(1)"))))
        assertFalse(unsafe.contains("javascript:"))
        val done = HomeRenderer.typed(TypedCard.Done("Reading is hidden", pill = CardCta("Undo", action = "ask.undo", id = "4")))
        assertTrue(done.contains("data-action=\"ask.undo\" data-id=\"4\"")); assertTrue(done.contains("pill wide"))
    }

    @Test fun cardHeightsCoverEveryType() {
        val cards = listOf(
            TypedCard.Flight("A", "to B"), TypedCard.Trip("T", "d", emptyList()), TypedCard.Ride("p", "d", ctas = emptyList()),
            TypedCard.ProductGrid("g", List(4) { TypedCard.Product("x$it") }), TypedCard.ProductSheet(TypedCard.Product("x")),
            TypedCard.Restaurant("r", ctas = emptyList()), TypedCard.Package("p", null, listOf("a"), 0, emptyList()),
            TypedCard.Done("d", pill = CardCta("Undo", action = "ask.undo"))
        )
        cards.forEach { assertNotNull(AskProtocol.typedHeightDp(it).takeIf { h -> h in 80..900 }) }
    }
}
