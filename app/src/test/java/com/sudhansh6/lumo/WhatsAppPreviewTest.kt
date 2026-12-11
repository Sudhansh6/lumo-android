package com.sudhansh6.lumo

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Local invented rows; no Android notification, WebView, or linked account. */
class WhatsAppPreviewTest {
    @get:Rule val tmp = TemporaryFolder()

    private val url = "https://web.whatsapp.com/"
    private val now = 86_450_000L
    private val source = WebSource(WebSourceIds.forUrl(url), url, lastSyncAt = now, state = WebSourceState.SYNCED)
    private val profile = WebSiteProfile("web.whatsapp.com", name = "WhatsApp", kind = "messages", watchRenderedList = true,
        extract = WebExtractHints(mode = "list", listLabel = "Chat list"))
    private val item = WebContextItem(source.id, WebLists.thread("[Test] Hike"), "[Test] Hike", "Thanks", now - 10, 2, url)

    @Test fun savedPreviewsKeepTheirOriginalKeyNames() {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val stored = json.encodeToString(WebContextItem.serializer(),
            item.copy(previewDirection = PreviewDirection.INCOMING, previewSender = "[Test] Ana", listScope = ChatListScope.ACTIVE))
        assertTrue(stored.contains("\"whatsAppDirection\":\"incoming-badge-v2\"") && stored.contains("\"whatsAppListScope\":\"active\""))
        assertEquals(PreviewDirection.INCOMING, json.decodeFromString(WebContextItem.serializer(), stored).previewDirection)
    }
    private val incoming = item.copy(previewDirection = PreviewDirection.INCOMING, listScope = ChatListScope.ACTIVE, sourceMessageAt = item.ts)
    private fun feed(items: List<WebContextItem>) = WebMessages.feed(items, profile, now, emptyMap(), "lumo")

    @Test fun readerPayloadSurvivesVisibleValidationAndStorageProjectionOnlyForExactWhatsAppList() {
        val payload = """{"ready":true,"url":"$url","listLabel":"Chat list","whatsAppListScope":"active","rows":[
            {"title":"[Test] Hike","preview":"Rae: · You: spelled correctly?","badge":2,"whatsAppDirection":"incoming-badge-v2","whatsAppSender":"Rae","whatsAppListScope":"active"},
            {"title":"[Test] Old payload","preview":"You: fine","badge":2},
            {"title":"[Test] Unsupported marker","preview":"Can we meet at 4 pm?","badge":2,"whatsAppDirection":"new-value"},
            {"title":"[Test] Own","preview":"Thanks","badge":1,"whatsAppDirection":"outgoing"},
            {"title":"[Test] Only title","badge":2,"whatsAppDirection":"incoming-badge-v2"}]}"""
        val watch = WebWatchSnapshot.parse(profile, url, payload)!!
        assertEquals(WebPageResult.parse(payload)?.rows, watch.rows) // The periodic parser sees the same shape.
        val hits = WebLists.items(source.id, watch.rows, url, now, ZoneOffset.UTC, true)
        assertEquals(listOf("incoming", "unknown", "unknown", "outgoing", "unknown"), hits.map { it.previewDirection.name.lowercase() })
        val result = feed(hits.map { it.copy(ts = now, sourceMessageAt = now) }).single()
        assertEquals("You: spelled correctly?", result.text) // The body can quote "You:"; Rae is still the author.
        assertEquals("Rae", result.sender)
        assertEquals("[Test] Hike", result.conversation)
        assertEquals("[Test] Hike", InboxReply(result).recipient)
        assertTrue(WebMessages.verifiedIncoming(result))
        val malformed = payload.replace("\"whatsAppSender\":\"Rae\"", "\"whatsAppSender\":null")
        assertEquals(PreviewDirection.UNKNOWN, WebPageResult.parse(malformed)!!.rows.first().previewDirection)
        listOf(payload.replace(url, "https://sub.web.whatsapp.com/"), payload.replace("Chat list", "Search results")).forEach { wrong ->
            assertTrue(WebPageResult.parse(wrong)!!.rows.all { it.previewDirection == PreviewDirection.UNKNOWN })
        }
    }

