package com.sudhansh6.lumo

import kotlinx.serialization.json.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class UiConfigStoreTest {
    @get:Rule val directory = TemporaryFolder()
    private val file get() = File(directory.root, "ui-config.json")
    private fun store() = UiConfigStore(directory.root)
    private fun timer(seconds: Int) = UiTile("timer", UiTileKind.TIMER, seconds = seconds)

    @Test
    fun commitsAllFieldsToOneDocumentAndReloadsThem() = runBlocking {
        val store = store()
        val defaults = store.load()
        val edited = defaults.config.copy(
            controlCenter = listOf(UiTile("web", UiTileKind.WEB_SHORTCUT, UiTileSize.WIDE, url = "https://example.com/docs")),
            homeSections = listOf(UiHomeSection(UiHomeSectionId.READING, visible = false)),
            notificationRules = mapOf("com.example.mail" to UiNotificationMode.DIGEST),
            gestures = UiGestures(sideKeyDouble = UiDestination.CAMERA),
            statusRow = listOf(UiStatusItem.TIME, UiStatusItem.BATTERY),
            pinnedShortcuts = listOf(UiPinnedShortcut("mail", packageName = "com.example.mail")),
            focusAutoCollect = false,
            notificationDetailMode = NotificationDetailMode.SOURCE
        )
        val updated = UiConfigSnapshot(1, edited)
        assertEquals(updated, store.update(defaults.revision) { edited })
        assertEquals(updated, store.state.value)
        assertEquals(listOf("ui-config.json"), directory.root.list()!!.toList())
        assertEquals(updated, store().load())
    }

    @Test
    fun olderSnapshotsAndUndoHistoryDefaultToAutomaticFocusAndLumoPreviews() = runBlocking {
        file.writeText("""{"schemaVersion":3,"revision":9,"current":{"controlCenter":[]},"history":[{}]}""")
        val store = store()
        val initial = store.load()
        assertEquals(9L, initial.revision)
        assertTrue(initial.config.focusAutoCollect)
        assertEquals(NotificationDetailMode.FOCUSED, initial.config.notificationDetailMode)
        assertTrue(initial.config.controlCenter.isEmpty())
        assertEquals(UiConfig(), store.undo(initial.revision)?.config)
    }

    @Test
    fun clampsCountsDimensionsAndTimerAndKeepsTime() = runBlocking {
        val store = store()
        val result = store.update { it.copy(
            controlCenter = listOf(timer(0), UiTile("wifi", UiTileKind.WIFI, UiTileSize.TALL), timer(100_000).copy(id = "long")) +
                (1..30).map { index -> UiTile("lamp-$index", UiTileKind.FLASHLIGHT) },
            notificationRules = (1..110).associate { index -> "com.example.app$index" to UiNotificationMode.QUIET },
            statusRow = listOf(UiStatusItem.WIFI, UiStatusItem.WIFI),
            pinnedShortcuts = (1..15).map { index -> UiPinnedShortcut("link-$index", url = "https://example.com") }
        ) }!!.config
        assertEquals(24, result.controlCenter.size)
        assertEquals(1, result.controlCenter[0].seconds)
        assertEquals(UiTileSize.WIDE, result.controlCenter[1].size)
        assertEquals(86_400, result.controlCenter[2].seconds)
        assertEquals(100, result.notificationRules.size)
        assertEquals(12, result.pinnedShortcuts.size)
        assertEquals(listOf(UiStatusItem.TIME, UiStatusItem.WIFI), result.statusRow)
    }

    @Test
    fun rejectsInvalidConfigWithoutChangingStateOrDisk() = runBlocking {
        val store = store()
        val saved = store.update { it.copy(controlCenter = listOf(timer(5))) }
        val contents = file.readText()
        val invalidTiles = listOf(
            listOf(timer(1), timer(2)),
            listOf(UiTile("wifi", UiTileKind.WIFI, packageName = "com.example.app")),
            listOf(UiTile("shortcut", UiTileKind.APP_SHORTCUT)),
            listOf(UiTile("shortcut", UiTileKind.APP_SHORTCUT, packageName = "content://not-a-package")),
            listOf(UiTile("action", UiTileKind.LUMO_ACTION, actionId = UiDestination.NONE)),
            listOf(UiTile("link", UiTileKind.WEB_SHORTCUT, url = "javascript:alert(1)")),
            listOf(UiTile("link", UiTileKind.WEB_SHORTCUT, url = "https://example.com/?private=token"))
        )
        invalidTiles.forEach { tiles ->
            val error = runCatching { store.update { it.copy(controlCenter = tiles) } }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertTrue(error!!.message.orEmpty().startsWith("/controlCenter"))
        }
        assertEquals(saved, store.state.value)
        assertEquals(contents, file.readText())
    }

    @Test
    fun keepsExactlyTwentyUndoStepsAcrossReopen() = runBlocking {
        val store = store()
        (1..25).forEach { seconds -> store.update { it.copy(controlCenter = listOf(timer(seconds))) } }
        val reloaded = store()
        (24 downTo 5).forEach { seconds ->
            assertEquals(seconds, reloaded.undo()!!.config.controlCenter.single().seconds)
        }
        assertNull(reloaded.undo())
        assertEquals(UiConfigSnapshot(45, UiConfig(controlCenter = listOf(timer(5)))), store().load())
    }

    @Test
    fun rejectsStaleChangesAndUndoAndDoesNotRecordNoOps() = runBlocking {
        val store = store()
        val start = store.load()
        val changed = store.update { it.copy(controlCenter = emptyList()) }!!
        assertNull(store.update { it })
        var transformed = false
        val result = runCatching { store.update(start.revision) { transformed = true; it } }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertTrue(!transformed)
        assertNull(store.undo(start.revision))
        assertEquals(start.config, store.undo(changed.revision)!!.config)
        assertNull(store.undo())
    }

    @Test
    fun serializesConcurrentUpdatesWithoutLosingChanges() = runBlocking {
        val store = store()
        (1..12).map { index ->
            async {
                store.update { it.copy(notificationRules = it.notificationRules + ("app$index" to UiNotificationMode.QUIET)) }
            }
        }.awaitAll()
        assertEquals(12, store.state.value.revision)
        assertEquals(12, store().load().config.notificationRules.size)
    }

    @Test
    fun fallsBackToDefaultsOnParseFailureAndUnsupportedSchema() = runBlocking {
        file.writeText("{")
        assertEquals(UiConfigSnapshot(0, UiConfig()), store().load())
        store().update { it.copy(controlCenter = emptyList()) }
        file.writeText(file.readText().replace("\"schemaVersion\":${UiConfigStore.SCHEMA_VERSION}", "\"schemaVersion\":99"))
        assertEquals(UiConfigSnapshot(0, UiConfig()), store().load())
    }

    @Test
    fun failedAtomicReplacementDoesNotPublishAndCleansUpTempFile() = runBlocking {
        val store = store()
        val initial = store.load()
        assertTrue(file.mkdir())
        val error = runCatching { store.update { it.copy(controlCenter = emptyList()) } }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(initial, store.state.value)
        assertEquals(listOf("ui-config.json"), directory.root.list()!!.toList())
    }
    @Test fun recordedTripRequestPreviewsThenAppliesTogglesAndUndoesOneSkill() = runBlocking {
        val store = store()
        val before = store.load()
        val skill = skillFixtures().first { it.id == "trip-prep" }.copy(id = "test-trip-downloads", label = "[Test] Download music and YouTube for the trip")
        val recorded = SkillEngine.json.encodeToString(SkillAgentOutput.serializer(),
            SkillAgentOutput(skills = listOf(SkillEdit("upsert", skill.id, skill))))
        val turn = AskPreviewTurn(listOf(LauncherProjectAuthor))
        turn.accept(AiDelta.ToolCall("test-call", LauncherProjectAuthor.tool.name, buildJsonObject { put("skills", recorded) }))
        assertNull(turn.reply(before.config)?.change) // Incomplete stream is inert.
        turn.accept(AiDelta.Done("[Test] recorded", AiUsage(), JsonArray(emptyList())))
        val preview = checkNotNull(turn.reply(before.config)?.change)
        assertEquals(before, store.state.value)
        val patch = preview.getValue("patch").jsonArray
        val applied = checkNotNull(store.update(before.revision) { InterfacePatch.apply(it, patch) })
        assertEquals(skill, applied.config.skills.single().copy(origin = ""))
        assertTrue(applied.config.skills.single().origin.startsWith("Made by Agent · "))
        store.update { it.copy(skills = it.skills.map { row -> row.copy(enabled = false) }) }
        assertTrue(!store().load().config.skills.single().enabled)
        assertTrue(store.undo()!!.config.skills.single().enabled)
        assertEquals(before.config, store.undo()!!.config)
    }

    @Test fun legacyDiningMigratesToAQuestionNotAMeaningRegex() = runBlocking {
        file.writeText("""{"schemaVersion":6,"revision":1,"current":{"launcherRules":[{"id":"test-dining","label":"[Test] Dining","trigger":"dining","cue":"open_source","match":""}]},"history":[{}]}""")
        val initial = store().load()
        val skill = initial.config.skills.single()
        assertNull(skill.match.single().title)
        assertTrue(skill.ask.isNotEmpty())
        assertEquals(.8, skill.window!!.answers.getValue("dining").gte!!, .001)
        assertEquals(initial, store().load())
    }

}
