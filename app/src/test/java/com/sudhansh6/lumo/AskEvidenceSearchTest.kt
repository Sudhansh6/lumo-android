package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Fake only local IO. Runs the same plan, grants, candidate hydration, snippets, merge, and tap as the Android adapter. */
class AskEvidenceSearchTest {
    private val topic = "Find everything about our upcoming Opal Mesa trip across my email, Notes and WhatsApp"
    private fun account(email: String) = EmailAccount(EmailIds.forEmail(email), email, "imap.example.test", state = EmailState.SYNCED, lastSyncAt = 99)
    private val first = account("river@example.test")
    private val second = account("kite@example.test")
    private val url = "https://web.whatsapp.com/"
    private val wa = WebSource(WebSourceIds.forUrl(url), url, lastSyncAt = 88, state = WebSourceState.SYNCED)
    private fun chat(name: String, text: String, source: String = wa.id) = WebContextItem(source, WebLists.thread(name), name,
        text, 20, 0, url, listScope = ChatListScope.ACTIVE)
    private fun mail(uid: Long, subject: String, text: String, folder: String = "INBOX") = EmailMessage(folder, uid,
        "Invented lodge", subject = subject, text = text, date = 30)

    private inner class Local : AskEvidenceStore {
        var allowed = true
        var accounts = listOf(first, second)
        var web = listOf(wa)
        val pages = mutableMapOf<String, SearchHit>()
        val mails = mutableMapOf<String, MutableList<EmailMessage>>()
        val chats = mutableListOf<WebContextItem>()
        val index = mutableListOf<SearchHit>() // intentionally survives edits/unlink
        val queries = mutableListOf<String>()
        val mailReads = mutableListOf<String>()
        var onMeaning: () -> Unit = {}
        var useMeaning = true
        var hostileIndex = false
        fun page(n: Int, title: String, text: String) {
            val h = SearchHit("page:p-fake$n", title, text, "notes", "pages/p-fake$n.md")
            pages[h.id] = h; index += h
        }
        fun add(a: EmailAccount, m: EmailMessage) { mails.getOrPut(a.id) { mutableListOf() } += m; index += EmailRules.hit(a.id, m) }
        fun add(c: WebContextItem) { chats += c; index += WebSourceIndex.hit(c) }
        init {
            page(1, "Field notebook", "Weather records. ".repeat(55) + "Opal Mesa: pack the copper flask. Booking VX73P4.")
            add(first, mail(1, "Permit pickup", "Bring ID for booking VX73P4.")) // no topic words; exact cross-source reference
            add(second, mail(2, "Opal Mesa train", "The station is on Echo Lane."))
            add(first, mail(3, "Opal Hotel", "Cedar Mesa trip: bring ID for booking VX73P5.")) // both terms, wrong entity
            add(first, mail(4, "Opal Mesa private label", "Closed folder.", "CLOSED"))
            add(chat("Cycling club", "Opal Mesa shuttle leaves at noon."))
            add(chat("Old chat", "Opal Mesa retained preview").copy(listScope = ChatListScope.UNKNOWN))
            add(chat("Archive", "Opal Mesa archived preview").copy(listScope = ChatListScope.ARCHIVED))
            add(chat("Deep link", "Opal Mesa message history").copy(url = url + "send?phone=1"))
            add(chat("Foreign cache", "Opal Mesa not from this source", "w-000000000000000000000000"))
        }
        override fun unlocked() = allowed
        override fun accounts() = accounts
        override fun linkedWeb() = web
        override fun messages(account: String): List<EmailMessage> { mailReads += account; return mails[account].orEmpty() }
        override fun previews(owner: String) = chats.toList()
        override fun note(id: String) = pages[id]
        override fun meaningEnabled() = useMeaning
        override fun ids(source: String, prefixes: List<String>, query: String?, limit: Int): List<String> {
            if (query != null) queries += query
            assertTrue(limit in 1..12)
            val terms = query?.let { FtsQueryBuilder.terms(it, plain = true) }.orEmpty()
            return index.filter { h -> (hostileIndex || h.source == source && prefixes.any(h.id::startsWith)) &&
                terms.all { (h.title + " " + h.body).contains(it, ignoreCase = true) } }.take(limit).map { it.id }
        }
        override suspend fun meaning(topic: String, ids: Set<String>): Map<String, Float> { onMeaning(); return ids.associateWith { 1f } }
    }

    @Test fun boundedEntityQueriesMergeThreeSourcesWithoutTreatingNearMatchesAsTheTrip() = runBlocking {
        val local = Local().apply { hostileIndex = true }
        val result = AskEvidenceSearch.find(local, topic)
        assertEquals(setOf("notes", "email", "messages"), result.items.take(3).map { it.source }.toSet())
        assertEquals(setOf("Field notebook", "Opal Mesa train", "Permit pickup", "Cycling club"), result.items.map { it.title }.toSet())
        val notebook = result.items.single { it.source == "notes" }
        assertTrue(notebook.excerpt.startsWith("…") && "copper flask" in notebook.excerpt)
        assertFalse(notebook.hit.body.contains("Weather records. ".repeat(12)))
        val bridged = result.items.single { it.title == "Permit pickup" }
        assertEquals("notes", bridged.supportingSource)
        assertEquals(bridged.hit.id, AskEvidenceSearch.resolve(local, topic, bridged)?.id)
        assertTrue(local.queries.containsAll(listOf("opal mesa", "vx73p4")))
        assertFalse(local.queries.any { "trip" in it || "everything" in it })
        assertTrue(result.coverage.contains("last sync") && result.coverage.contains("not message history"))
    }