    @Test fun foregroundReadAndOutgoingWithdrawLiveProjectionAcrossStoreReopen() {
        val dir = tmp.newFolder()
        val codec = WebCodec({ it }, { it })
        val files = WebItemFiles(dir, codec)
        fun snapshot(preview: String, badge: Int, direction: String) =
            """{"ready":true,"url":"$url","listLabel":"Chat list","whatsAppListScope":"active","rows":[
                {"title":"${item.from}","preview":"$preview","time":"Today","badge":$badge,
                 "whatsAppDirection":"$direction","whatsAppListScope":"active"}]}"""
        fun merge(payload: String): List<WebContextItem> {
            val parsed = requireNotNull(WebWatchSnapshot.parse(profile, url, payload))
            val rows = WebLists.items(source.id, parsed.rows, url, now, ZoneOffset.UTC, true)
            val diff = WebDiff.apply(files.read(source.id), rows, now, keepMissing = true, clearMissingUnread = false)
            files.write(source.id, diff.items)
            return WebItemFiles(dir, codec).read(source.id)
        }
        assertEquals(1, feed(merge(snapshot("Can you review this?", 3, "incoming-badge-v2"))).size)
        val read = merge(snapshot("Can you review this?", 0, "incoming-badge-v2"))
        assertTrue(feed(read).isEmpty())
        assertEquals("Can you review this?", WebSourceIndex.hit(read.single()).body)
        val outgoing = merge(snapshot("You: Already reviewed", 7, "outgoing"))
        assertTrue(feed(outgoing).isEmpty())
        assertEquals(PreviewDirection.OUTGOING, outgoing.single().previewDirection)
        // The next incoming message in the same minute is still eligible.
        assertEquals("One more item to review", feed(merge(snapshot("One more item to review", 1, "incoming-badge-v2"))).single().text)
        val empty = """{"ready":true,"url":"$url","listLabel":"Chat list","whatsAppListScope":"active","rows":[]}"""
        val retained = merge(empty)
        assertTrue(feed(retained).isEmpty())
        assertEquals("One more item to review", WebSourceIndex.hit(retained.single()).body)
    }

    @Test fun outboundAndAmbiguousRowsStaySearchableAsWebButNeverProject() {
        val outbound = item.copy(previewDirection = PreviewDirection.OUTGOING)
        val conflicting = listOf(incoming.copy(preview = "\u200eYou\u00a0：Thanks"), incoming.copy(previewSender = "You"),
            incoming.copy(preview = "Dev: Thanks", previewSender = "Rae"), incoming.copy(url = "https://web.whatsapp.com.invalid.test/"))
        assertTrue(feed(listOf(item, outbound) + conflicting).isEmpty())
        val hit = WebSourceIndex.hit(outbound)
        assertEquals("web", hit.source)
        assertEquals(url, hit.path)
        assertEquals(outbound.preview, hit.body)
        val dm = feed(listOf(incoming.copy(preview = "Reminder: pack a torch"))).single()
        assertNull(dm.conversation)
        assertEquals(item.from, dm.sender)
        assertEquals("Reminder: pack a torch", dm.text)
        val sameName = feed(listOf(incoming.copy(preview = "[Test] Hike: Thanks", previewSender = "[Test] Hike"))).single()
        assertEquals(item.from, sameName.conversation)
        assertEquals("Thanks", sameName.text)
    }

    @Test fun conflictingSightingsDoNotReUseTheFirstIncomingDirection() {
        val first = WebRow(item.from, "Thanks", "Today", 2, previewDirection = PreviewDirection.INCOMING, listScope = ChatListScope.ACTIVE)
        val later = first.copy(previewDirection = PreviewDirection.OUTGOING)
        val accumulated = linkedMapOf<String, WebRow>()
        ListScroll.merge(accumulated, listOf(first))
        ListScroll.merge(accumulated, listOf(later))
        val sightings = listOf(accumulated.values.toList(), listOf(first, later.copy(title = item.from.uppercase())))
        for (rows in sightings) {
            val saved = WebLists.items(source.id, rows, url, now, ZoneOffset.UTC, true).single()
            assertEquals(first.preview, saved.preview)
            assertEquals(first.badge, saved.unread)
            assertEquals(PreviewDirection.UNKNOWN, saved.previewDirection)
            assertTrue(feed(listOf(saved)).isEmpty())
        }
    }

