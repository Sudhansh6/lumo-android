package com.sudhansh6.lumo

import java.io.File
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic source events, real preview/apply, durable worker, Home projection and renderer. */
class LauncherMaintenanceDemoTest {
    @get:Rule val folder = TemporaryFolder()
    private val now = ZonedDateTime.parse("2030-03-10T09:00:00-07:00[America/Los_Angeles]")
    private val at = now.toInstant().toEpochMilli()
    private val hour = 3_600_000L
    private val skill = Skill("demo", "Notification", listOf(SkillMatch(source = "notification"), SkillMatch(source = "web")),
        SkillShow("updates", maxAge = 9 * 86400))
    private val items = listOf(
        Item("new", "notification", title = "Fresh synthetic notice", at = at - hour),
        Item("mid", "notification", title = "Eight-hour synthetic notice", at = at - 8 * hour),
        Item("old", "notification", title = "Week-old synthetic notice", at = at - 168 * hour),
        Item("old-web", "web", title = "Week-old synthetic web preview", at = at - 168 * hour)
    )
    private val allowed: (String) -> ActionDisposition = { ActionDisposition.AUTO }

    private fun render(snapshot: UiConfigSnapshot): String =
        HomeRenderer.render(now, HomeFloor.compose(items, listOf(skill), now, signalPolicy = snapshot.config.homeSignalPolicy))

    private fun proposal(snapshot: UiConfigSnapshot, hours: Int): AskEdit {
        val stream = AskPreviewTurn(listOf(HomeSignalPreview))
        stream.accept(AiDelta.ToolCall("test", HomeSignalPreview.tool.name, buildJsonObject { put("notification", hours) }))
        assertNull(stream.reply(snapshot.config)?.change)
        stream.accept(AiDelta.Done("fixture", AiUsage(), JsonArray(emptyList())))
        val (reply, edit) = AskInterface.preview(requireNotNull(stream.reply(snapshot.config)), snapshot)
        assertNotNull(reply.card)
        return requireNotNull(edit)
    }

    @Test fun sameLauncherUsesAgentEditAfterRestartAndSourceWake() = runBlocking {
        val store = UiConfigStore(folder.root)
        val initial = store.load()
        val initialHtml = render(initial)
        assertTrue(initialHtml.contains("Fresh synthetic notice"))
        assertTrue(initialHtml.contains("Eight-hour synthetic notice"))
        assertFalse(initialHtml.contains("Week-old synthetic"))
        val edit = proposal(initial, 6)
        assertEquals(initial, store.load())
        assertEquals(AskEditState.PROPOSED, AskInterface.commit(edit, store, locked = { true }, policy = allowed).state)
        val applied = AskInterface.commit(edit, store, locked = { false }, policy = allowed)
        assertEquals(AskEditState.APPLIED, applied.state)
        assertEquals(AskEditState.STALE, AskInterface.commit(edit, store, locked = { false }, policy = allowed).state)
        val agents = File(folder.root, "agents")
        LauncherMaintenance(agents).request(requireNotNull(LauncherWake.from("launcher.config.changed")))

        val restarted = LauncherMaintenance(agents)
        val reopened = UiConfigStore(folder.root)
        restarted.request(requireNotNull(LauncherWake.from("context.web")))
        var afterHtml = ""
        assertTrue(restarted.runNext(reopened) { snapshot, reasons ->
            assertEquals(setOf(LauncherWake.CONFIG, LauncherWake.SOURCE), reasons)
            assertEquals(applied.appliedRevision, snapshot.revision)
            afterHtml = render(snapshot)
            restarted.request(requireNotNull(LauncherWake.from("notification.feed.changed")))
        })
        assertTrue(afterHtml.contains("Fresh synthetic notice"))
        assertFalse(afterHtml.contains("Eight-hour synthetic notice"))
        assertFalse(afterHtml.contains("Week-old synthetic"))
        assertTrue(restarted.state().generation > restarted.state().completed)
        assertTrue(restarted.runNext(reopened) { snapshot, _ -> assertEquals(afterHtml, render(snapshot)) })
        assertFalse(restarted.runNext(reopened) { _, _ -> fail("Duplicate work") })
        assertEquals(applied.appliedRevision, LauncherMaintenance(agents).state().verifiedRevision)
        assertFalse(File(agents, "launcher-maintenance.json").readText().contains("synthetic"))
        assertEquals(4, items.size) // Home never mutates source items.
        val undone = AskInterface.undo(applied, reopened, locked = { false }, policy = allowed)
        assertEquals(AskEditState.UNDONE, undone.state)
        assertTrue(render(reopened.load()).contains("Eight-hour synthetic notice"))

        val demo = File("build/launcher-maintenance-demo").apply { mkdirs() }
        File(demo, "01-default.html").writeText(initialHtml)
        File(demo, "02-agent-policy-after-restart.html").writeText(afterHtml)
    }

