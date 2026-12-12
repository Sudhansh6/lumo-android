package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class AuthoredReaderRepairTest {
    private val url = "https://example.test/"
    private val now = 1_800_000_000_000L
    private val old = AuthoredConnector(ConnectorFields("article", "h2", "a"), publicLinkedAt = now - 5_000)
    private val source = WebSource(WebSourceIds.forUrl(url), url, addedAt = old.publicLinkedAt,
        state = WebSourceState.FAILED, readerRevision = AuthoredConnectors.revision(old))

    @Test fun scopedReviewSurvivesSerializationAndRejectsRevocation() {
        val discovered = ReaderBrowserProof(1, AuthoredConnector(ConnectorFields("li", "h3", "a")), 4)
        val draft = requireNotNull(AuthoredReaderRepair.from(source, old, discovered, now))
        val persisted = Json.decodeFromString<WebSource>(Json.encodeToString(source.copy(publicReaderRepair = draft)))
        assertEquals(draft, persisted.publicReaderRepair)
        assertTrue(draft.current(persisted, old, now + 100))
        assertFalse(draft.current(persisted.copy(addedAt = source.addedAt + 1), old, now))
        assertFalse(draft.current(persisted.copy(url = "https://other.test/"), old, now))
        assertFalse(draft.current(persisted.copy(signInAvailable = true), old, now))
        assertFalse(draft.current(persisted.copy(state = WebSourceState.SYNCED), old, now))
        assertFalse(draft.current(persisted, old.copy(primary = ConnectorFields("ol", "h2", "a")), now))
        assertFalse(draft.current(persisted, old, now + 24 * 60 * 60_000L + 1))
    }

    @Test fun identicalOrUnverifiedMappingIsNotARepair() {
        assertNull(AuthoredReaderRepair.from(source, old, ReaderBrowserProof(1, old.copy(publicLinkedAt = 0), 3), now))
        val changed = AuthoredConnector(ConnectorFields("li", "h3", "a"))
        assertNull(AuthoredReaderRepair.from(source, old, ReaderBrowserProof(1, changed, 2), now))
        assertNull(AuthoredReaderRepair.from(source, old, ReaderBrowserProof(1, changed.copy(publicLinkedAt = 1), 3), now))
    }
}
