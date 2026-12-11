package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class AppCuesTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 11, 19, 10, 0, 0, 0, zone).toInstant()
    private val time = DateTimeFormatter.ofPattern("HH:mm")
    private fun at(hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 11, 19, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    private class Apps(vararg val packages: String, val browser: String? = null) : AppCues.Apps {
        override fun installed(packageName: String) = packageName in packages
        override fun label(packageName: String) = mapOf("net.one97.paytm" to "Paytm", "com.whatsapp" to "WhatsApp", "com.android.chrome" to "Chrome", "in.amazon.mShop.android.shopping" to "Amazon", "com.makemytrip" to "MakeMyTrip")[packageName]
        override fun handler(url: String) = browser
    }

    @Test fun meetingLinkJoinsFromTenMinutesBefore() {
        val event = CalendarContext(1, "Design review", at(10, 8), at(11), description = "Join: https://meet.google.com/abc-defg-hij")
        val cue = AppCues.forEvent(event, now, zone, Apps("com.google.android.apps.tachyon"), time).single()
        assertEquals("Join in Meet", cue.label)
        assertEquals("https://meet.google.com/abc-defg-hij", cue.deepLink)
        assertEquals("Starts at 10:08", cue.reason)
        // Too early: nothing; Meet missing: the app that opens the link, by its real name.
        assertTrue(AppCues.forEvent(event.copy(startMillis = at(10, 30)), now, zone, Apps("com.google.android.apps.tachyon"), time).isEmpty())
        assertEquals("Join in Chrome", AppCues.forEvent(event, now, zone, Apps(browser = "com.android.chrome"), time).single().label)
        assertEquals("Join in Zoom", AppCues.forEvent(event.copy(description = "https://us02web.zoom.us/j/123456789"), now, zone, Apps("us.zoom.videomeetings"), time).single().label)
    }

    @Test fun addressGivesDirectionsWithLeaveBy() {
        val event = CalendarContext(2, "Dinner", at(20), at(21), "Toit, 100 Feet Road, Indiranagar")
        val cue = AppCues.forEvent(event, now, zone, Apps(AppCues.MAPS), time, leaveByMillis = at(19, 15)).single()
        assertEquals("Directions in Maps", cue.label)
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=Toit%2C%20100%20Feet%20Road%2C%20Indiranagar", cue.deepLink)
        assertEquals("Leave by about 19:15", cue.reason)
        assertTrue(AppCues.forEvent(event, now, zone, Apps(), time).isEmpty())
    }

    @Test fun aConfidentBusinessKindCanOnlyOpenItsOwnInstalledApp() {
        val post = LumoNotificationItem("post-1", "test.airline", "Bracken Air", "Gate changed",
            "Booked flight XY 512 boards at B4", at(9, 55), canReply = false, canOpen = true)
        val low = post.copy(classification = NotificationClassification(NotificationMeaningKind.TRAVEL, 0.69f))
        val high = post.copy(classification = NotificationClassification(NotificationMeaningKind.TRAVEL, 0.90f))
        val apps = Apps("test.airline", AppCues.MAPS)
        assertEquals(null, AppCues.forNotification(post, apps))
        assertEquals(null, AppCues.forNotification(low, apps))
        val cue = requireNotNull(AppCues.forNotification(high, apps))
        assertEquals("test.airline", cue.packageName)
        assertEquals("post-1" to NotificationTap.revision(high),
            NotificationTap.cardTarget(cue.deepLink!!.removePrefix(AppCues.NOTIFICATION)))
        assertEquals("", cue.prefill.destination)
        assertEquals(null, AppCues.forNotification(high, Apps(AppCues.MAPS)))
        assertEquals(null, AppCues.forNotification(high.copy(canOpen = false), apps))
        assertEquals(null, AppCues.forNotification(high.copy(category = "email"), apps))
        assertEquals(null, AppCues.forNotification(high.copy(title = "Verification code", text = "Use code 957426"), apps))
    }

    @Test fun noteLinksOpenInNotionOrDrive() {
        val text = "Plan https://www.notion.so/team/Goa-trip-1a2b and https://docs.google.com/document/d/xyz"
        assertEquals(listOf("Open in Notion"), AppCues.forNote(text, Apps("notion.id")).map { it.label })
        assertEquals(listOf("Open in Notion", "Open in Drive"), AppCues.forNote(text, Apps("notion.id", "com.google.android.apps.docs")).map { it.label })
        assertTrue(AppCues.forNote(text, Apps()).isEmpty())
    }
}