    @Test fun olderJsonlAndLegacyMigratedRowsNeverInheritDirectionOrTurnIntoNotifications() {
        val dir = tmp.newFolder()
        val files = WebItemFiles(dir, WebCodec({ it }, { it }))
        val prior = """{"source":"${source.id}","thread":"${item.thread}","from":"${item.from}","preview":"Thanks","ts":${item.ts},"unread":2,"url":"$url"}"""
        val file = dir.resolve("${source.id}.jsonl")
        file.writeText(prior)
        assertEquals(item, files.read(source.id).single())
        assertTrue(feed(files.read(source.id)).isEmpty())
        file.writeText(prior.dropLast(1) + ",\"whatsAppDirection\":\"future-tag\"}")
        assertEquals(item, files.read(source.id).single())
        for (membership in listOf("", ",\"whatsAppListScope\":\"unknown\"", ",\"whatsAppListScope\":\"future-value\"")) {
            file.writeText(prior.dropLast(1) + ",\"whatsAppDirection\":\"incoming-badge-v2\"$membership}")
            assertTrue(feed(files.read(source.id)).isEmpty())
        }
        // Rows written under the old unread inference need a new observation before showing Reply.
        val oldActive = incoming.copy(previewDirection = PreviewDirection.LEGACY_INFERRED)
        files.write(source.id, listOf(oldActive))
        assertEquals(oldActive, files.read(source.id).single())
        assertTrue(feed(files.read(source.id)).isEmpty())
        assertEquals(item.preview, WebSourceIndex.hit(files.read(source.id).single()).body)
        files.write(source.id, listOf(incoming))
        assertEquals(incoming, files.read(source.id).single())
        val migrated = WebLegacy.convert(listOf(incoming.copy(source = ConnectorIds.WHATSAPP)), source.id, url)
        assertEquals(item, migrated.single())
        assertTrue(feed(migrated).isEmpty())
        assertEquals(item.preview, WebSourceIndex.hit(migrated.single()).body)
    }

    @Test fun emptyOrNonActivePageCannotGrantMembershipEvenWithAnIncomingMarkedRow() {
        val row = """{"title":"Archived","preview":"Thanks","time":"Today","badge":2,"whatsAppDirection":"incoming-badge-v2","whatsAppListScope":"active"}"""
        fun page(scope: String, rows: String = row) = """{"ready":true,"url":"$url","listLabel":"Chat list","whatsAppListScope":"$scope","rows":[$rows]}"""
        for (scope in listOf("archived", "unknown", "future-value")) {
            val payload = page(scope)
            assertTrue(WebWatchSnapshot.parse(profile, url, payload)!!.rows.isEmpty())
            val parsed = WebPageResult.parse(payload)!!
            assertTrue(feed(WebLists.items(source.id, parsed.rows, url, now, ZoneOffset.UTC, true)).isEmpty())
        }
        assertTrue(WebWatchSnapshot.parse(profile, url, page("active", ""))!!.rows.isEmpty())
        val active = WebWatchSnapshot.parse(profile, url, page("active"))!!
        val actualChat = feed(WebLists.items(source.id, active.rows, url, now, ZoneOffset.UTC, true)).single()
        assertEquals("Archived", actualChat.title) // A verified chat, not a title blacklist.
    }

    @Test fun retainedHistoryCannotRepromoteAnArchivedOrAbsentChatWhenAnotherPreviewChanges() {
        val files = WebItemFiles(tmp.newFolder(), WebCodec({ it }, { it }))
        val other = incoming.copy(thread = WebLists.thread("[Test] Crew"), from = "[Test] Crew")
        val shown = feed(listOf(incoming)).single()
        val draft = InboxReply(shown).edit("Thanks").review()!!
        for (update in listOf(emptyList(), listOf(incoming.copy(listScope = ChatListScope.ARCHIVED)))) {
            val diff = WebDiff.apply(listOf(incoming, other), update + other.copy(preview = "New plans"), now,
                keepMissing = true, clearMissingUnread = false)
            val retained = diff.items.single { it.thread == incoming.thread }
            assertEquals(incoming.ts, retained.ts)
            assertEquals(incoming.unread, retained.unread)
            assertTrue(retained in diff.changed)
            files.write(source.id, diff.items)
            val disk = files.read(source.id)
            assertEquals(listOf(other.from), feed(disk).map { it.title })
            assertNull(WebMessages.openList(source, shown.key, shown) { feed(disk) })
            assertNull(WebMessages.reviewedList(draft, source) { feed(disk) })
            assertEquals(incoming.preview, WebSourceIndex.hit(retained).body)
            val restored = WebDiff.apply(disk, listOf(incoming.copy(ts = 0)), now, keepMissing = true, clearMissingUnread = false)
            assertEquals(incoming, restored.changed.single { it.thread == incoming.thread })
            assertEquals(listOf(shown), feed(restored.items))
        }
        val idleRemoval = WebDiff.apply(listOf(incoming), emptyList(), now, keepMissing = true, clearMissingUnread = false)
        assertEquals(ChatListScope.UNKNOWN, idleRemoval.changed.single().listScope)
    }

