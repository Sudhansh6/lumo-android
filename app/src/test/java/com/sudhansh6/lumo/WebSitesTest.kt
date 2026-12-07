package com.sudhansh6.lumo

import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/** Site profiles (data), list reading, and people messages in the Inbox. Invented chats only. */
class WebSitesTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = LocalDateTime.of(2026, 11, 19, 18, 30).atZone(zone).toInstant().toEpochMilli()
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 11, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
    private val sites = WebSites.parse(File("src/main/assets/connectors/sites.json").readText())
    private val whatsapp = WebSites.match(sites, "https://web.whatsapp.com/")

    @Test
    fun bundledProfileForWhatsAppIsDataOnlyAndOtherSitesUseTheDefault() {
        assertEquals("WhatsApp", whatsapp.name)
        assertTrue(whatsapp.desktop && whatsapp.qr && whatsapp.listMode && whatsapp.messages && whatsapp.anyNetwork && whatsapp.openInLumo)
        assertEquals(ConnectorIds.WHATSAPP, whatsapp.replaces)
        assertTrue(whatsapp.keepAliveSeconds > 0 && whatsapp.signInHint.isNotBlank())
        assertEquals(WebSites.DEFAULT, WebSites.match(sites, "https://garden-club.test/notes"))
        assertEquals(WebSites.DEFAULT, WebSites.match(sites, "https://notwhatsapp.test/web.whatsapp.com"))
        assertFalse(WebSites.DEFAULT.listMode || WebSites.DEFAULT.messages || WebSites.DEFAULT.openInLumo)
        // Hints reach generic.js as one var (re-declarable on every poll), never as code.
        val hints = WebSites.hintsScript(whatsapp)
        assertTrue(hints, hints.startsWith("var LUMO_HINTS = {") && hints.contains("\"mode\":\"list\""))
    }

    @Test
    fun desktopUserAgentKeepsThisWebViewsChromeVersion() {
        val phone = "Mozilla/5.0 (Linux; Android 10; SM-G960F Build/QP1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/130.0.6723.58 Mobile Safari/537.36"
        val desktop = WebSites.desktopUserAgent(phone)
        assertTrue(desktop, desktop.contains("Chrome/130.0.6723.58") && desktop.contains("X11; Linux x86_64"))
        assertFalse(desktop.contains("Mobile") || desktop.contains("wv"))
    }

    @Test
    fun chatTimesParseClockYesterdayWeekdayAndDates() {
        assertEquals(at(19, 14, 5), WebLists.parseTime("14:05", now, zone, false))
        assertEquals(at(19, 14, 5), WebLists.parseTime("2:05 PM", now, zone, false))
        assertEquals(at(19, 0, 15), WebLists.parseTime("12:15 am", now, zone, false))
        // A clock time after now is yesterday's.
        assertEquals(at(18, 23, 40), WebLists.parseTime("23:40", now, zone, false))
        assertEquals(at(18, 12), WebLists.parseTime("Yesterday", now, zone, false))
        assertEquals(at(16, 12), WebLists.parseTime("Monday", now, zone, false)) // 19 Nov 2026 is a Thursday
        assertEquals(at(12, 12), WebLists.parseTime("Thursday", now, zone, false))
        assertEquals(at(3, 12), WebLists.parseTime("03/11/2026", now, zone, false))
        assertEquals(at(3, 12), WebLists.parseTime("11/03/2026", now, zone, true)) // month first (US)
        assertEquals(at(11, 12), WebLists.parseTime("11/11/26", now, zone, true))
        assertEquals(at(13, 12), WebLists.parseTime("13/11/2026", now, zone, true)) // day > 12 decides
        assertNull(WebLists.parseTime("typing…", now, zone, false))
        assertNull(WebLists.parseTime("", now, zone, false))
    }

    @Test
    fun listRowsBecomeOneItemPerChatWithItsOwnTime() {
        val rows = listOf(
            WebRow("[Test] Asha", "see you at the trailhead", "17:50", 2),
            WebRow("[Test] Climbing club", "Ravi: rope check at 6", "Yesterday", 0),
            WebRow("[Test] Asha", "duplicate row", "17:00", 1),
            WebRow("", "no title", "17:00", 0),
        )
        val items = WebLists.items("w-1", rows, "https://web.whatsapp.com/", now, zone, false)
        assertEquals(listOf("[Test] Asha", "[Test] Climbing club"), items.map { it.from })
        assertEquals(at(19, 17, 50), items[0].ts)
        assertEquals(2, items[0].unread)
        assertEquals(items[0].thread, WebLists.items("w-1", rows.take(1), "https://web.whatsapp.com/", now, zone, false)[0].thread)
        assertTrue(items[0].thread.startsWith("c:"))
    }

    @Test
    fun scriptRowsParse() {
        val page = WebPageResult.parse("""{"ready":true,"loggedOut":false,"title":"WhatsApp","url":"https://web.whatsapp.com/","textLength":900,
            "rows":[{"title":"[Test] Asha","preview":"hi","time":"17:50","badge":3},{"title":"[Test] Ravi","preview":"ok","time":"","badge":0}]}""")!!
        assertEquals(listOf(WebRow("[Test] Asha", "hi", "17:50", 3), WebRow("[Test] Ravi", "ok", "", 0)), page.rows)
    }

    @Test
    fun listDiffKeepsChatsThatScrolledOutButMarksThemRead() {
        val old = listOf(
            WebContextItem("w-1", "c:a", "[Test] Asha", "hi", at(19, 9), 1, "https://web.whatsapp.com/"),
            WebContextItem("w-1", "c:b", "[Test] Ben", "bye", at(18, 9), 0, "https://web.whatsapp.com/"),
        )
        val fresh = listOf(WebContextItem("w-1", "c:c", "[Test] Cara", "new chat", at(19, 18), 1, "https://web.whatsapp.com/"))
        val diff = WebDiff.apply(old, fresh, now, keepMissing = true)
        assertEquals(listOf("c:c", "c:a", "c:b"), diff.items.map { it.thread })
        assertEquals(0, diff.items.first { it.thread == "c:a" }.unread)
        assertEquals(listOf("c:c"), diff.added.map { it.thread })
        assertEquals(listOf("c:a"), diff.changed.map { it.thread })
        assertTrue(diff.removed.isEmpty())
        // Pages (not lists) still drop what's gone.
        assertEquals(2, WebDiff.apply(old, fresh, now).removed.size)
        // A new message with the same text but a newer time is a change.
        val again = WebDiff.apply(old, listOf(old[0].copy(ts = at(19, 10))), now)
        assertEquals(listOf("c:a"), again.changed.map { it.thread })
    }

    @Test
    fun unreadRecentChatsAreInboxPeopleMessagesAndOldOrReadOrDismissedAreNot() {
        val chats = listOf(
            WebContextItem("w-1", "c:a", "[Test] Asha", "see you at 6", at(19, 17), 2, "https://web.whatsapp.com/"),
            WebContextItem("w-1", "c:g", "[Test] Climbing club", "Ravi: rope check", at(19, 16), 1, "https://web.whatsapp.com/", previewSender = "Ravi"),
            WebContextItem("w-1", "c:r", "[Test] Read chat", "done", at(19, 15), 0, "https://web.whatsapp.com/"),
            WebContextItem("w-1", "c:o", "[Test] Old", "last week", at(12, 15), 4, "https://web.whatsapp.com/"),
        ).map { it.copy(previewDirection = PreviewDirection.INCOMING, listScope = ChatListScope.ACTIVE) }
        val feed = WebMessages.feed(chats, whatsapp, now, emptyMap(), "com.example.icon")
        assertEquals(listOf("web:w-1:c:a", "web:w-1:c:g"), feed.map { it.key })
        val asha = feed[0]
        assertEquals("WhatsApp", asha.app)
        assertEquals(Notification.CATEGORY_MESSAGE, asha.category)
        assertTrue(asha.hasPeople && asha.canOpen && !asha.canReply)
        assertEquals("[Test] Asha", asha.sender)
        assertNull(asha.conversation)
        assertTrue(asha.actions.isEmpty()) // A web preview has no executable notification action.
        val group = feed[1]
        assertEquals("Ravi", group.sender)
        assertEquals("[Test] Climbing club", group.conversation)
        assertEquals("rope check", group.text)
        assertTrue(feed.all { WebMessages.owns(it.key) })
        assertFalse(WebMessages.owns("0|com.example|1|null|10001"))
        // Dismissed: hidden until a newer message; snoozed: hidden until the time passes.
        val dismissed = WebMessages.hide(emptyMap(), "web:w-1:c:a", at(19, 17), Long.MAX_VALUE)
        assertEquals(listOf("web:w-1:c:g"), WebMessages.feed(chats, whatsapp, now, dismissed, "x").map { it.key })
        val newer = chats.map { if (it.thread == "c:a") it.copy(ts = at(19, 18)) else it }
        assertEquals(2, WebMessages.feed(newer, whatsapp, now, dismissed, "x").size)
        val snoozed = WebMessages.hide(emptyMap(), "web:w-1:c:a", at(19, 17), now + 60_000)
        assertEquals(1, WebMessages.feed(chats, whatsapp, now, snoozed, "x").size)
        assertEquals(2, WebMessages.feed(chats, whatsapp, now + 60_000, snoozed, "x").size)
        // Even a conflicting incoming assertion cannot project a self-labelled latest preview.
        assertTrue(WebMessages.feed(listOf(chats[0].copy(preview = "You: on my way")), whatsapp, now, emptyMap(), "x").isEmpty())
    }

    @Test
    fun scheduleHonoursEachProfilesIntervalNetworkAndSignIn() {
        val site = WebSource("w-1", "https://garden-club.test/", lastTriedAt = now - 30 * 60_000L, state = WebSourceState.SYNCED)
        val chats = WebSource("w-2", "https://web.whatsapp.com/", lastTriedAt = now - 20 * 60_000L, state = WebSourceState.SYNCED)
        val unlinked = chats.copy(id = "w-3", state = WebSourceState.NEEDS_SIGN_IN, lastTriedAt = 0)
        val profileOf = { s: WebSource -> WebSites.match(sites, s.url) }
        val all = listOf(site, chats, unlinked)
        assertEquals(listOf("w-2"), WebSchedule.pick(all, profileOf, WebSchedule.UNMETERED, false, now).map { it.id }) // site: 2 h
        assertEquals(listOf("w-2"), WebSchedule.pick(all, profileOf, WebSchedule.ANY, true, now).map { it.id })
        val later = now + 2 * 60 * 60_000L
        assertEquals(listOf("w-2", "w-1"), WebSchedule.pick(all, profileOf, WebSchedule.UNMETERED, false, later).map { it.id }.sortedDescending())
        assertEquals(listOf("w-2"), WebSchedule.pick(all, profileOf, WebSchedule.ANY, true, later).map { it.id })
        assertEquals(listOf("w-2"), WebSchedule.pick(all, profileOf, WebSchedule.WAKE, true, later).map { it.id })
        assertEquals(2, WebSchedule.pick(all, profileOf, WebSchedule.WAKE, false, later).size)
    }

    @Test
    fun legacyWhatsAppChatsMoveToTheWebSourceWithListThreadIds() {
        val old = listOf(
            WebContextItem(ConnectorIds.WHATSAPP, "old-thread-1", "[Test] Asha", "hi", at(18, 9), 1, ""),
            WebContextItem(ConnectorIds.WHATSAPP, "old-thread-2", "[Test] asha", "dup", at(18, 8), 0, ""),
            WebContextItem(ConnectorIds.WHATSAPP, "old-thread-3", "", "no name", at(18, 7), 0, ""),
        )
        val moved = WebLegacy.convert(old, "w-9", "https://web.whatsapp.com/")
        assertEquals(1, moved.size)
        assertEquals("w-9", moved[0].source)
        assertEquals("https://web.whatsapp.com/", moved[0].url)
        // Same thread id the list reader gives this chat, so the next sync updates rather than duplicates it.
        assertEquals(WebLists.items("w-9", listOf(WebRow("[Test] Asha", "x", "", 0)), "https://web.whatsapp.com/", now, zone, false)[0].thread, moved[0].thread)
        assertEquals("1 chat", WebSourceStatus.count(1, "chats"))
        assertEquals("23 chats", WebSourceStatus.count(23, "chats"))
    }
}
