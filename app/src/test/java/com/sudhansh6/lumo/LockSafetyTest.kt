package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class LockSafetyTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 11, 19, 9, 35, 0, 0, zone).toInstant().toEpochMilli()
    private val minute = 60_000L

    private fun notice(pkg: String, app: String, title: String, text: String, ago: Long = 5, ongoing: Boolean = false, allowed: Boolean = true) =
        LockNotice(pkg, app, title, text, now - ago * minute, ongoing, guardAllowed = allowed)

    private fun event(id: Long, title: String, startIn: Long, length: Long = 30, location: String = "") =
        LockEvent(id, title, now + startIn * minute, now + (startIn + length) * minute, location)

    private fun compose(notices: List<LockNotice> = emptyList(), events: List<LockEvent> = emptyList(), allowTitles: Boolean = false, hidden: Set<String> = emptySet()) =
        LockSafety.compose(notices, events, now, zone, allowTitles, is24h = false, hiddenLive = hidden, locale = Locale.US)

    private fun texts(model: LockModel) = model.lines.map { it.text } + model.lines.map { it.trailing } +
        listOfNotNull(model.live?.title, model.live?.place, model.live?.hero) + model.live?.facts.orEmpty().map { it.value } + model.header.text

    @Test
    fun otpBecomesOneSecurityCheckWithoutTheCodeOrSender() {
        val model = compose(listOf(notice("com.google.android.apps.messaging", "Messages", "HDFCBK", "482913 is your OTP for login")))
        assertEquals(listOf("1 security check waiting"), model.lines.map { it.text })
        assertEquals(LockKind.SECURITY, model.lines.single().kind)
        assertTrue(texts(model).none { it.contains("482913") || it.contains("HDFC") })
    }

    @Test
    fun signInPromptsAreSecurityChecks() {
        val model = compose(listOf(
            notice("com.google.android.gms", "Google Play services", "New sign-in", "Was this you? Pixel 9 in Mumbai"),
            notice("com.google.android.apps.authenticator2", "Authenticator", "Approve", "Tap to approve")
        ))
        assertEquals("2 security checks waiting", model.lines.first().text)
        assertTrue(texts(model).none { it.contains("Mumbai") || it.contains("Pixel") })
    }

    @Test
    fun bankSmsAndPaymentAppsShowNoAmountOrAppName() {
        val model = compose(listOf(
            notice("com.google.android.apps.messaging", "Messages", "AX-HDFCBK", "Rs. 2,500.00 debited from A/c XX1234", ago = 2),
            notice("com.phonepe.app", "PhonePe", "Payment received", "₹599 from Rahul", ago = 3)
        ))
        assertEquals(listOf("2 payment updates"), model.lines.map { it.text })
        assertTrue(texts(model).none { it.contains("2,500") || it.contains("599") || it.contains("PhonePe") || it.contains("Rahul") })
    }

    @Test
    fun chatsShowAppAndCountNeverSenderBodyOrTopic() {
        val model = compose(listOf(
            notice("com.whatsapp", "WhatsApp", "Rahul", "See you at the airport, I paid for the cab", ago = 1),
            notice("com.whatsapp", "WhatsApp", "Mom", "Did the doctor call?", ago = 4)
        ))
        assertEquals(listOf("WhatsApp · 2 new"), model.lines.map { it.text })
        assertEquals(LockKind.MESSAGE, model.lines.single().kind)
        assertTrue(texts(model).none { it.contains("Rahul") || it.contains("Mom") || it.contains("airport") || it.contains("doctor") })
    }

    @Test
    fun healthAndPrivateAppsAreCountedWithoutTheirNames() {
        val model = compose(listOf(
            notice("com.sec.android.app.shealth", "Samsung Health", "Heart rate", "High heart rate detected"),
            notice("com.tinder", "Tinder", "New match", "Priya liked you")
        ))
        assertEquals(setOf("1 health update", "1 notification"), model.lines.map { it.text }.toSet())
        assertTrue(texts(model).none { it.contains("Tinder") || it.contains("Priya") || it.contains("Heart") || it.contains("Health ") })
    }

    @Test
    fun deliveryShowsAFixedStatusPhraseOnly() {
        val input = notice("in.amazon.mShop.android.shopping", "Amazon", "Order #402-1234567", "Your package with Kindle is out for delivery")
        val approved = input.copy(businessKind = NotificationMeaningKind.SHIPMENT)
        val model = compose(listOf(approved))
        assertEquals(listOf("Amazon · Out for delivery"), model.lines.map { it.text })
        assertTrue(texts(model).none { it.contains("Kindle") || it.contains("402") })
        assertEquals(LockKind.PRIVATE, LockSafety.classify(input).kind)
        assertEquals(LockKind.PRIVATE, LockSafety.classify(approved.copy(guardAllowed = false)).kind)
    }

    @Test
    fun ongoingAndSystemNotificationsAreHidden() {
        val model = compose(listOf(
            notice("com.spotify.music", "Spotify", "Song", "Artist", ongoing = true),
            notice("com.android.systemui", "System UI", "USB debugging", "connected")
        ))
        assertTrue(model.lines.isEmpty())
        assertEquals("Nothing new.", model.header.text)
    }

    @Test
    fun securityRanksFirstAndAtMostThreeLinesShow() {
        val model = compose(listOf(
            notice("com.whatsapp", "WhatsApp", "A", "hi", ago = 1),
            notice("com.Slack", "Slack", "B", "hi", ago = 2),
            notice("com.instagram.android", "Instagram", "C", "hi", ago = 3),
            notice("com.google.android.apps.messaging", "Messages", "Bank", "Your verification code is 1234", ago = 30)
        ))
        assertEquals(LockSafety.MAX_LINES, model.lines.size)
        assertEquals(LockKind.SECURITY, model.lines.first().kind)
    }

    @Test
    fun eventTitlesAreMaskedUnlessAllowed() {
        val masked = compose(events = listOf(event(1, "Standup", startIn = 25)))
        assertEquals("Event", masked.live?.title)
        assertTrue(masked.live!!.titleMasked)
        val allowed = compose(events = listOf(event(1, "Standup", startIn = 25)), allowTitles = true)
        assertEquals("Standup", allowed.live?.title)
        assertFalse(allowed.live!!.titleMasked)
    }

    @Test
    fun sensitiveTitlesStayMaskedEvenWhenAllowed() {
        listOf("Dr. Rao checkup", "Therapy", "Call 9876543210", "Pay credit card bill", "Interview at Acme", "Lunch with a@b.com")
            .forEach { assertNull(it, LockSafety.safeTitle(it, allowed = true)) }
        assertEquals("Design review", LockSafety.safeTitle(" Design  review ", allowed = true))
        assertNull(LockSafety.safeTitle("Design review", allowed = false))
    }

    @Test
    fun placeIsVideoCallOrTheFirstSegmentWithoutNumbers() {
        assertEquals("Blue Tokai", LockSafety.safePlace("Blue Tokai, 12 MG Road, Bengaluru 560001", allowed = true))
        assertEquals("Video call", LockSafety.safePlace("https://meet.google.com/abc-defg-hij", allowed = true))
        assertNull(LockSafety.safePlace("221B Baker Street", allowed = true))
        assertNull(LockSafety.safePlace("Apollo Hospital, Jubilee Hills", allowed = true))
        assertNull(LockSafety.safePlace("Blue Tokai", allowed = false))
    }

    @Test
    fun liveSlotShowsTheNextEventWithinThreeHours() {
        val model = compose(events = listOf(event(7, "Standup", startIn = 25, location = "Room Lotus")), allowTitles = true)
        val live = model.live!!
        assertEquals("Starts", live.heroLabel)
        assertEquals("10:00", live.hero)
        assertEquals(listOf(LockFact("In", "25 min"), LockFact("Ends", "10:30 AM")), live.facts)
        assertEquals("Room Lotus", live.place)
        assertTrue(live.soon)
        assertEquals("You have 1 thing today.", model.header.text)
        assertEquals("1 thing", model.header.bold)
    }

    @Test
    fun inProgressEventCountsDownToItsEnd() {
        val live = compose(events = listOf(event(3, "Standup", startIn = -10, length = 40))).live!!
        assertEquals("Ends", live.heroLabel)
        assertEquals("10:05", live.hero)
        assertEquals(LockFact("Left", "30 min"), live.facts.first())
    }

    @Test
    fun laterEventsBecomeLinesAndHiddenLiveFallsThrough() {
        val far = event(2, "Gym", startIn = 245)
        val model = compose(events = listOf(far), allowTitles = true)
        assertNull(model.live)
        assertEquals(listOf("Gym"), model.lines.map { it.text })
        assertEquals("1:40 PM · in 4 h 5 min", model.lines.single().trailing)

        val soon = event(1, "Standup", startIn = 25)
        val hidden = compose(events = listOf(soon), hidden = setOf(LockSafety.liveKey(soon)))
        assertNull(hidden.live)
        assertEquals(listOf("Event"), hidden.lines.map { it.text })
    }

    @Test
    fun headerCountsNotificationsWhenNothingNeedsAttention() {
        val model = compose(listOf(notice("com.whatsapp", "WhatsApp", "A", "hi"), notice("com.Slack", "Slack", "B", "yo")))
        assertEquals("2 new notifications.", model.header.text)
        assertEquals("2 new notifications", model.header.bold)
    }

    @Test
    fun guardNonAllowItemsBecomeALabelFreeCount() {
        val model = compose(listOf(
            notice("com.whatsapp", "WhatsApp", "Rahul", "about my therapy session", allowed = false),
            notice("in.amazon.mShop.android.shopping", "Amazon", "Order", "Out for delivery", allowed = false)
        ))
        assertEquals(listOf("2 notifications"), model.lines.map { it.text })
        assertTrue(texts(model).none { it.contains("WhatsApp") || it.contains("Amazon") || it.contains("delivery") })
    }

    @Test
    fun guardNonAllowSecurityPromptStillCountsAsASecurityCheck() {
        val model = compose(listOf(notice("com.google.android.apps.messaging", "Messages", "Bank", "OTP 554433 for login", allowed = false)))
        assertEquals(listOf("1 security check waiting"), model.lines.map { it.text })
    }

    @Test
    fun uninspectedNoticesFailClosed() {
        val unchecked = LockNotice("com.whatsapp", "WhatsApp", "Rahul", "hi", now)
        assertEquals(LockKind.PRIVATE, LockSafety.classify(unchecked).kind)
    }

    @Test
    fun noNotificationTitleOrBodyEverReachesTheScreen() {
        val secrets = listOf("Zephyrine", "Quillon", "Marisol", "Thorvald", "Ysolde")
        val pkgs = listOf("com.whatsapp", "com.google.android.apps.messaging", "com.example.shop", "com.phonepe.app", "com.unknown.app")
        val notices = pkgs.flatMapIndexed { i, pkg ->
            secrets.mapIndexed { j, secret ->
                notice(pkg, "App$i", "$secret sent", listOf("hello $secret", "out for delivery $secret", "flight $secret boarding", "OTP 99$j$j for $secret", "dear $secret")[j], ago = (i * 5 + j).toLong(), allowed = (i + j) % 2 == 0)
            }
        }
        val model = compose(notices, allowTitles = true)
        assertTrue(model.lines.isNotEmpty())
        assertTrue(texts(model).none { text -> secrets.any { text.contains(it) } || text.contains("99") })
    }
}
