package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LauncherProjectTest {
    @get:Rule val directory = TemporaryFolder()
    private val bundle = """{"files":{
        "shell.json":{"swipeRight":"notifications"},
        "pages/home.json":{"layout":"vertical_feed","query":"brief"},
        "queries.json":{"home":{"sources":["notifications","calendar","notes"]},"brief":{"sources":["calendar","notifications"],"limit":4}}
    }}"""

    @Test fun legacyFilesStillRoundTripWithoutCreatingASecondHomeRenderer() = runBlocking {
        val store = UiConfigStore(directory.root)
        val initial = store.load()
        val reply = LauncherProject.reply(bundle, initial.config)!!
        val (visible, edit) = AskInterface.preview(reply, initial)
        assertEquals(initial, store.state.value)
        assertEquals(setOf("Layout", "Feed", "Swipe right"), visible.card!!.rows.map { it.title }.toSet())
        val tools = InterfaceTools(store) { ActionDisposition.AUTO }
        tools.execute(InterfaceTools.GET, kotlinx.serialization.json.JsonObject(emptyMap()))
        assertNotNull(tools.execute(InterfaceTools.CHANGE, reply.change!!).change)
        val reloaded = UiConfigStore(directory.root).load()
        assertEquals(UiDestination.NOTIFICATIONS, reloaded.config.gestures.swipeRight)
        assertEquals(LauncherPageLayout.VERTICAL_FEED, reloaded.config.homePage.layout)
        assertEquals(listOf(LauncherFeedSource.CALENDAR, LauncherFeedSource.NOTIFICATIONS), reloaded.config.launcherQueries[reloaded.config.homePage.query]?.sources)
        assertEquals(reloaded.config, LauncherProject.apply(UiConfig(), LauncherProject.export(reloaded.config)))
        val original = AskInterface.undo(edit!!.copy(state = AskEditState.APPLIED, appliedRevision = reloaded.revision), store, { false }) { ActionDisposition.AUTO }
        assertEquals(AskEditState.UNDONE, original.state)
        assertEquals(initial.config, UiConfigStore(directory.root).load().config)
    }

    @Test fun invalidBundleCannotPartiallyApplyOrIntroduceNewPermissionsOrCode() = runBlocking {
        val store = UiConfigStore(directory.root)
        val initial = store.load()
        val malformed = listOf(
            bundle.replace("notifications\"}", "camera\"}"), bundle.replace("vertical_feed", "html"),
            bundle.replace("\"query\":\"brief\"", "\"query\":\"missing\""),
            bundle.replace("\"limit\":4", "\"limit\":\"4\""), bundle.replace("\"limit\":4", "\"limit\":13"),
            bundle.replace("calendar\",\"notifications", "calendar\",\"calendar"), bundle.replace("calendar\",\"notifications", "calendar\",\"email"),
            bundle.replace("shell.json", "../shell.json"), bundle.replace("swipeRight", "sideKeySingle"),
            bundle.replace("\"layout\":", "\"script\":"), "x".repeat(LauncherProject.MAX_BYTES + 1))
        malformed.forEach { raw -> assertTrue(runCatching { store.update(initial.revision) { LauncherProject.apply(it, raw) } }.isFailure) }
        assertEquals(initial, store.state.value)
        assertFalse(File(directory.root, "ui-config.json").exists())
    }

    @Test fun modelCanEditOneQueryWithoutDiscardingUnmentionedQueries() {
        val base = LauncherProject.apply(UiConfig(), bundle)
        val next = """{"files":{"queries.json":{"brief":{"sources":["notes"],"limit":2}}}}"""
        assertNull(LauncherProject.reply(next, base)) // importing an incomplete whole file isn't valid
        val model = LauncherProject.reply(next, base, mergeQueries = true)!!
        val config = UiConfigValidator.normalize(InterfacePatch.apply(base, model.change!!.getValue("patch") as kotlinx.serialization.json.JsonArray))
        assertEquals(base.launcherQueries.getValue("home"), config.launcherQueries.getValue("home"))
        assertEquals(listOf(LauncherFeedSource.NOTES), config.launcherQueries.getValue("brief").sources)
        assertEquals(base.homePage, config.homePage)
    }

    @Test fun upgradePreservesPreviouslyEffectiveSwipesAndHistory() = runBlocking {
        File(directory.root, "ui-config.json").writeText("""{"schemaVersion":4,"revision":9,"current":{"gestures":{"swipeRight":"notifications","swipeLeft":"none","sideKeyDouble":"camera"}},"history":[{"gestures":{"swipeRight":"none"}}]}""")
        val store = UiConfigStore(directory.root)
        val config = store.load().config
        assertEquals(UiDestination.ASK, config.gestures.swipeRight)
        assertEquals(UiDestination.SEARCH, config.gestures.swipeLeft)
        assertEquals(UiDestination.CAMERA, config.gestures.sideKeyDouble)
        assertEquals(UiConfig(), store.undo(9)?.config)
    }


}
