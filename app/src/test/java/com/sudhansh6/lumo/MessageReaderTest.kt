package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MessageReaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val url = "https://web.whatsapp.com/"
    private val id = WebSourceIds.forUrl(url)
    private val source = WebSource(id, url, "Test messages", lastSyncAt = 50L, state = WebSourceState.SYNCED)
    private val row = WebContextItem(id, "c:abc", "Test chat", "Test message", 40, 1, url,
        previewDirection = PreviewDirection.INCOMING, listScope = ChatListScope.ACTIVE, sourceMessageAt = 40)
    private val reader = MessageReader("""[data-testid="incoming-surface"]""", """[data-icon="own-message"]""")
    private fun arguments(marker: String = reader.incomingMarker) = buildJsonObject {
        put("source", source.title); put("incomingMarker", marker); put("outgoingMarker", reader.outgoingMarker)
    }

    @Test fun chatToolNeedsApprovalThenReloadsAndCanUndoWithoutReinstall() = runBlocking {
        val store = UiConfigStore(folder.root)
        val before = store.load()
        val tool = MessageReaderPreview { name -> source.takeIf { name == source.title } }
        val turn = AskPreviewTurn(listOf(tool))
        turn.accept(AiDelta.ToolCall("fixture", tool.tool.name, arguments()))
        assertNull(turn.reply(before.config)?.change)
        turn.accept(AiDelta.Done("fixture-model", AiUsage(), JsonArray(emptyList())))
        val edit = requireNotNull(AskInterface.preview(turn.reply(before.config)!!, before).second)
        assertEquals(before, store.load())
        val policy: (String) -> ActionDisposition = { ActionDisposition.AUTO }
        assertEquals(AskEditState.PROPOSED, AskInterface.commit(edit, store, locked = { true }, policy = policy).state)
        val applied = AskInterface.commit(edit, store, locked = { false }, policy = policy)
        assertEquals(AskEditState.APPLIED, applied.state)
        val restarted = UiConfigStore(folder.root)
        val approved = MessageReaders.forSource(restarted.load().config, id, url)
        assertEquals(reader, approved)
        assertFalse(MessageReaders.matches(row, approved))
        val verified = row.copy(messageReaderRevision = MessageReaders.revision(approved))
        assertTrue(MessageReaders.matches(verified, approved))
        assertEquals(AskEditState.UNDONE, AskInterface.undo(applied, restarted, locked = { false }, policy = policy).state)
        assertFalse(MessageReaders.matches(verified, MessageReaders.forSource(restarted.load().config, id, url)))
    }

    @Test fun sourceAndSelectorAreNarrowAndNoPageContentIsNeeded() {
        assertEquals(reader, MessageReaders.decode(MessageReaders.encode(reader)))
        assertNull(MessageReaders.decode("""{"incomingMarker":"body *"}"""))
        val config = UiConfig(messageReaders = mapOf(id to reader))
        assertNull(MessageReaders.forSource(config, id, "https://web.whatsapp.com.evil.test/"))
        assertNull(MessageReaders.forSource(config, id, "https://web.whatsapp.com/send?phone=123"))
        assertNull(MessageReaderPreview { source.copy(lastSyncAt = 0L) }.reply(arguments(), UiConfig()).change)
        assertNull(MessageReaderPreview { source }.reply(arguments("input[value]"), UiConfig()).change)
    }

    @Test fun newReaderEvidencePersistsEvenWhenTheMessageHasNotChanged() {
        val changed = row.copy(messageReaderRevision = MessageReaders.revision(reader))
        val diff = WebDiff.apply(listOf(row), listOf(changed), 70)
        assertEquals(listOf(changed), diff.changed)
        assertEquals(row.sourceMessageAt, diff.items.single().sourceMessageAt)
    }
}