    @Test fun finalBackgroundFrameNotScrollUnionConfirmsActiveMembershipAndConflictAlwaysVetoes() {
        val first = WebRow(item.from, "Thanks", "Today", 2, previewDirection = PreviewDirection.INCOMING, listScope = ChatListScope.ACTIVE)
        val other = first.copy(title = "[Test] Other")
        val gone = ListScroll.confirmVisible(listOf(first, other), listOf(other), 100)
        fun projected(rows: List<WebRow>) = feed(WebLists.items(source.id, rows, url, now, ZoneOffset.UTC, true)).map { it.title }
        assertEquals(listOf(other.title), projected(gone))
        assertTrue(projected(ListScroll.confirmVisible(listOf(first), emptyList(), 100)).isEmpty()) // includes timeout fallback
        for (scope in listOf(ChatListScope.ARCHIVED, ChatListScope.UNKNOWN)) {
            val conflicting = first.copy(title = first.title.uppercase(), listScope = scope)
            for (rows in listOf(listOf(first, conflicting), listOf(conflicting, first))) {
                assertTrue(projected(rows).isEmpty())
                assertTrue(projected(ListScroll.confirmVisible(rows, listOf(first), 100)).isEmpty())
                val history = linkedMapOf<String, WebRow>()
                ListScroll.merge(history, rows.map { it.copy(title = first.title) })
                assertTrue(projected(ListScroll.confirmVisible(history.values, listOf(first), 100)).isEmpty())
            }
        }
    }

    @Test fun pollingAndUnreadChangesCannotInventAFreshMessageTime() {
        val unknown = incoming.copy(ts = 0, sourceMessageAt = null)
        val first = WebDiff.apply(emptyList(), listOf(unknown), now).items.single()
        assertEquals(now, first.ts) // Search may use observation time.
        assertTrue(feed(listOf(first)).isEmpty())
        val subsequent = WebDiff.apply(listOf(first), listOf(unknown.copy(unread = 100)), now + 100).items.single()
        assertNull(subsequent.sourceMessageAt)
        assertTrue(feed(listOf(subsequent)).isEmpty())

        val prior = incoming.copy(sourceMessageAt = 1L)
        val reread = WebDiff.apply(listOf(prior), listOf(unknown.copy(unread = 8)), now).items.single()
        assertEquals(1L, reread.sourceMessageAt)
        assertTrue(feed(listOf(reread)).isEmpty())

        val read = WebDiff.apply(listOf(incoming), listOf(unknown.copy(unread = 0)), now).items.single()
        assertTrue(feed(listOf(read)).isEmpty())
        val replied = WebDiff.apply(listOf(incoming), listOf(unknown.copy(preview = "Sent my reply",
            previewDirection = PreviewDirection.OUTGOING)), now).items.single()
        assertTrue(feed(listOf(replied)).isEmpty())
        assertEquals("Sent my reply", WebSourceIndex.hit(replied).body)
        val withNewTime = incoming.copy(preview = "New direct question?", sourceMessageAt = now)
        assertEquals(now, feed(WebDiff.apply(listOf(replied), listOf(withNewTime), now).items).single().postTime)
    }

    @Test fun directionOnlyDowngradePersistsWithoutReagingOrLeavingStaleNotificationAccess() {
        val shown = feed(listOf(incoming)).single()
        val draft = InboxReply(shown)
        assertEquals("You’re welcome.", draft.suggestion)
        val stale = shown.copy(incomingWhatsAppPreview = false)
        assertNull(InboxReply(stale).suggestion)
        assertNull(WebMessages.openList(source, stale.key, stale) { listOf(shown) })
        assertEquals(url, WebMessages.openList(source, shown.key, shown) { listOf(shown) }?.url)
        val review = draft.edit("You’re welcome.").review()!!
        for (nextDirection in listOf(PreviewDirection.UNKNOWN, PreviewDirection.OUTGOING)) {
            val diff = WebDiff.apply(listOf(incoming), listOf(incoming.copy(ts = 0, previewDirection = nextDirection)), now,
                keepMissing = true, clearMissingUnread = false)
            assertEquals(incoming.copy(previewDirection = nextDirection), diff.changed.single())
            assertEquals(2, diff.items.single().unread) // The general cache is not rewritten as read.
            val current = feed(diff.items)
            assertNull(WebMessages.openList(source, shown.key, shown) { current })
            assertNull(WebMessages.reviewedList(review, source) { current })
            assertFalse(WebMessages.verifiedIncoming(shown.copy(incomingWhatsAppPreview = false)))
        }
    }
}