    @Test fun failedRepairStaysPendingAndARepeatedWakeCoalesces() = runBlocking {
        val store = UiConfigStore(folder.root)
        val ledger = LauncherMaintenance(folder.root)
        ledger.request(LauncherWake.SOURCE)
        val before = ledger.state()
        repeat(30) { ledger.request(LauncherWake.SOURCE) }
        assertEquals(before, ledger.state())
        try {
            ledger.runNext(store) { _, _ -> throw java.io.IOException("synthetic interrupted run") }
            fail("Expected worker failure")
        } catch (_: java.io.IOException) {
            assertEquals(before, LauncherMaintenance(folder.root).state())
        }
        assertTrue(ledger.runNext(store) { snap, _ -> assertEquals(0L, snap.revision) })
        assertEquals(ledger.state().generation, ledger.state().completed)
    }

    @Test fun cachedHomeFrameIsNotReplayedAtOrAfterItsExpiry() {
        val cached = GenUiPage.HomePage("fixture", at, emptyMap(), "synthetic-scope")
        assertSame(cached, cached.beforeBoundary(at - 1))
        assertNull(cached.beforeBoundary(at))
        assertNull(cached.beforeBoundary(at + 1))
        assertNotNull(cached.copy(next = null).beforeBoundary(at + 1))
    }

    @Test fun sameLocalDayExpiresAcrossDstWithoutRefreshingTheAnswer() {
        val late = ZonedDateTime.parse("2030-03-10T23:55:00-07:00[America/Los_Angeles]")
        val lateAt = late.toInstant().toEpochMilli()
        val item = items.first().copy(at = lateAt, title = "Arriving today fixture")
        val q = Question(type = "choice", instructions = "Choose stage",
            criteria = buildJsonObject { put("today", "Today"); put("later", "Later") })
        val authored = skill.copy(show = skill.show.copy(sameLocalDay = true), ask = mapOf("stage" to q),
            window = SkillWhen(answers = mapOf("stage" to Threshold(eq = "today"))))
        val decisions = mapOf(item.id to Decision(SkillEngine.revision(item),
            mapOf(SkillEngine.questionKey(q) to Answer(choice = "today", confidence = 1.0))))
        val night = HomeFloor.compose(listOf(item), listOf(authored), late, decisions = decisions)
        assertEquals(1, night.skills.size)
        val midnight = late.plusMinutes(5)
        assertEquals(midnight.toInstant().toEpochMilli(), night.nextRideChange)
        assertTrue(HomeFloor.compose(listOf(item), listOf(authored), midnight, decisions = decisions).skills.isEmpty())
    }

    @Test fun onlyRelevantFutureEvidenceOutlivesTheNotificationDefaultAndZeroCanOptOut() = runBlocking {
        val old = items[2]
        val soon = at + hour
        val policy = UiConfig().homeSignalPolicy
        assertFalse(policy.visible(old.copy(start = soon), at))
        assertTrue(policy.visible(old.copy(start = soon, facts = setOf("trip")), at))
        assertFalse(policy.visible(old.copy(start = soon, facts = setOf("trip")), soon))
        val store = UiConfigStore(folder.root)
        val zero = proposal(store.load(), 0)
        assertEquals(AskEditState.APPLIED, AskInterface.commit(zero, store, locked = { false }, policy = allowed).state)
        assertTrue(UiConfigStore(folder.root).load().config.homeSignalPolicy.visible(old, at))
    }
}
