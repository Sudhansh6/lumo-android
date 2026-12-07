package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ControlEditsTest {
    @get:Rule val folder = TemporaryFolder()
    private val apps = { listOf(ControlEdits.App("[Test] app", "com.example.test")) }
    private fun args(raw: String) = Json.parseToJsonElement(raw) as JsonObject
    private fun proposal(raw: String, config: UiConfig = UiConfig()) =
        AskInterface.preview(ControlEdits(apps).reply(args(raw), config), UiConfigSnapshot(4, config))
    private fun next(raw: String, config: UiConfig = UiConfig()): UiConfig =
        UiConfigValidator.normalize(InterfacePatch.apply(config, requireNotNull(proposal(raw, config).second).patch))

    @Test fun systemShortcutsAreReviewableAndInertUntilSavedThenUndoable() = runBlocking {
        val store = UiConfigStore(folder.root)
        val before = store.load()
        for (kind in listOf("hotspot", "mobile_data", "airplane")) {
            val (shown, edit) = proposal("""{"op":"add","kind":"$kind"}""")
            assertNotNull(edit)
            assertTrue(shown.card!!.rows.single().source.contains("Android"))
            assertEquals(before.config, store.load().config)
            val saved = store.update { InterfacePatch.apply(it, edit!!.patch) }!!
            assertEquals(1, saved.config.controlCenter.count { it.kind.name.lowercase() == kind })
            assertEquals(saved.config, UiConfigStore(folder.root).load().config)
            assertEquals(before.config, store.undo(saved.revision)!!.config)
        }
    }

    @Test fun movesAddsAndRemovesUsingStructuredValuesOnly() {
        val withTimer = next("""{"op":"add","kind":"timer","seconds":600,"position":"first"}""")
        assertEquals(600, utilityTiles(withTimer.controlCenter).first().seconds)
        val moved = next("""{"op":"move","kind":"rotation_lock","position":"before","anchor":"flashlight"}""", withTimer)
        assertEquals(listOf(UiTileKind.TIMER, UiTileKind.ROTATION_LOCK, UiTileKind.FLASHLIGHT), utilityTiles(moved.controlCenter).map { it.kind })
        val removed = next("""{"op":"remove","kind":"timer"}""", moved)
        assertTrue(utilityTiles(removed.controlCenter).none { it.kind == UiTileKind.TIMER })
        assertEquals("com.example.test", next("""{"op":"add","kind":"app_shortcut","app":"[Test] app"}""").controlCenter.last().packageName)
    }

    @Test fun editorAddsWithoutDuplicatesRemovesAndReordersAroundFixedEntries() {
        val app = UiTile("app", UiTileKind.APP_SHORTCUT, packageName = "com.example.test")
        val tiles = listOf(UiTile("torch", UiTileKind.FLASHLIGHT), UiTile("light", UiTileKind.BRIGHTNESS), UiTile("rotate", UiTileKind.ROTATION_LOCK), app)
        // Reorder moves among shortcuts only; the fixed Light field keeps its place.
        assertEquals(listOf("rotate", "light", "torch", "app"), tiles.moveShortcut("rotate", 0).map { it.id })
        assertEquals(listOf("rotate", "light", "app", "torch"), tiles.moveShortcut("torch", 2).map { it.id })
        // Add never duplicates a control, and at most one shortcut per app.
        assertEquals(tiles, tiles.addShortcut(UiTile("ignored", UiTileKind.FLASHLIGHT)))
        assertEquals(tiles, tiles.addShortcut(app.copy(id = "ignored")))
        val added = tiles.addShortcut(UiTile("ignored", UiTileKind.HOTSPOT), at = 1)
        assertEquals(listOf("torch", "hotspot-1", "rotate", "app"), utilityTiles(added).map { it.id })
        // The add section offers only what isn't there, once each; a removed control comes back to it.
        val offered = addableShortcuts(tiles).map { it.shortcutKey() }
        assertEquals(offered.distinct(), offered)
        assertFalse(UiTileKind.FLASHLIGHT.name in offered || UiTileKind.ROTATION_LOCK.name in offered)
        assertTrue(UiTileKind.FLASHLIGHT.name in addableShortcuts(tiles.filterNot { it.id == "torch" }).map { it.shortcutKey() })
        // Ask goes through the same rule: adding what's already there proposes nothing.
        assertNull(proposal("""{"op":"add","kind":"flashlight"}""").second)
    }

    @Test fun invalidAmbiguousFixedOrIncompleteProposalsNeverOfferApply() {
        listOf("""{"op":"add","kind":"wifi"}""", """{"op":"add","kind":"web_shortcut","url":"javascript:bad"}""",
            """{"op":"add","kind":"app_shortcut","app":"Missing"}""", """{"op":"move","kind":"flashlight","position":"before","anchor":"camera"}""")
            .forEach { assertNull(it, proposal(it).second) }
        val twoTimers = UiConfig(controlCenter = listOf(UiTile("a", UiTileKind.TIMER), UiTile("b", UiTileKind.TIMER)))
        assertNull(proposal("""{"op":"remove","kind":"timer"}""", twoTimers).second)
        val turn = AskPreviewTurn(listOf(LauncherProjectAuthor, ControlEdits(apps)))
        val call = AiDelta.ToolCall("test", "preview_control_edit", args("""{"op":"add","kind":"hotspot"}"""))
        turn.accept(call)
        assertNull(turn.reply(UiConfig())!!.change)
        turn.accept(AiDelta.Done("[Test] model", AiUsage(), JsonArray(emptyList())))
        assertNotNull(turn.reply(UiConfig())!!.change)
        turn.accept(call)
        assertNull(turn.reply(UiConfig())!!.change)
    }
}
