package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourcePresentationTest {
    @get:Rule val files = TemporaryFolder()
    private val first = SourcePresentationPreview.Source("web:${WebSourceIds.forUrl("https://one.example.test/")}",
        "Example News", setOf("Example News", "one.example.test"))
    private val second = SourcePresentationPreview.Source("web:${WebSourceIds.forUrl("https://two.example.test/")}",
        "Example Weather", setOf("Example Weather", "two.example.test"))
    private val policy: (String) -> ActionDisposition = { ActionDisposition.AUTO }

    @Test fun projectionIsDeterministicSubsetOfLiveActionsAndKeepsRecoveryAndUnlink() {
        val layout = SourcePresentation(listOf(SourceAction.OPEN_WEBSITE, SourceAction.FOLDERS),
            setOf(SourceAction.SYNC_NOW, SourceAction.SIGN_IN))
        val primary = SourceAction.SYNC_NOW
        val liveSecondary = listOf(SourceAction.UNLINK, SourceAction.OPEN_WEBSITE, SourceAction.SIGN_IN)
        assertEquals(SourceAction.OPEN_WEBSITE to listOf(SourceAction.UNLINK, SourceAction.SIGN_IN),
            layout.project(primary, liveSecondary, protected = setOf(SourceAction.SIGN_IN)))
        assertEquals(SourceAction.SIGN_IN to listOf(SourceAction.UNLINK),
            layout.project(SourceAction.SIGN_IN, listOf(SourceAction.UNLINK), protected = setOf(SourceAction.SIGN_IN)))
        assertEquals(SourceAction.SYNC_NOW to listOf(SourceAction.UNLINK),
            layout.project(SourceAction.SYNC_NOW, listOf(SourceAction.UNLINK)))
        assertEquals(SourceAction.LINK_QR to listOf(SourceAction.UNLINK),
            layout.copy(hide = setOf(SourceAction.LINK_QR, SourceAction.UNLINK)).project(SourceAction.LINK_QR, listOf(SourceAction.UNLINK)))
    }

    @Test fun previewUsesOneMentionedLiveSourceAndOnlyChangesItsPresentationAfterApply() = runBlocking {
        val store = UiConfigStore(files.root)
        val baseline = requireNotNull(store.update { it.copy(sourcePresentation = mapOf(second.key to SourcePresentation(hide = setOf(SourceAction.SYNC_NOW)))) })
        val author = SourcePresentationPreview("Hide Sync now on Example News and put Open website first") { listOf(first, second) }
        val args = Json.parseToJsonElement("""{"source":"Example News","prioritize":["OPEN_WEBSITE"],"hide":["SYNC_NOW"]}""") as kotlinx.serialization.json.JsonObject
        val wire = AskPreviewTurn(listOf(author))
        wire.accept(AiDelta.ToolCall("actions-fixture", author.tool.name, args))
        assertNull(wire.reply(baseline.config)?.change)
        wire.accept(AiDelta.Done("fixture-model", AiUsage(), JsonArray(emptyList())))
        val reply = requireNotNull(wire.reply(baseline.config))
        val (described, proposed) = AskInterface.preview(reply, baseline) { mapOf(first.key to first.label) }
        val edit = requireNotNull(proposed)
        assertTrue(described.card!!.rows.any { it.title == first.label && it.source.contains("Open website") })
        assertEquals(baseline, store.load())
        assertEquals(AskEditState.PROPOSED, AskInterface.commit(edit, store, locked = { true }, policy = policy).state)
        val applied = AskInterface.commit(edit, store, locked = { false }, policy = policy)
        assertEquals(AskEditState.APPLIED, applied.state)
        val durable = UiConfigStore(files.root)
        val after = durable.load().config
        assertEquals(baseline.config.copy(sourcePresentation = baseline.config.sourcePresentation +
            (first.key to SourcePresentation(listOf(SourceAction.OPEN_WEBSITE), setOf(SourceAction.SYNC_NOW)))), after)
        assertEquals(AskEditState.UNDONE, AskInterface.undo(applied, durable, locked = { false }, policy = policy).state)
        assertEquals(baseline.config, durable.load().config)
    }

    @Test fun modelCannotSelectAnotherSourceInventButtonsOrHideUnlink() {
        val author = SourcePresentationPreview("Change the buttons for Example News") { listOf(first, second) }
        fun reply(raw: String) = author.reply(Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject, UiConfig())
        assertNull(reply("""{"source":"Example Weather","hide":["SYNC_NOW"]}""").change)
        assertNull(reply("""{"source":"${first.key}","hide":["SYNC_NOW"]}""").change)
        assertNull(reply("""{"hide":["UNLINK"]}""").change)
        assertNull(reply("""{"prioritize":["BOOK_RIDE"]}""").change)
        assertNull(reply("""{"hide":["SIGN_IN"],"show":["SIGN_IN"]}""").change)
        assertNull(reply("""{"reset":true,"hide":["SYNC_NOW"]}""").change)
        assertNotNull(reply("""{"hide":["SYNC_NOW"]}""").change) // redacted source, uniquely present in raw user text
        val ambiguous = SourcePresentationPreview("Change Example") { listOf(first, second).map { it.copy(aliases = setOf("Example")) } }
        assertNull(ambiguous.reply(buildJsonObject { put("hide", Json.parseToJsonElement("""["SYNC_NOW"]""")) }, UiConfig()).change)
    }

    @Test fun restoreRemovesOneOverrideAndPreservesTheOther() {
        val initial = UiConfig(sourcePresentation = mapOf(first.key to SourcePresentation(hide = setOf(SourceAction.SYNC_NOW)),
            second.key to SourcePresentation(listOf(SourceAction.OPEN_WEBSITE))))
        val author = SourcePresentationPreview("Reset Example News buttons") { listOf(first, second) }
        val reply = author.reply(buildJsonObject { put("reset", true) }, initial)
        val patch = requireNotNull(reply.change?.get("patch") as? JsonArray)
        assertEquals(initial.copy(sourcePresentation = initial.sourcePresentation - first.key),
            UiConfigValidator.normalize(InterfacePatch.apply(initial, patch)))
    }
}
