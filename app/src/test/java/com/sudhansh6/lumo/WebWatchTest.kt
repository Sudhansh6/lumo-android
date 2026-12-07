package com.sudhansh6.lumo

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebWatchTest {
    private val url = "https://chat.example.test/inbox"
    private val profile = WebSiteProfile("chat.example.test", watchRenderedList = true,
        extract = WebExtractHints(mode = "list", listLabel = "Chat list"))
    private val snapshot = """{"ready":true,"url":"$url","listLabel":"Chat list",
        "rows":[{"title":"[Test] Asha","preview":"[Test] Call me when you arrive","badge":1}]}"""

    @Test fun acceptsOnlyOptedInReadyListOnTheSavedPage() {
        assertNotNull(WebWatchSnapshot.parse(profile, url, snapshot))
        assertNotNull(WebWatchSnapshot.parse(profile, url, snapshot.replace(url, "$url#top")))
        assertNull(WebWatchSnapshot.parse(profile.copy(watchRenderedList = false), url, snapshot))
        assertNull(WebWatchSnapshot.parse(profile, url, snapshot.replace(url, "https://signin.example.test/inbox")))
        assertNull(WebWatchSnapshot.parse(profile, url, snapshot.replace(url, "$url?next=account")))
        assertNull(WebWatchSnapshot.parse(profile, url, snapshot.replace(url, "$url/private")))
        assertNull(WebWatchSnapshot.parse(profile, url, snapshot.replace("Chat list", "Navigation")))
        assertNull(WebWatchSnapshot.parse(profile, url, snapshot.replace("\"ready\":true", "\"ready\":true,\"loggedOut\":true")))
        assertNull(WebWatchSnapshot.parse(profile, url, snapshot + " ".repeat(WebWatchSnapshot.MAX_PAYLOAD)))
    }

    @Test fun repeatedSnapshotsDoNotDuplicateAnInboxRowOrMarkOffscreenRowsRead() {
        val id = WebSourceIds.forUrl(url)
        val page = WebWatchSnapshot.parse(profile, url, snapshot)!!
        val now = 1_763_500_000_000L
        val fresh = WebLists.items(id, page.rows, url, now, ZoneOffset.UTC, false)
        val hidden = fresh.single().copy(thread = "[Test] old thread", from = "[Test] Ben", unread = 2, ts = now - 1000)
        val first = WebDiff.apply(listOf(hidden), fresh, now, keepMissing = true, clearMissingUnread = false)
        assertEquals(1, first.added.size)
        assertEquals(2, first.items.single { it.thread == hidden.thread }.unread)
        val duplicate = WebDiff.apply(first.items, fresh, now + 2500, keepMissing = true, clearMissingUnread = false)
        assertEquals(first.items, duplicate.items)
        assertTrue(duplicate.added.isEmpty() && duplicate.changed.isEmpty() && duplicate.removed.isEmpty())
        val next = WebDiff.apply(duplicate.items, fresh.map { it.copy(preview = "[Test] I arrived", unread = 2) }, now + 5000,
            keepMissing = true, clearMissingUnread = false)
        assertEquals(1, next.changed.size)
        assertEquals("[Test] I arrived", next.changed.single().preview)
    }
}
