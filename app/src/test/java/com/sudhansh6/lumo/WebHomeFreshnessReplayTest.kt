package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Actual visible-snapshot → item file → Home → list-open contract. No signed-in session or model. */
class WebHomeFreshnessReplayTest {
    @get:Rule val folder = TemporaryFolder()
    private val url = "https://web.whatsapp.com/"
    private val now = Instant.parse("2030-06-05T12:00:00Z").toEpochMilli()
    private val zone = ZoneOffset.UTC
    private val source = WebSource(WebSourceIds.forUrl(url), url, lastSyncAt = now, state = WebSourceState.SYNCED)
    private val profile = WebSiteProfile("web.whatsapp.com", name = "Test messenger", kind = "messages",
        watchRenderedList = true, extract = WebExtractHints(mode = "list", listLabel = "Chat list"))
    private val codec = WebCodec({ it }, { it })

    private fun files() = WebItemFiles(folder.root, codec)
    private fun snapshot(vararg rows: String) = """{"ready":true,"url":"$url","listLabel":"Chat list","whatsAppListScope":"active","rows":[${rows.joinToString(",")}]}"""
    private fun row(title: String, revision: String, time: String, badge: Int = 1, direction: String = "incoming-badge-v2") =
        """{"title":"$title","preview":"$revision","time":"$time","badge":$badge,"whatsAppDirection":"$direction","whatsAppListScope":"active"}"""

    private fun persist(payload: String, observed: Long = now) {
        val parsed = requireNotNull(WebWatchSnapshot.parse(profile, url, payload))
        val items = WebLists.items(source.id, parsed.rows, source.url, observed, zone, monthFirst = true)
        val file = files()
        val diff = WebDiff.apply(file.read(source.id), items, observed, keepMissing = true, clearMissingUnread = false)
        file.write(source.id, WebContextWriter.normalize(diff.items))
    }

    private fun feed(at: Long = now) = WebMessages.feed(files().read(source.id), profile, at, emptyMap(), "fixture")
    private fun home(at: Long = now, feed: List<LumoNotificationItem> = feed(at),
                     skills: List<Skill> = skillFixtures()): LocalHome =
        HomeFloor.compose(feed.map { HomeNoticeEvidence.item(it, canClassify = false) },
            skills, Instant.ofEpochMilli(at).atZone(zone))
    private fun canOpen(painted: LumoNotificationItem) = WebMessages.openList(source, painted.key, painted) { feed() }

    @Test fun newestUnreadRendersAndOldActionsCannotOpenAnExactReplacementReadOrOutgoingRevision() {
        val olderUnread = row("Older chat", "Check the old draft?", "2030-06-05T11:10:00Z")
        val newest = row("Newest chat", "Check the new draft?", "2030-06-05T11:50:00Z")
        val oldUneligible = row("Expired chat", "Check the expired draft?", "2030-06-04T10:00:00Z")
        val unknownAge = row("Unknown age", "Check the undated draft?", "")
        persist(snapshot(olderUnread, newest, oldUneligible, unknownAge))
        val exact = feed().first()
        assertEquals("Newest chat", exact.title)
        assertEquals(exact.key, home().skills.first().item.id)
        assertEquals(url, canOpen(exact)?.url) // Canonical list handoff, not a chat URL.

        // A new revision at the very same source time must not obey the old painted action.
        val replacement = row("Newest chat", "Replacement draft?", "2030-06-05T11:50:00Z")
        persist(snapshot(olderUnread, replacement))
        assertNull(canOpen(exact))
        assertEquals("Replacement draft?", feed().first().text)
        assertEquals(url, canOpen(feed().first())?.url)
        val reviewed = feed().first()

        val read = row("Newest chat", "Replacement draft?", "2030-06-05T11:50:00Z", badge = 0)
        repeat(2) { persist(snapshot(olderUnread, read)); assertNull(canOpen(reviewed)) }
        assertTrue(home().skills.none { it.item.id == reviewed.key })
        assertEquals("Replacement draft?", files().read(source.id).single { it.from == "Newest chat" }.preview)

        val outgoing = row("Newest chat", "You: Reviewed the draft", "2030-06-05T11:55:00Z", badge = 8, direction = "outgoing")
        repeat(2) { persist(snapshot(olderUnread, outgoing)); assertNull(canOpen(reviewed)) }
        assertTrue(home().skills.none { it.item.id == reviewed.key })
        val retained = files().read(source.id).single { it.from == "Newest chat" }
        assertEquals("You: Reviewed the draft", WebSourceIndex.hit(retained).body)
    }

    @Test fun homeSchedulesTheActualSourceDeadlineEvenForAnOfflineRuleAndNeverRestoresExpiredMessages() {
        persist(snapshot(row("One chat", "Check the release?", "2030-06-05T11:55:00Z")))
        val cachedFeed = feed()
        val selected = cachedFeed.single()
        val expires = selected.postTime + 24 * 60 * 60 * 1000L
        // Source expiry must not depend on an unrelated semantic skill contributing a wake.
        val offlineRules = skillFixtures().filter { it.id == "reply" }
        val initially = home(feed = cachedFeed, skills = offlineRules)
        assertEquals(listOf(selected.key), initially.skills.map { it.item.id })
        assertEquals(expires, initially.nextRideChange)
        val frame = GenUiPage.HomePage("test-rendered-live", expires, emptyMap(), "test-scope", initially.skills, "test-cached")
        assertNull(frame.diskFrame())
        assertTrue(home(expires, cachedFeed, offlineRules).skills.isEmpty()) // A captured stale projection can't extend source time.
        assertTrue(feed(expires).isEmpty()) // Same source file reopened.
        assertTrue(home(expires + 1).skills.isEmpty())
    }
}
