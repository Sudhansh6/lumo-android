package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings → Sources: Notion's row says what is true now, with the real cause of an error. */
class NotionSourceRowTest {
    private val now = 10_000_000L
    private fun row(linked: Boolean = true, running: Boolean = false, state: NotionSyncState = NotionSyncState()) =
        SourceRegistry.notion(NotionRowInput(linked, running, state), now)

    @Test fun notLinkedOffersSetup() {
        val r = row(linked = false)
        assertEquals(SourceStatus.NOT_LINKED, r.status)
        assertEquals(SourceAction.CONNECT_NOTION, r.primary)
        assertFalse(r.connected)
        assertTrue(r.detail.contains("never go to an AI provider"))
    }

    @Test fun workOnlyGrantDoesNotOfferTwoWaySync() {
        val row = SourceRegistry.notion(NotionRowInput(false, false, NotionSyncState(), workOnly = true), now)
        assertTrue(row.connected); assertEquals("Read-only", row.statusLabel)
        assertEquals(SourceAction.NOTION_TOKEN, row.primary); assertEquals(listOf(SourceAction.UNLINK), row.secondary)
    }

    @Test fun aRejectedTokenSaysSoAndAsksForANewOne() {
        val reason = NotionException(401, "unauthorized", "API token is invalid.").reason
        val r = row(state = NotionSyncState(lastError = reason, lastSuccess = now - 60_000))
        assertEquals(SourceStatus.ERROR, r.status)
        assertEquals(reason, r.reason)
        assertEquals(SourceAction.NOTION_TOKEN, r.primary)
        assertTrue(SourceAction.UNLINK in r.secondary)
    }

    @Test fun offlineShowsTheNetworkCauseAndWaitingChanges() {
        val r = row(state = NotionSyncState(lastError = "Network: Unable to resolve host api.notion.com", pending = 3, conflicts = 1))
        assertEquals("Network: Unable to resolve host api.notion.com 3 changes wait to sync. 1 conflict kept both versions: delete the copy you don't want.", r.reason)
        assertEquals(SourceAction.NOTION_SPACES, r.primary)
    }

    @Test fun linkedCountsSelectedSpacesNotAllPreviouslyImportedPages() {
        val state = NotionSyncState(pages = listOf(NotionPageState("n1", "p-1"), NotionPageState("n2", "p-2")), lastSuccess = now - 5_000,
            workspace = "[Test] Space", spaceRoots = setOf("n1"))
        val r = row(state = state)
        assertEquals(SourceStatus.LINKED, r.status)
        assertEquals(1, r.count)
        assertEquals(SourceAction.NOTION_SPACES, r.primary)
        assertTrue(SourceAction.SYNC_NOW in r.secondary)
        assertEquals(now - 5_000, r.lastSync)
        assertTrue(r.detail.contains("[Test] Space"))
        assertEquals("", r.reason)
    }

    @Test fun aSyncThatDiedIsAnErrorNotForeverSyncing() {
        assertEquals(SourceStatus.SYNCING, row(running = true, state = NotionSyncState(lastAttempt = now - 60_000)).status)
        assertEquals(SourceStatus.ERROR, row(running = true, state = NotionSyncState(lastAttempt = now - SourceRegistry.STALE_SYNC_MS - 1)).status)
    }

    @Test fun theRowSitsWithConnectedSourcesOnceLinked() {
        val rows = SourceRegistry.rows(emptyList(), emptyList(), emptyList(), emptyMap(), now, NotionRowInput(true, false, NotionSyncState()))
        assertEquals("notion", rows.first().key)
        val unlinked = SourceRegistry.rows(emptyList(), emptyList(), emptyList(), emptyMap(), now, NotionRowInput(false, false, NotionSyncState()))
        assertTrue(unlinked.any { it.key == "notion" && !it.connected })
    }
}
