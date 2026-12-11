package com.sudhansh6.lumo

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class HomeAssemblyTest {
    private val now = ZonedDateTime.parse("2026-12-05T12:00:00Z")
    private val at = now.toInstant().toEpochMilli()
    private val skills get() = skillFixtures()
    private fun notice(id: String = "[Test] post") = LumoNotificationItem(id, "test.messages", "[Test] Messages", "[Test] Sender $id", "[Test] Can you reply?", at,
        canReply = true, canOpen = true, category = "msg", sender = "[Test] Sender $id")

    @Test fun importantVisaAndReviewMailNeedNoPersonTagButPromotionsAbstain() {
        val mails = listOf("Visa action", "Paper review", "Newsletter").mapIndexed { i, title -> Item("[Test] mail$i", "mail", title = "[Test] $title", text = "[Test] message", at = at) }
        val decisions = mails.associate { it.id to decisionFixture(it, action = it != mails.last()) }
        val home = HomeFloor.compose(mails, skills, now, decisions = decisions)
        assertEquals(setOf(mails[0].id, mails[1].id), home.skills.map { it.item.id }.toSet())
        assertTrue(mails.all { "person" !in it.facts })
    }
    @Test fun oneProjectionHasFourNeedsOneNowNoDuplicatesAndCalmEmptyState() {
        val items = (1..7).map { ContextBuilder.notification(notice("[Test] $it")) } +
            listOf(Item("[Test] timer", "notification", title = "[Test] Timer", at = at, facts = setOf("timer")))
        val home = HomeFloor.compose(items, skills, now)
        assertEquals(4, home.skills.count { it.skill.show.section == "needs" })
        assertEquals(1, home.skills.count { it.skill.show.section == "now" })
        assertEquals(3, home.moreNeeds)
        val html = HomeRenderer.render(now, home)
        assertTrue(html.indexOf("Needs you") < html.indexOf(">Now<"))
        assertFalse(html.contains("For you")); assertFalse(html.contains("tc-feedback"))
        assertTrue(HomeRenderer.render(now, LocalHome()).contains("Nothing needs you"))
    }
    @Test fun needsYouGroupsOneAppIntoOneActionableRowAndDropsOngoingAndNudges() {
        val nudge = notice("[Test] nudge").copy(packageName = "com.openai.chatgpt", app = "[Test] Chat", title = "[Test] Continue your chat",
            text = "[Test] Continue your chat", sender = null, category = null, canReply = false)
        val nudges = (1..3).map { ContextBuilder.notification(nudge.copy(key = "[Test] nudge $it", postTime = at - it)) }
        assertTrue("App handoff nudges are not needs", HomeFloor.compose(nudges, skills, now).skills.none { it.skill.show.section == "needs" })
        val asha = (1..3).map { ContextBuilder.notification(notice("[Test] Asha").copy(key = "[Test] asha $it", text = "[Test] Lunch $it?", postTime = at - it)) }
        val repeat = ContextBuilder.notification(notice("[Test] Asha").copy(key = "[Test] asha again", text = "[Test] Lunch 1?", postTime = at - 9))
        val ongoing = ContextBuilder.notification(notice("[Test] Backup").copy(ongoing = true))
        val home = HomeFloor.compose(asha + repeat + ongoing, skills, now)
        val row = home.skills.single { it.skill.show.section == "needs" }
        assertEquals(3, row.items.size)
        val html = HomeRenderer.render(now, home)
        assertTrue(html.contains("[Test] Sender [Test] Asha · 3")); assertTrue(html.contains(">Open</button>"))
        assertFalse(html.contains("Details")); assertFalse(html.contains("<form")); assertFalse(html.contains("Reply to people"))
        assertTrue(html.contains("data-action=\"skill.dismiss\"")); assertTrue(html.contains("data-action=\"skill.ask\""))
        val single = HomeRenderer.render(now, HomeFloor.compose(listOf(asha.first()), skills, now))
        assertTrue(single.contains(">Reply</button>")); assertEquals(1, Regex("\\[Test] Lunch 1\\?").findAll(single).count())
        assertFalse(single.contains("<span class=\"row-sub\">[Test] Sender"))
    }
    @Test fun returnMailIsAToDoWithItsDropOffAndRefund() {
        val mail = ContextBuilder.notification(LumoNotificationItem("[Test] return", "com.google.android.gm", "Gmail", "[Test] Shop.com",
            "Return request confirmed\nDrop off by Mon, Feb 1\nDropoff location [TEST] UPS STORE, 1 TEST AVE\nTotal estimated refund \$1.00", at,
            canReply = false, canOpen = true, category = "email", hasPeople = true))
        val html = HomeRenderer.render(now, HomeFloor.compose(listOf(mail), skills, now, decisions = mapOf(mail.id to decisionFixture(mail, kind = "shipment", stage = "return"))))
        assertFalse(html.contains("Nothing needs you"))
        assertTrue(html, html.contains(">To do<") && html.indexOf(">To do<") < html.indexOf("Return: drop off"))
        assertTrue(html, html.contains("Return: drop off by Mon, Feb 1 at [TEST] UPS STORE · \$1.00 refund"))
        assertTrue(html, html.contains(">Open return</button>"))
        val placed = ContextBuilder.notification(LumoNotificationItem("[Test] placed", "com.google.android.gm", "Gmail", "[Test] Shop.com",
            "Ordered 2 items", at, canReply = false, canOpen = true, category = "email", hasPeople = true))
        val updates = HomeRenderer.render(now, HomeFloor.compose(listOf(placed), skills, now, decisions = mapOf(placed.id to decisionFixture(placed, kind = "shipment", stage = "update"))))
        assertTrue(updates, updates.contains(">Updates<") && !updates.contains(">Needs you<") && !updates.contains(">Arriving today<"))
        val today = HomeRenderer.render(now, HomeFloor.compose(listOf(placed), skills, now, decisions = mapOf(placed.id to decisionFixture(placed, kind = "shipment", stage = "today"))))
        assertTrue(today, today.contains(">Arriving today<") && today.contains(">Track</button>"))
        assertTrue(NotificationOrigin.automatedSender("mailto:return@test.example")); assertTrue(NotificationOrigin.automatedSender("no-reply@test.example"))
        assertFalse(NotificationOrigin.automatedSender("mailto:asha@test.example"))
    }
    @Test fun deviceItemsStampedNowDoNotScheduleAnImmediateRebuild() {
        val clock = Item("clock", "device", "Lumo", at = at, facts = setOf("routine"))
        val next = HomeFloor.compose(listOf(clock), skills, now).nextRideChange
        assertTrue("next=$next", next == null || next - at >= 60_000)
    }
    @Test fun scopedHomeUsesCollectionMembershipRatherThanASecondLayout() {
        val first = Item("[Test] trip", "calendar", title = "[Test] A trip", at = at + 3600000, end = at + 7200000)
        val unrelated = first.copy(id = "[Test] work", title = "[Test] Work")
        val member = Skill("membership", "[Test] Collection", listOf(SkillMatch(title = "A trip")), SkillShow("none"), into = "[Test] collection")
        val home = HomeFloor.compose(listOf(first, unrelated), skills + member, now, collectionId = "[Test] collection")
        assertEquals(listOf(first.id), home.skills.map { it.item.id }.distinct())
        assertEquals(2, HomeFloor.scopeItems(listOf(first, unrelated), skills, now, emptyMap(), null).size)
        assertTrue(HomeFloor.compose(listOf(first), skills, now, collectionId = "[Test] unknown").isEmpty)
    }
    @Test fun recurringCalendarAndDuplicateRemindersCollapseToTheNextOccurrence() {
        val near = Item("[Test] next", "calendar", title = "[Test] Daily call", at = at + 3600000, end = at + 7200000)
        val later = near.copy(id = "[Test] later", at = at + 86400000, end = at + 90000000)
        val reminder = near.copy(id = "[Test] reminder", source = "notification", facts = setOf("calendar_notice"))
        assertEquals(listOf(near), ContextBuilder.normalize(listOf(later, reminder, near), at))
    }
    @Test fun timerIsCountdownOrExplicitAlarmNeverCountUpStatusOrCall() {
        val status = notice().copy(ongoing = true, category = "status", chronometer = true, countDown = false, packageName = "test.battery")
        assertFalse(ContextBuilder.isTimer(status)); assertTrue(ContextBuilder.isSystemStatus(status))
        assertTrue(ContextBuilder.isTimer(status.copy(countDown = true)))
        assertTrue(ContextBuilder.isTimer(status.copy(category = "alarm", chronometer = false)))
        assertTrue(ContextBuilder.isTimer(status.copy(category = "stopwatch", chronometer = false)))
        assertFalse(ContextBuilder.isTimer(status.copy(category = "call", countDown = true)))
    }
    @Test fun panelSharesSkillsDeduplicatesAndDoesNotCountSystemAsUpdates() {
        val message = notice()
        val status = notice("[Test] battery").copy(packageName = "test.battery", category = "status", ongoing = true, chronometer = true, sender = null, canReply = false)
        val inbox = InboxModel.build(listOf(message, message.copy(key = "[Test] duplicate"), status), at, InboxRules(), skills = skills)
        assertEquals(1, inbox.needs.size)
        assertTrue(inbox.motion.isEmpty()); assertEquals(0, inbox.digestCount); assertEquals(0, inbox.heldCount)
        assertEquals("System", inbox.held.single().app)
    }
    @Test fun tripPrepIsAnEditableSkillAndAppActionsOnlyAppearWhenInstalled() {
        val trip = Item("[Test] flight", "calendar", title = "[Test] SFO → CDG", at = at + 86400000, end = at + 90000000, place = "CDG", facts = setOf("trip"), start = at + 86400000)
        val prep = skills.single { it.id == "trip-prep" }
        val decisions = mapOf(trip.id to decisionFixture(trip, trip = true))
        val home = HomeFloor.compose(listOf(trip), listOf(prep), now, decisions = decisions, installed = { it == "com.spotify.music" })
        assertEquals(listOf("com.spotify.music"), home.skills.single().skill.show.actions.map { it.target })
        assertTrue(HomeFloor.compose(listOf(trip), listOf(prep), now, decisions = decisions, installed = { false }).skills.isEmpty())
        assertTrue(HomeFloor.compose(listOf(trip), listOf(prep.copy(enabled = false)), now, decisions = decisions).skills.isEmpty())
    }
    @Test fun postedNotificationsNeverEnterSearchResults() {
        val notification = SearchHit("notification:[Test] posted", "[Test] Message", "[Test] same words", "notification")
        val mail = SearchHit("[Test] mail", "[Test] Mail", "[Test] same words", "email")
        assertTrue(SearchIndex.isInternal(notification))
        assertEquals(listOf(mail), HybridRanking.merge(listOf(notification, mail), listOf(notification)))
    }
    @Test fun timeBoundaryPromotesOnlyTheRealEventAndExpiresAfterItsEnd() {
        val event = Item("test-event", "calendar", title = "[Test] Review", at = at + 3600000, end = at + 7200000)
        assertEquals("coming", HomeFloor.compose(listOf(event), skills, now).skills.single().skill.show.section)
        assertEquals("needs", HomeFloor.compose(listOf(event), skills, now.plusMinutes(31)).skills.single().skill.show.section)
        assertTrue(HomeFloor.compose(listOf(event), skills, now.plusHours(3)).skills.isEmpty())
    }

    @Test fun sectionFingerprintsIsolateInputsAndLetTheCallerReuseUnchangedFragments() {
        val local = HomeFloor.compose(listOf(ContextBuilder.notification(notice())), skills, now,
            pages = listOf(PageChip("p-test-one", null, "[Test] First page")))
        val before = HomeRenderer.sections(now, local)
        val updated = local.copy(pages = listOf(PageChip("p-test-two", null, "[Test] Next page")))
        val after = HomeRenderer.sections(now.plusMinutes(1), updated)
        assertEquals(before.map { it.id }, after.map { it.id })
        assertEquals(listOf("pages"), before.zip(after).filter { (a, b) -> a.fingerprint != b.fingerprint }.map { it.first.id })
        val previous = before.associate { it.id to (it.fingerprint to it.render()) }
        val rendered = mutableListOf<String>()
        val html = HomeRenderer.assemble(after) { section ->
            previous[section.id]?.takeIf { it.first == section.fingerprint }?.second ?: section.render().also { rendered += section.id }
        }
        assertEquals(listOf("pages"), rendered)
        assertEquals(HomeRenderer.render(now.plusMinutes(1), updated), html)
        assertTrue(html.contains("[Test] Next page")); assertFalse(html.contains("[Test] First page"))
    }

    @Test fun sectionIdsStayStableButFingerprintsNeverCrossCollectionScopes() {
        val one = HomeRenderer.sections(now, LocalHome(collectionId = "test-one"))
        val two = HomeRenderer.sections(now, LocalHome(collectionId = "test-two"))
        // A scoped Home (a Focus) leads with its scope header.
        assertEquals(listOf("tabs", "in-focus", "needs", "now", "arriving", "todo", "apps", "setup", "coming", "updates", "focus", "pages", "pinned", "shortcuts", "reading", "routines", "capture"), one.map { it.id })
        assertTrue(one.zip(two).all { (a, b) -> a.id == b.id && a.fingerprint != b.fingerprint })
        val body = one.drop(1)
        assertEquals(setOf("setup", "shortcuts", "reading", "routines", "capture"), body.filter { it.more }.map { it.id }.toSet())
    }

    @Test fun anOldConfirmationUsesTheActualDepartureWindowAndNeverRidesToTheDestination() {
        val message = EmailMessage("INBOX", 99L, "test@example.test", subject = "[Test] TST → FAK", date = at - 45 * 86400000L,
            text = "[Test] 2026-12-07T00:00:00Z")
        val item = ContextBuilder.mail("test-account", message)
        assertEquals("TST", item.origin); assertEquals("FAK", item.place)
        val decisions = mapOf(item.id to decisionFixture(item, kind = "flight", trip = true))
        val prep = HomeFloor.compose(listOf(item), skills, now, decisions = decisions, installed = { true })
        assertEquals("trip-prep", prep.skills.single().skill.id)
        val flight = HomeFloor.compose(listOf(item), skills, now.plusDays(1), decisions = decisions, installed = { true })
        assertEquals("flight", flight.skills.single().skill.id)
        val ride = flight.skills.single().skill.show.actions.single { it.tool == "ride" }
        assertEquals("TST", CardActions.skillDestination(ride, item, UiConfig()))
    }

}
