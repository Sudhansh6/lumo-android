package com.sudhansh6.lumo

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One invented day over the actual skills and renderer, not a second launcher workflow. */
class DayToDayReplayTest {
    private val morning = ZonedDateTime.parse("2030-01-22T08:00:00-08:00")
    private val at = morning.toInstant().toEpochMilli()
    private val hour = 3_600_000L

    @Test fun unrelatedItemsDoNotKeepAStaleCardOrStealTheNextAction() {
        val flight = ContextBuilder.mail("test-travel",
            EmailMessage("INBOX", 12L, "test@travel.invalid", subject = "[Test] TST → FAK",
                date = at - 6 * 24 * hour, text = "[Test] 2030-01-23T02:00:00Z"))
        val returnMail = ContextBuilder.notification(LumoNotificationItem(
            "test-return", "test.shop", "[Test] Shop", "[Test] Shop",
            "Return request confirmed\nDrop off by Mon, Jan 28\nDropoff location [Test] Parcel Desk, 1 Test Ave",
            at, canReply = false, canOpen = true, category = "email", hasPeople = true))
        val fresh = LumoNotificationItem("test-message", "test.messages", "[Test] Messages", "[Test] Sam",
            "[Test] Could you reply?", at, canReply = true, canOpen = true, category = "msg", sender = "[Test] Sam")
        val stale = fresh.copy(key = "test-week-old", title = "[Test] Jo", sender = "[Test] Jo",
            text = "[Test] Week old question", postTime = at - 7 * 24 * hour)
        val meeting = Item("test-meeting", "calendar", title = "[Test] Daily review",
            place = "[Test] Studio, 1 Test Ave", at = at + hour, end = at + 2 * hour)
        val items = listOf(flight, returnMail, ContextBuilder.notification(fresh), ContextBuilder.notification(stale), meeting)
        val decisions = mapOf(flight.id to decisionFixture(flight, kind = "flight", trip = true),
            returnMail.id to decisionFixture(returnMail, kind = "shipment", stage = "return"))
        val skills = skillFixtures()
        fun home(time: ZonedDateTime) = HomeFloor.compose(items, skills, time, decisions = decisions, installed = { true })
        val day = home(morning)
        val html = HomeRenderer.render(morning, day)
        assertTrue(day.skills.any { it.item.id == fresh.key && it.skill.show.section == "needs" })
        assertTrue(day.skills.any { it.item.id == meeting.id && it.skill.show.section == "coming" })
        assertTrue(day.skills.any { it.item.id == returnMail.id && it.skill.show.section == "todo" })
        assertTrue(html.contains("[Test] Parcel Desk"))
        assertFalse(day.skills.any { row -> row.items.any { it.id == stale.key } })
        assertFalse(html.contains("Week old question"))
        assertEquals(at - 7 * 24 * hour, stale.postTime)
        assertTrue(home(morning.plusMinutes(31)).skills.any { it.item.id == meeting.id && it.skill.show.section == "needs" })
        assertTrue(home(morning.plusHours(3)).skills.none { it.item.id == meeting.id })
        val trip = home(morning.plusHours(8)).skills.single { it.item.id == flight.id && it.skill.id == "flight" }
        val ride = trip.skill.show.actions.single { it.tool == "ride" }
        assertEquals("TST", CardActions.skillDestination(ride, trip.item, UiConfig()))
    }
}