    @Test fun scopeRevocationEvenDuringLookupBeatsStaleLexicalAndVectorRows() = runBlocking {
        val local = Local()
        val shown = AskEvidenceSearch.find(local, topic).items
        local.onMeaning = { local.web = listOf(wa.copy(state = WebSourceState.NEEDS_SIGN_IN)); local.accounts = listOf(first.copy(folders = emptyList())) }
        val changed = AskEvidenceSearch.find(local, topic)
        assertEquals(listOf("notes"), changed.items.map { it.source })
        assertTrue(changed.coverage.contains("Partial coverage"))
        for (item in shown.filterNot { it.source == "notes" }) assertNull(AskEvidenceSearch.resolve(local, topic, item))
        assertFalse(local.index.isEmpty())
        local.allowed = false
        assertNull(AskEvidenceSearch.resolve(local, topic, shown.first { it.source == "notes" }))
        assertTrue(AskEvidenceSearch.find(local, topic).items.isEmpty())
    }

    @Test fun tapRechecksCurrentContentAndCorroborationNotJustSourceOrCachedId() = runBlocking {
        val local = Local()
        val items = AskEvidenceSearch.find(local, topic).items
        val preview = items.single { it.source == "messages" }
        local.chats[0] = local.chats[0].copy(preview = "Opal Mesa shuttle is canceled.")
        assertNull(AskEvidenceSearch.resolve(local, topic, preview))
        local.pages.clear() // FTS still has the notebook and its booking reference
        val remaining = AskEvidenceSearch.find(local, topic).items
        assertFalse(remaining.any { it.title in setOf("Permit pickup", "Field notebook") })
        assertNull(AskEvidenceSearch.resolve(local, topic, items.single { it.title == "Permit pickup" }))
        assertTrue(remaining.any { it.excerpt.contains("canceled") })
    }

    @Test fun explicitYearRejectsAnotherTripToTheSamePlace() = runBlocking {
        val local = Local().apply {
            add(first, mail(10, "Opal Mesa 2027", "Train via Cedar East"))
            add(first, mail(11, "Opal Mesa 2028", "Train via Cedar West"))
        }
        val result = AskEvidenceSearch.find(local, "2028 Opal Mesa trip", setOf("email"))
        assertEquals(listOf("Opal Mesa 2028"), result.items.map { it.title })
        val cited = result.items.single()
        assertNull(AskEvidenceSearch.resolve(local, result.topic, cited.copy(hit = cited.hit.copy(path = "not the reviewed destination"))))
    }

    @Test fun optionalVectorsCanNominateButNotAssertRelevanceOrSupplyStaleText() = runBlocking {
        val local = Local().apply {
            page(77, "Shuttle", "Opal Mesa pickup now leaves Tuesday.")
            // Lexical index is a revision behind, so only the recent vector pass can nominate it.
            val i = index.lastIndex
            index[i] = index[i].copy(body = "Old pickup point.")
            useMeaning = false
        }
        assertFalse(AskEvidenceSearch.find(local, topic, setOf("notes")).items.any { it.title == "Shuttle" })
        local.useMeaning = true
        assertTrue(AskEvidenceSearch.find(local, topic, setOf("notes")).items.any { it.excerpt == "Opal Mesa pickup now leaves Tuesday." })
        assertFalse(AskEvidenceSearch.find(local, topic).items.any { it.title == "Opal Hotel" })
    }

    @Test fun badOwnerIdsWrongOriginsAndUnconfirmedSyncFailClosed() = runBlocking {
        val local = Local().apply {
            accounts = listOf(first.copy(id = second.id), second.copy(state = EmailState.NEEDS_PASSWORD), first.copy(lastSyncAt = 0))
            web = listOf(wa.copy(url = "https://web.whatsapp.com.invalid/"), wa.copy(state = WebSourceState.NEW), wa.copy(id = "w-000000000000000000000000"))
        }
        val result = AskEvidenceSearch.find(local, topic, setOf("email", "messages", "context"))
        assertTrue(result.items.isEmpty() && result.coverage.contains("unavailable"))
        assertTrue(local.queries.isEmpty() && local.mailReads.isEmpty())
    }

    @Test fun limitsEachSourceDeduplicatesAndSeparatesNoMatchFromUnavailable() = runBlocking {
        val local = Local()
        for (i in 2..17) local.page(i, "Packing ${i / 2}", "Opal Mesa: bring notebook ${i / 2}")
        val result = AskEvidenceSearch.find(local, topic)
        assertEquals(4, result.items.count { it.source == "notes" })
        assertEquals(result.items.size, result.items.distinctBy { it.title to it.excerpt }.size)
        assertTrue(result.items.any { it.source == "messages" } && result.items.any { it.source == "email" })
        val miss = AskEvidenceSearch.find(local, "Violet Harbor", setOf("notes"))
        assertTrue(miss.items.isEmpty() && "Notes: no match" in miss.coverage && "Partial" !in miss.coverage)
        local.onMeaning = { throw IllegalStateException("Optional on-device encoder missing") }
        assertTrue(AskEvidenceSearch.find(local, topic, setOf("notes")).items.isNotEmpty())
    }
}
