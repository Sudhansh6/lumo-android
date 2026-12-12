package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class HomeSignalPolicyTest {
    @get:Rule val folder = TemporaryFolder()
    private val now = 1_800_000_000_000L
    private val notice = Item("one", "notification", title = "Reminder", at = now - 3_599_999L)

    @Test fun homeExpiresOriginalEvidenceAtTheBoundaryWithoutDeletingIt() {
        val policy = HomeSignalPolicy(mapOf("notification" to 1))
        val view = listOf(notice)
        val skill = Skill("cue", "Cue", listOf(SkillMatch(source = "notification")), SkillShow("updates"))
        fun home(at: Long) = HomeFloor.compose(view, listOf(skill), Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC), signalPolicy = policy)
        assertEquals(1, home(now).skills.size)
        assertEquals(now + 1, home(now).nextRideChange)
        assertTrue(home(now + 1).skills.isEmpty())
        assertEquals(notice, view.single())
        assertTrue(policy.visible(notice.copy(start = now + 10, facts = setOf("reminder")), now + 1))
        assertTrue(policy.visible(notice.copy(source = "mail"), now + 1))
    }

    @Test fun agentCanPreviewBoundedChangesButCannotSetUnknownSources() {
        val original = UiConfig(homeSignalPolicy = HomeSignalPolicy(mapOf("mail" to 48)))
        val reply = HomeSignalPreview.reply(buildJsonObject { put("notification", 24); put("openWeight", 0.0) }, original)
        val patch = reply.change!!["patch"] as JsonArray
        val updated = UiConfigValidator.normalize(InterfacePatch.apply(original, patch))
        assertEquals(mapOf("notification" to 24, "mail" to 48), updated.homeSignalPolicy.ttlHours)
        assertEquals(0.0, updated.homeSignalPolicy.openWeight, 0.0)
        assertEquals(mapOf("mail" to 48), original.homeSignalPolicy.ttlHours)
        assertNull(HomeSignalPreview.reply(buildJsonObject { put("calendar", 1) }, original).change)
        assertNull(HomeSignalPreview.reply(buildJsonObject { put("notification", 721) }, original).change)
    }

    @Test fun instanceOverridesAreIsolatedAcrossNativeWebAndEmailSources() {
        val app = "com.example.chat"
        val web = "w-" + "1".repeat(24)
        val mail = "m-" + "2".repeat(24)
        val otherMail = "m-" + "3".repeat(24)
        val policy = HomeSignalPolicy(ttlHours = mapOf("mail" to 12),
            instanceTtlHours = mapOf("notification/$app" to 1, "web/$web" to 1, "mail/$mail" to 0)).validated()
        val old = now - 3_600_000L
        val older = now - 30L * 3_600_000L
        fun row(id: String, kind: String, app: String = "", at: Long = old) = Item(id, kind, app, at = at)
        assertFalse(policy.visible(row("notice", "notification", app), now))
        assertTrue(policy.visible(row("other-notice", "notification", "com.example.other"), now))
        val webRecord = row("web:$web:c:" + "4".repeat(24), "web")
        assertFalse(policy.visible(webRecord, now))
        assertFalse(policy.visible(webRecord.copy(id = "web:$web:" + "7".repeat(24)), now))
        assertTrue(policy.visible(webRecord.copy(id = "web:w-" + "5".repeat(24) + ":c:" + "4".repeat(24)), now))
        assertTrue(policy.visible(row("email:$mail:folder:7", "mail", at = older), now))
        assertFalse(policy.visible(row("email:$otherMail:folder:7", "mail", at = older), now))
        val reading = WebContextItem(web, "thread", "Reading", "", old, 0, "https://example.test/")
        assertEquals(now, policy.readingCutoff(reading))
        assertNull(policy.readingCutoff(reading.copy(source = "")))
    }

    @Test fun agentResolvesPrivateSourceFromOriginalRequestAndUsesNormalPreviewApplyUndo() = runBlocking {
        val address = "traveler@example.test"
        val id = EmailIds.forEmail(address)
        val target = HomeSignalPreview.Source("mail", id, address, setOf(address))
        val proposal = HomeSignalPreview.scoped("Only show email from $address for two hours.") { listOf(target) }
        assertFalse(proposal.instructions.contains(address))
        assertFalse(proposal.tool.toString().contains(id))
        val request = buildJsonObject { put("source", buildJsonObject { put("kind", "mail"); put("op", "set"); put("hours", 2) }) }
        val store = UiConfigStore(folder.root)
        val original = store.load()
        val reply = proposal.reply(request, original.config)
        val (review, edit) = AskInterface.preview(reply, original) { mapOf(target.key to target.label) }
        assertNotNull(review.card)
        assertTrue(review.card.toString().contains(address))
        assertEquals(original, store.load())
        assertNotNull(edit)
        val applied = AskInterface.commit(edit!!, store, locked = { false }, policy = { ActionDisposition.AUTO })
        assertEquals(AskEditState.APPLIED, applied.state)
        val updated = UiConfigStore(folder.root).load()
        assertEquals(mapOf("mail/$id" to 2), updated.config.homeSignalPolicy.instanceTtlHours)
        assertFalse(InterfacePatch.encode(updated.config).toString().contains(address))
        val inherit = buildJsonObject { put("source", buildJsonObject { put("kind", "mail"); put("op", "inherit") }) }
        val inheritance = proposal.reply(inherit, updated.config).change!!["patch"] as JsonArray
        assertTrue(InterfacePatch.apply(updated.config, inheritance).homeSignalPolicy.instanceTtlHours.isEmpty())
        val undone = AskInterface.undo(applied, store, locked = { false }, policy = { ActionDisposition.AUTO })
        assertEquals(AskEditState.UNDONE, undone.state)
        assertTrue(store.load().config.homeSignalPolicy.instanceTtlHours.isEmpty())
    }

    @Test fun localAutomaticRankingIsScopedAndReviewableWithoutCallingAModel() = runBlocking {
        val app = HomeSignalPreview.Source("notification", "com.example.practice", "Practice Chat", setOf("Practice Chat"))
        val web = HomeSignalPreview.Source("web", "w-" + "1".repeat(24), "Practice site", setOf("Practice site"))
        val store = UiConfigStore(folder.root)
        val original = store.load()
        val request = requireNotNull(HomeSignalPreview.directRequest("keep Practice Chat home ranking local"))
        val reply = HomeSignalPreview.directPreview(request, listOf(app, web), original.config)
        val (review, edit) = AskInterface.preview(reply, original) { mapOf(app.key to app.label) }
        assertNotNull(review.card)
        assertEquals(original, store.load())
        val applied = AskInterface.commit(requireNotNull(edit), store, locked = { false }, policy = { ActionDisposition.AUTO })
        assertEquals(AskEditState.APPLIED, applied.state)
        val policy = UiConfigStore(folder.root).load().config.homeSignalPolicy
        assertTrue(policy.localDecision(notice.copy(app = app.id)))
        assertFalse(policy.localDecision(notice.copy(app = "com.example.other")))
        assertFalse(policy.localDecision("web", web.id))
        val restore = requireNotNull(HomeSignalPreview.directRequest("restore usual home ranking for Practice Chat"))
        val inherited = HomeSignalPreview.directPreview(restore, listOf(app), UiConfig(homeSignalPolicy = policy))
        assertTrue(InterfacePatch.apply(UiConfig(homeSignalPolicy = policy),
            inherited.change!!["patch"] as JsonArray).homeSignalPolicy.localDecisionSources.isEmpty())
        val undone = AskInterface.undo(applied, store, locked = { false }, policy = { ActionDisposition.AUTO })
        assertEquals(AskEditState.UNDONE, undone.state)
        assertFalse(store.load().config.homeSignalPolicy.localDecision(notice.copy(app = app.id)))
        assertNull(HomeSignalPreview.directPreview(request, listOf(app, web.copy(aliases = app.aliases)), original.config).change)
        assertNull(HomeSignalPreview.directRequest("Do not keep Practice Chat home ranking local"))
    }

    @Test fun localSourcesAndAuthoredReaderRecordsStayOutOfAutomaticModelInputs() {
        val policy = HomeSignalPolicy(localDecisionSources = setOf("notification/com.example.local"))
        assertFalse(policy.admitsAutomaticModel(notice.copy(app = "com.example.local")))
        assertTrue(policy.admitsAutomaticModel(notice.copy(app = "com.example.other")))
        assertFalse(policy.admitsAutomaticModel(Item("record", "web", at = now, facts = setOf("authored_record"))))
        assertFalse(policy.admitsCachedSummary(setOf("NOTIFICATIONS", "CALENDAR")))
        assertFalse(policy.admitsCachedSummary(setOf("UNKNOWN")))
        assertTrue(policy.admitsCachedSummary(setOf("CALENDAR")))
    }

    @Test fun unknownOrAmbiguousSourcesNeverProduceAnEdit() {
        val one = HomeSignalPreview.Source("notification", "com.example.one", "Chat (one)", setOf("Chat", "com.example.one"))
        val two = HomeSignalPreview.Source("notification", "com.example.two", "Chat (two)", setOf("Chat", "com.example.two"))
        val request = buildJsonObject { put("source", buildJsonObject {
            put("kind", "notification"); put("name", "Chat"); put("op", "set"); put("hours", 6)
        }) }
        assertNull(HomeSignalPreview.scoped("Keep Chat notifications for six hours.") { listOf(one, two) }.reply(request, UiConfig()).change)
        assertNull(HomeSignalPreview.scoped("Keep banking notifications for six hours.") { listOf(one) }.reply(request, UiConfig()).change)
        assertNull(HomeSignalPreview.scoped("Keep Chat notifications for six hours.") { emptyList() }.reply(request, UiConfig()).change)
        assertNull(HomeSignalPreview.scoped("Keep Chat notifications for six hours.") { listOf(one) }
            .reply(buildJsonObject { put("source", request["source"] ?: JsonNull); put("notification", 6) }, UiConfig()).change)
        val valid = HomeSignalPreview.scoped("Keep com.example.one notifications for six hours.") { listOf(one, two) }
        assertNotNull(valid.reply(buildJsonObject { put("source", buildJsonObject {
            put("kind", "notification"); put("name", "com.example.one"); put("op", "set"); put("hours", 6)
        }) }, UiConfig()).change)
        val invalid = HomeSignalPolicy(instanceTtlHours = mapOf("mail/traveler@example.test" to 1))
        assertTrue(runCatching(invalid::validated).isFailure)
    }
}
