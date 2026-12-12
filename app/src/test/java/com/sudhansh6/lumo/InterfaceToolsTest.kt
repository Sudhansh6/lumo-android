package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InterfaceToolsTest {
    @get:Rule val directory = TemporaryFolder()
    private val empty = JsonObject(emptyMap())
    private fun store() = UiConfigStore(directory.root)
    private fun allowed(store: UiConfigStore) = InterfaceTools(store) { kind ->
        assertEquals(InterfaceTools.ACTION_KIND, kind)
        ActionDisposition.AUTO
    }

    private suspend fun InterfaceTools.read() = execute(InterfaceTools.GET, empty)
    private suspend fun InterfaceTools.edit(vararg operations: String) = execute(InterfaceTools.CHANGE, buildJsonObject {
        put("summary", "Updated your interface.")
        put("patch", JsonArray(operations.map(Json::parseToJsonElement)))
    })

    @Test
    fun browserDerivedPreviewCannotBeAppliedByAGenericToolAndUndoRestoresPriorConfig() = runBlocking {
        val store = store()
        val initial = store.load()
        val url = "https://www.iana.org/domains"
        val source = WebSource(WebSourceIds.forUrl(url), url, addedAt = 1)
        val reader = AuthoredConnector(ConnectorFields("main article", "h2", "a"), publicLinkedAt = source.addedAt)
        val (_, edit) = AskInterface.preview(
            AuthoredConnectorPreview.reviewedChange(initial.config, source, reader, "Verified three synthetic rows."),
            initial
        )
        val preview = requireNotNull(edit)
        val denied = AskInterface.commit(preview, store, { false }, { ActionDisposition.AUTO })
        assertEquals(AskEditState.FAILED, denied.state)
        assertEquals(initial, store.load())
        val applied = AskInterface.commit(preview, store, { false }, { ActionDisposition.AUTO },
            readerGuard = { before, after -> before == initial.config && after.authoredConnectors[source.id] == reader })
        assertEquals(AskEditState.APPLIED, applied.state)
        assertEquals(reader, UiConfigStore(directory.root).load().config.authoredConnectors[source.id])
        val undone = AskInterface.undo(applied, store, { false }, { ActionDisposition.AUTO })
        assertEquals(AskEditState.UNDONE, undone.state)
        assertEquals(initial.config, store.load().config)
    }

    @Test
    fun exposesBothDeclaredToolsAndReadsOnlyTheCurrentConfig() = runBlocking {
        val declarations = InterfaceTools.declarations.map { it.jsonObject.string("name") }
        assertEquals(listOf(InterfaceTools.GET, InterfaceTools.CHANGE), declarations)
        val result = InterfaceTools(store()).read()
        assertEquals(setOf("revision", "config"), result.payload.keys)
        assertEquals("0", result.payload.getValue("revision").toString())
        assertEquals(8, result.payload.getValue("config").jsonObject.getValue("controlCenter").jsonArray.size)
        assertNull(result.change)
    }

    @Test
    fun appliesAnAtomicPatchAndReturnsTheRevisionForUndo() = runBlocking {
        val store = store()
        val tools = allowed(store)
        val initial = store.load()
        tools.read()
        val result = tools.edit(
            """{"op":"test","path":"/controlCenter/3/id","value":"flashlight"}""",
            """{"op":"move","from":"/controlCenter/3","path":"/controlCenter/0"}""",
            """{"op":"add","path":"/notificationRules/com.example.mail","value":"quiet"}""",
            """{"op":"add","path":"/controlCenter/-","value":{"id":"timer","kind":"timer","seconds":100000}}""",
            """{"op":"replace","path":"/homeSections/3/visible","value":false}""",
            """{"op":"replace","path":"/gestures/sideKeyDouble","value":"camera"}"""
        )
        assertEquals(InterfaceTools.Change("Updated your interface.", 1), result.change)
        assertEquals(1L, store.state.value.revision)
        val config = store.state.value.config
        assertEquals("flashlight", config.controlCenter.first().id)
        assertEquals(86_400, config.controlCenter.last().seconds)
        assertEquals(UiNotificationMode.QUIET, config.notificationRules.getValue("com.example.mail"))
        assertEquals(false, config.homeSections[3].visible)
        assertEquals(UiDestination.CAMERA, config.gestures.sideKeyDouble)
        assertEquals(InterfacePatch.encode(config), result.payload["config"])
        assertEquals(initial.config, store.undo(result.change!!.revision)?.config)
        assertNull(store.undo())
    }

    @Test
    fun unknownPathsAndInvalidValuesRejectTheWholePatch() = runBlocking {
        val store = store()
        val tools = allowed(store)
        tools.read()
        val invalid = listOf(
            """{"op":"add","path":"/system/androidSettings","value":true}""",
            """{"op":"add","path":"/controlCenter/0/rawIntent","value":"intent:#Intent"}""",
            """{"op":"add","path":"/pinnedShortcuts/0/seconds","value":5}""",
            """{"op":"remove","path":"/controls~2"}""",
            """{"op":"remove","path":"/controlCenter"}""",
            """{"op":"remove","path":"/controlCenter/-"}""",
            """{"op":"remove","path":"/controlCenter/00"}""",
            """{"op":"remove","path":"/controlCenter/99"}""",
            """{"op":"move","from":"/history/0","path":"/controlCenter/-"}""",
            """{"op":"replace","path":"/accent","value":"blue"}""",
            """{"op":"replace","path":"/focusAutoCollect","value":"false"}""",
            """{"op":"replace","path":"/focusAutoCollect","value":null}""",
            """{"op":"replace","path":"/notificationDetailMode","value":"android"}""",
            """{"op":"add","path":"/notificationDetailMode/action","value":"open"}""",
            """{"op":"replace","path":"/notificationDetailMode","value":{"script":"open()"}}""",
            """{"op":"replace","path":"/homeSections/3/visible","value":"false"}""",
            """{"op":"add","path":"/controlCenter/-","value":{"id":"timer","kind":"timer","seconds":"30"}}""",
            """{"op":"add","path":"/controlCenter/-","value":{"id":"timer","kind":"timer","unknown":true}}""",
            """{"op":"add","path":"/controlCenter/-","value":{"id":"link","kind":"web_shortcut","url":"javascript:alert(1)"}}""",
            """{"op":"test","path":"/controlCenter/0/id","value":"flashlight"}"""
        )
        invalid.forEach { op ->
            val result = tools.edit("""{"op":"remove","path":"/controlCenter/1"}""", op)
            assertNotNull(op, result.payload["error"])
            assertNull(result.change)
        }
        assertNull(store.undo())
        assertEquals(UiConfigSnapshot(0, UiConfig()), store.state.value)
    }

    @Test
    fun policyAndReadingCurrentRevisionAreRequiredBeforeAWrite() = runBlocking {
        val store = store()
        val denied = InterfaceTools(store) { ActionDisposition.APPROVE }
        val op = """{"op":"replace","path":"/gestures/sideKeyDouble","value":"camera"}"""
        denied.read()
        assertNotNull(denied.edit(op).payload["error"])
        val tools = allowed(store)
        assertNotNull(tools.edit(op).payload["error"])
        tools.read()
        store.update { it.copy(controlCenter = emptyList()) }
        assertTrue(tools.edit(op).payload.string("error").contains("changed"))
        tools.read()
        assertNotNull(tools.edit(op).change)
        assertNotNull(tools.edit(op).payload["error"])
        assertEquals(2L, store.state.value.revision)
    }

    @Test
    fun rejectsOversizedPatchesAndReportsNoOpWithoutUndo() = runBlocking {
        val store = store()
        val tools = allowed(store)
        tools.read()
        val op = """{"op":"test","path":"/accent","value":"jade"}"""
        assertNotNull(tools.edit(*Array(33) { op }).payload["error"])
        assertNotNull(tools.edit("""{"op":"test","path":"/accent","value":"${"a".repeat(33_000)}"}""").payload["error"])
        val result = tools.edit(op)
        assertEquals("false", result.payload.getValue("changed").toString())
        assertNull(result.change)
        assertNull(store.undo())
    }
}
