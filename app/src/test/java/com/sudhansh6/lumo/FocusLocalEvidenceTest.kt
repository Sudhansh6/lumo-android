package com.sudhansh6.lumo

import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FocusLocalEvidenceTest {
    private val focus = Focus("f", "Opal Mesa trip", 0L)
    private val mail = EmailMessage("INBOX", 7L, "Lodge", subject = "Opal Mesa hotel confirmation", date = 10L, text = "Room booked for 2028-05-01.")
    private val account = EmailAccount(EmailIds.forEmail("lodge@example.test"), "lodge@example.test", "imap.example.test", state = EmailState.SYNCED, lastSyncAt = 10)
    private val url = "https://web.whatsapp.com/"
    private val wa = WebSource(WebSourceIds.forUrl(url), url, state = WebSourceState.SYNCED, lastSyncAt = 20)
    private val page = SearchHit("page:p-route", "Opal Mesa packing", "Bring the map. Booking XZ5298.", "notes", "pages/p-route.md")
    private val chat = WebContextItem(wa.id, WebLists.thread("Rangers"), "Rangers", "Pickup for booking XZ5298", 20L, 0, url, listScope = ChatListScope.ACTIVE)
    private val classification = "stay"
    // Recorded decisions for synthetic revisions; no classifier or real model runs in this test.
    private fun recorded(message: EmailMessage): String? = classification.takeIf { message.uid == mail.uid && !message.text.endsWith("Unsubscribe.") }
    private inner class Local : AskEvidenceStore {
        var unlocked = true
        var accounts = listOf(account)
        var linked = listOf(wa)
        var message = mail
        var extraMail = emptyList<EmailMessage>()
        var preview = chat
        var note: SearchHit? = page
        var indexReads = 0
        override fun unlocked() = unlocked
        override fun accounts() = accounts
        override fun linkedWeb() = linked
        override fun meaningEnabled() = false
        override fun note(id: String) = note?.takeIf { it.id == id }
        override fun messages(account: String) = extraMail + message
        override fun previews(owner: String) = listOf(preview)
        override suspend fun meaning(topic: String, ids: Set<String>) = emptyMap<String, Float>()
        override fun ids(source: String, prefixes: List<String>, query: String?, limit: Int): List<String> {
            indexReads++
            // IDs deliberately survive all revocations and edits. Only canonical reads can validate them.
            return (listOf(page.id, WebSourceIndex.id(chat)) + messages(account.id).map { EmailRules.indexId(account.id, it) }).take(limit)
        }
    }
    private suspend fun collect(local: Local, discover: Boolean = true, kept: Set<String> = emptySet()) =
        FocusLocalEvidence.collect(local, focus.title, kept, discover, { _, message -> recorded(message) }, ZoneOffset.UTC)
    private fun project(rows: List<FocusItem>, feedback: FocusFeedback = FocusFeedback()) =
        FocusSources.project(focus, FocusSources.terms(focus.title), feedback, null, rows, ZoneOffset.UTC)

    @Test fun sharedRowsEnterFocusOnceAndIndirectReferenceStaysSeparate() = runBlocking {
        val local = Local()
        val rows = collect(local)
        val model = project(rows + rows)
        assertEquals(setOf("notes", "email"), model.items.map { it.source }.toSet())
        assertEquals(2, model.items.size)
        assertEquals(FocusKind.STAY, model.items.single { it.source == "email" }.kind)
        val uncertain = model.maybe.single()
        assertEquals("Open WhatsApp chat list", uncertain.citation?.action)
        assertEquals(setOf("Open in Notes", "Review email"), model.items.map { it.citation?.action }.toSet())
        assertTrue(uncertain.score < FocusCollection.MATCH)
        val keep = FocusCollection.vote(FocusFeedback(), uncertain, FocusSources.terms(focus.title), true)
        assertTrue(project(rows, keep).items.any { it.id == uncertain.id })
        assertTrue(project(rows, FocusCollection.vote(keep, uncertain, FocusSources.terms(focus.title), false)).maybe.isEmpty())
        local.preview = chat.copy(preview = "Opal Mesa permits are ready")
        assertTrue(project(collect(local)).items.any { it.source == "messages" })
    }

    @Test fun manualModeReadsOnlyPersistedKeepsWithoutDiscoveryThenRefreshCanDiscover() = runBlocking {
        val local = Local()
        assertTrue(UiConfig().collectFocusSources(explicitRefresh = false))
        val disabled = UiConfig(focusAutoCollect = false)
        assertTrue(collect(local, discover = disabled.collectFocusSources(explicitRefresh = false)).isEmpty())
        val kept = setOf(page.id, FocusEvidence.mailId(account.id, mail), WebSourceIndex.id(chat))
        val rows = collect(local, discover = false, kept = kept)
        assertEquals(kept, rows.map { it.id }.toSet())
        assertEquals(0, local.indexReads)
        assertTrue(rows.all { it.citation?.keptOnly == true })
        assertNotNull(FocusLocalEvidence.resolve(local, "Renamed focus", rows.first().citation!!))
        local.linked = emptyList(); local.accounts = listOf(account.copy(folders = emptyList()))
        assertEquals(listOf(page.id), collect(local, discover = false, kept = kept).map { it.id })
        assertTrue(collect(local, discover = disabled.collectFocusSources(explicitRefresh = true)).isNotEmpty() && local.indexReads > 0)
    }

    @Test fun focusCanScreenPastTheAskCardCapWithoutChangingAskOrOpeningStaleRows() = runBlocking {
        val local = Local().apply {
            extraMail = (1L..5L).map { mail.copy(uid = it, text = "${mail.text} Weekly digest $it. Unsubscribe.") }
        }
        assertEquals(4, AskEvidenceSearch.find(local, focus.title).items.count { it.source == "email" })
        val ref = collect(local).single { it.source == "email" }.citation!!
        assertEquals(EmailRules.indexId(account.id, mail), ref.item.hit.id)
        assertNotNull(FocusLocalEvidence.resolve(local, focus.title, ref))
        local.accounts = listOf(account.copy(folders = emptyList()))
        assertNull(FocusLocalEvidence.resolve(local, focus.title, ref))
    }

    @Test fun exactIncludesRecoverCanonicalRowsWithoutAddingGenericAliasesOrLeakingQueryText() = runBlocking {
        val local = Local().apply { note = page.copy(title = "Glass Slope", body = "Bring the map. Booking XZ5298.") }
        val base = FocusSources.terms(focus.title)
        val profile = FocusProfiles.local(focus.title, base).editedFrom("Glass Slope, Mesa, hotel")!!
        val coverage = mutableListOf<String>()
        suspend fun scan(discover: Boolean) = FocusLocalEvidence.collect(local, focus.title, emptySet(), discover, { _, _ -> classification },
            ZoneOffset.UTC, profile.sharedAliases(base), coverage::add)
        assertTrue(scan(false).isEmpty() && coverage.isEmpty())
        val rows = scan(true)
        assertEquals(listOf("glass slope"), profile.sharedAliases(base))
        assertEquals(listOf(AskEvidenceSearch.findForFocus(local, focus.title, AskEvidenceQuery(focus.title, base.phrase, profile.sharedAliases(base))).coverage), coverage)
        assertTrue(coverage.single().contains("Notes: matched") && coverage.single().contains("not message history"))
        assertFalse(listOf(focus.title, "Glass", "Rangers", "XZ5298", "Lodge").any { it in coverage.single() })
        assertFalse(rows.any { it.source == "messages" }) // An alias does not start a second reference expansion.
        val ref = rows.single { it.source == "notes" }.citation!!
        assertEquals(page.id, FocusLocalEvidence.resolve(local, focus.title, ref)?.id)
        local.note = local.note!!.copy(title = "Glass", body = "Hotel booking")
        assertNull(FocusLocalEvidence.resolve(local, focus.title, ref))
        assertFalse(scan(true).any { it.source == "notes" })
        local.unlocked = false
        assertTrue(scan(true).isEmpty() && "unavailable" in coverage.last())
    }

    @Test fun broadFocusUsesExplicitIncludesWithoutMatchingItsBroadTitle() = runBlocking {
        val focus = Focus("work", "Work", 0L)
        val base = FocusSources.terms(focus.title)
        val profile = FocusProfiles.local(focus.title, base).editedFrom("Glass Slope")!!
        val local = Local().apply {
            note = page.copy(title = "Glass Slope", body = "Planning notes and map.")
            message = mail.copy(subject = "Work schedule", text = "Unrelated plans.")
        }
        suspend fun scan(aliases: List<String>) = FocusLocalEvidence.collect(local, focus.title, emptySet(), true,
            { _, _ -> "stay" }, ZoneOffset.UTC, aliases)
        assertTrue(scan(emptyList()).isEmpty())
        val rows = scan(profile.sharedAliases(base))
        assertEquals(listOf(page.id), rows.map { it.id })
        val ref = rows.single().citation!!
        assertEquals(page.id, FocusLocalEvidence.resolve(local, focus.title, ref)?.id)
        local.note = local.note!!.copy(title = "Work schedule")
        assertNull(FocusLocalEvidence.resolve(local, focus.title, ref))
    }

    @Test fun tapRequiresSameExcerptGrantAndUnlockedDevice() = runBlocking {
        val local = Local()
        val refs = collect(local).associate { it.source to it.citation!! }
        for (ref in refs.values) assertNotNull(FocusLocalEvidence.resolve(local, focus.title, ref))
        local.accounts = listOf(account.copy(state = EmailState.NEEDS_PASSWORD))
        assertNull(FocusLocalEvidence.resolve(local, focus.title, refs.getValue("email")))
        local.note = null // previously reviewed bridge lost its support
        assertNull(FocusLocalEvidence.resolve(local, focus.title, refs.getValue("messages")))
        local.note = page.copy(body = "Changed contents")
        assertNull(FocusLocalEvidence.resolve(local, focus.title, refs.getValue("notes")))
        local.note = page; local.unlocked = false
        assertTrue(collect(local).isEmpty())
        assertNull(FocusLocalEvidence.resolve(local, focus.title, refs.getValue("notes")))
    }

    @Test fun unvettedMailCannotSupplyAHiddenBridgeToAChat() = runBlocking {
        val local = Local().apply { note = null; message = mail.copy(text = "Booking XZ5298. Unsubscribe.") }
        assertTrue(AskEvidenceSearch.find(local, focus.title).items.any { it.supportingSource == "email" })
        assertTrue(collect(local).isEmpty())
        val pinned = collect(local, kept = setOf(WebSourceIndex.id(chat))).single().citation!!
        assertTrue(pinned.keptOnly && pinned.support == null)
        assertNotNull(FocusLocalEvidence.resolve(local, focus.title, pinned))
        local.message = mail.copy(text = "Booking XZ5298. " + "Check in at noon. ".repeat(30))
        val bridge = project(collect(local)).maybe.single()
        assertEquals("messages", bridge.source)
        assertNotNull(FocusLocalEvidence.resolve(local, focus.title, bridge.citation!!))
        local.message = local.message.copy(text = local.message.text + " Unsubscribe.")
        assertNull(FocusLocalEvidence.resolve(local, focus.title, bridge.citation))
    }

    @Test fun changesOutsideTheReviewedMailExcerptInvalidateItsCue() = runBlocking {
        val local = Local().apply { message = mail.copy(text = "Opal Mesa booking details. ".repeat(30)) }
        val ref = collect(local).single { it.source == "email" }.citation!!
        local.message = local.message.copy(text = local.message.text + " Unsubscribe.")
        assertNotNull(AskEvidenceSearch.resolve(local, focus.title, ref.item)) // The reviewed excerpt did not change.
        assertNull(FocusLocalEvidence.resolve(local, focus.title, ref))
    }

    @Test fun rawFtsOrMailKeywordsCannotBypassCanonicalRowsOrUnderstanding() = runBlocking {
        val local = Local()
        assertNull(FocusSources.indexedItem(page)); assertNull(FocusSources.indexedItem(WebSourceIndex.hit(chat)))
        assertNull(FocusSources.indexedItem(EmailRules.hit(account.id, mail)))
        assertNull(FocusSources.indexedItem(page.copy(id = "journal:stale", path = "journal.md")))
        val unknown = FocusLocalEvidence.collect(local, focus.title, emptySet(), true, { _, _ -> null }, ZoneOffset.UTC)
        assertFalse(unknown.any { it.source == "email" })
        local.message = mail.copy(text = "Room booked. " + "details ".repeat(100) + " Unsubscribe.")
        assertFalse(FocusLocalEvidence.collect(local, focus.title, emptySet(), true, { _, _ -> null }, ZoneOffset.UTC).any { it.source == "email" })
        local.message = mail
        val revoked = FocusLocalEvidence.collect(local, focus.title, emptySet(), true, { _, _ ->
            local.accounts = emptyList(); classification
        }, ZoneOffset.UTC)
        assertTrue(revoked.isEmpty())
    }
    @Test fun broadFocusNamesNeverDiscoverByName() {
        listOf("Work", "Home", "Health", "Home & family", "Kids", "Side projects").forEach { assertTrue(it, FocusCollection.broadTitle(it)) }
        listOf("Grand Canyon trip", "Lumo", "Ava's birthday", "Portland", "Studio work").forEach { assertFalse(it, FocusCollection.broadTitle(it)) }
    }
}
