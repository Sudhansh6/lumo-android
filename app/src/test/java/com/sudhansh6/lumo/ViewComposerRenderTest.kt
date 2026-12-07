package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class ViewComposerRenderTest {
    @Test fun scopedHomeShowsTheFocusOwnItemsGroupedAndOpenable() {
        val zone = java.time.ZoneId.of("America/Los_Angeles")
        val at = ZonedDateTime.of(2026, 12, 18, 9, 30, 0, 0, zone).toInstant().toEpochMilli()
        val html = HomeRenderer.focusItems(listOf(
            FocusItem("n1", FocusKind.PAGE, "[Test] Packing list", text = "Boots\nWater", target = "lumo-page:p-test1"),
            FocusItem("f1", FocusKind.FLIGHT, "[Test] SFO → LAS", start = at, target = "https://example.com/trip"),
            FocusItem("m1", FocusKind.MESSAGE, "[Test] Park permit", target = "mail:opaque"),
        ), null, zone)
        assertTrue(html.indexOf("Bookings") < html.indexOf("Notes"))
        assertTrue(html.contains("Flight · Fri, Dec 18 · 9:30 AM"))
        assertTrue(html.contains("data-uri=\"lumo://page/p-test1\""))
        assertTrue(html.contains("data-uri=\"https://example.com/trip\""))
        assertTrue("an unsafe target falls back to Search", html.contains("data-search=\"[Test] Park permit\""))
        assertTrue(html.contains("Boots"))
        assertTrue(HomeRenderer.focusItems(emptyList(), "Gathering what’s related…", zone).contains("Gathering what’s related…"))
    }

    private val now = ZonedDateTime.parse("2026-12-05T12:00:00Z")
    private fun hit(id: String, section: String, title: String, text: String = "") = SkillHit(
        Skill(id, "[Test] Reason", listOf(SkillMatch()), SkillShow(section, actions = listOf(SkillAction("open")))),
        listOf(Item("[Test] $id", "notification", title = title, text = text, at = now.toInstant().toEpochMilli())))
    @Test fun emptyStateIsQuietAndHasNoSecondClock() {
        val html = HomeRenderer.render(now)
        assertTrue(html.contains("Nothing needs you")); assertFalse(html.contains("<time"))
        assertFalse(html.contains("For you")); assertFalse(html.contains("data-page-id=\"ask\""))
    }
    @Test fun everythingIsEscapedAndSourceIdsAreOpaque() {
        val html = HomeRenderer.render(now, LocalHome(skills = listOf(hit("one", "needs", "[Test] Asha <b>", "[Test] <script>"))))
        assertTrue(html.contains("Asha &lt;b&gt;")); assertTrue(html.contains("&lt;script&gt;"))
        assertFalse(html.contains("<script>")); assertFalse(html.contains("data-id=\"[Test]"))
        assertTrue(html.contains("data-skill=\""))
    }
    @Test fun homeDrawsOnlyCurrentSkillSectionsAndPutsSecondaryContentUnderMore() {
        val local = LocalHome(skills = listOf(hit("needs", "needs", "[Test] Reply"), hit("now", "now", "[Test] Timer"),
            hit("coming", "coming", "[Test] Meeting")), moreNeeds = 3, pages = listOf(PageChip("p-test", null, "[Test] Notes")))
        val html = HomeRenderer.render(now, local)
        assertTrue(html.indexOf("Needs you") < html.indexOf(">Now<"))
        assertTrue(html.indexOf("<summary>More") < html.indexOf("Coming up"))
        assertTrue(html.contains("3 more")); assertFalse(html.contains("offer.review"))
    }

    @Test fun sendersShowNamesOrBrandsNeverRawAddresses() {
        assertEquals("Ann Lee", displaySender("\"Ann Lee\" <ann@example.com>"))
        assertEquals("Amazon", displaySender("return@amazon.com"))
        assertEquals("Linkedin", displaySender("<jobs@mail.linkedin.com>"))
        assertEquals("Example", displaySender("hi@example.co.uk"))
    }

    @Test
    fun aStaysCheckInAndCheckOutAreOneRow() {
        val zone = java.time.ZoneId.of("America/Los_Angeles")
        val inAt = java.time.ZonedDateTime.of(2026, 12, 28, 16, 0, 0, 0, zone).toInstant().toEpochMilli()
        val outAt = java.time.ZonedDateTime.of(2026, 12, 29, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        val html = HomeRenderer.focusItems(listOf(
            FocusItem("a", FocusKind.PLAN, "[Test] Stay at The Linq", start = inAt),
            FocusItem("b", FocusKind.PLAN, "[Test] Stay at The Linq", start = outAt)), null, zone)
        assertEquals(1, Regex("<button class=\"row\"").findAll(html).count())
        assertTrue("Mon, Dec 28 · 4:00 PM – Tue, Dec 29" in html)
    }

    @Test
    fun aChatAskedInAFocusIsItsOwnGroup() {
        val html = HomeRenderer.focusItems(listOf(
            FocusItem("page:a", FocusKind.PAGE, "[Test] Journal page", source = "notes"),
            FocusItem("chat:p-c", FocusKind.NOTE, "[Test] What is due Friday", source = "ask", target = "lumo-page:p-c")), null, java.time.ZoneId.of("UTC"))
        val chats = html.substringAfter(">Chats<").substringBefore(">Notes<")
        assertTrue("[Test] What is due Friday" in chats && "lumo://page/p-c" in chats)
        assertFalse("[Test] What is due Friday" in html.substringAfter(">Notes<"))
    }
}
