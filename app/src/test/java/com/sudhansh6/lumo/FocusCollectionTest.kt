package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime

class FocusCollectionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = ZonedDateTime.of(2026, 11, 19, 12, 0, 0, 0, ZoneOffset.UTC)
    private val today = now.toLocalDate()
    private val place = FocusPlace("Pebble Lake", listOf("Aster Ridge", "Glass Slope", "Silver Trailhead"), 0.0, 0.0, 120)
    private val focus = Focus("fixture-collection", "[Test] Pebble Lake trip", 0L)
    private val terms = FocusCollection.expand(focus.title, listOf(place))
    private val dates = FocusDates(today.plusDays(5), today.plusDays(8))
    private fun item(id: String, kind: FocusKind, title: String, body: String = "", similarity: Float = 0f, day: LocalDate? = null) =
        FocusItem(id, kind, title, body, semantic = similarity, day = day)

    @Test fun localProfileLearnsFromRelatedEvidenceAndRespectsEdits() {
        val base = FocusSources.terms(focus.title)
        val local = FocusProfiles.local(focus.title, base)
        assertEquals(FocusProfileKind.PROJECT, local.kind)
        assertEquals(listOf("pebble", "lake"), base.words)
        val row = item("anchor", FocusKind.STAY, "[Test] Pebble Lake reservation", "Destination: Glass Slope").copy(score = .9f)
        val expanded = FocusProfiles.expandFromEvidence(local, listOf(row))
        assertTrue("glass slope" in expanded.terms(base).aliases)
        assertEquals(listOf("glass slope"), expanded.sharedAliases(base))
        val proposed = local.copy(entities = listOf("Glass Slope"))
        assertTrue(proposed.sharedAliases(base).isEmpty())
        val note = item("plain", FocusKind.NOTE, "Glass Slope", similarity = .99f)
        assertNull(FocusCollection.score(note, proposed.terms(base), null, FocusFeedback()))
        assertNotNull(FocusCollection.score(note, expanded.terms(base), null, FocusFeedback()))
        assertEquals(local, FocusProfiles.expandFromEvidence(local, listOf(row.copy(score = .5f))))
        val edited = requireNotNull(expanded.copy(includes = expanded.includes + "flights").editedFrom("Silver Trailhead, flights"))
        assertEquals(listOf("Silver Trailhead"), edited.entities)
        assertEquals(listOf("flights"), edited.includes)
        assertEquals(edited, FocusProfiles.expandFromEvidence(edited, listOf(row)))
        assertEquals(listOf("silver trailhead"), edited.sharedAliases(base))
        assertTrue(requireNotNull(FocusCollection.score(item("include", FocusKind.PAGE, "Silver Trailhead"), edited.terms(base), null, FocusFeedback())).score >= FocusCollection.MATCH)
        assertNull(FocusCollection.score(item("junk", FocusKind.PAGE, "[Test] Pebblestone marker"), terms, null, FocusFeedback()))
    }

    @Test fun lexicalAndSemanticScoresRespectTheTwoThresholds() {
        val rows = listOf(item("exact", FocusKind.PAGE, "[Test] Pebble Lake itinerary"),
            item("stay", FocusKind.STAY, "[Test] Glass Slope hotel booking"),
            item("plain", FocusKind.NOTE, "[Test] Aster Ridge reading"),
            item("semantic", FocusKind.NOTE, "[Test] a river overlook", similarity = .83f),
            item("tentative", FocusKind.MESSAGE, "[Test] saved link", similarity = .58f),
            item("unrelated", FocusKind.NOTE, "[Test] Chemistry homework", similarity = .38f))
        val ranked = FocusCollection.rank(rows, terms, null, FocusFeedback())
        assertEquals(setOf("exact", "stay"), ranked.filter { it.score >= FocusCollection.MATCH }.map { it.id }.toSet())
        assertEquals(setOf("plain"), ranked.filter { it.score in FocusCollection.MAYBE..<FocusCollection.MATCH }.map { it.id }.toSet())
        val noise = terms.copy(aliases = terms.aliases + listOf("lake", "hotel", "travel plans"))
        for (row in listOf(item("one", FocusKind.NOTE, "Lake", similarity = .99f),
            item("split", FocusKind.PAGE, "Pebble", "Lake", similarity = .99f),
            item("other", FocusKind.STAY, "Hotel booking", "Travel plans", .99f, dates.start))) {
            assertNull(FocusCollection.score(row, noise, dates, FocusFeedback(weights = mapOf("lake" to 3, "hotel" to 3))))
            assertEquals(1f, FocusCollection.score(row, noise, dates, FocusFeedback(kept = setOf(row.id)))?.score)
            assertNull(FocusCollection.score(row, noise, dates, FocusFeedback(kept = setOf(row.id), removed = setOf(row.id))))
        }
        val dinner = FocusSources.terms("Dinner with Asha") // Existing Home focus; keep connecting words inside its title.
        assertTrue(requireNotNull(FocusCollection.score(item("direct", FocusKind.PLAN, "Dinner with Asha"), dinner, null, FocusFeedback())).score >= FocusCollection.MATCH)
        val timed = rows[2].copy(day = dates.start)
        assertTrue(requireNotNull(FocusCollection.score(timed, terms, dates, FocusFeedback())).score >= .6f)
    }

    @Test fun scoresDateAndGpsTogetherAndRejectsOutOfRangeOrDistantPhotos() {
        fun shot(id: String, day: LocalDate, lat: Double?, lon: Double?) = item(id, FocusKind.PHOTO, "[Test] Photo", day = day).copy(latitude = lat, longitude = lon)
        val rows = listOf(shot("near", dates.start, 0.02, 0.03), shot("unknown", dates.start, null, null),
            shot("distant", dates.start, 10.0, 10.0), shot("different-day", dates.start.minusDays(1), 0.02, 0.03))
        val model = FocusSources.project(focus, terms, FocusFeedback(), dates, rows)
        assertEquals(listOf("near"), model.items.map { it.id })
        assertTrue(model.maybe.isEmpty())
        val photos = requireNotNull(FocusProfiles.local(focus.title, terms).editedFrom("photos"))
        val requested = FocusSources.project(focus, terms, FocusFeedback(profile = photos), dates, rows)
        assertEquals(listOf("unknown"), requested.maybe.map { it.id })
        assertEquals(1f, FocusCollection.score(rows[2], terms, null, FocusFeedback(kept = setOf("distant")))?.score)
    }

    @Test fun parsesTypedBookingsAndDoesNotInventADeparture() {
        assertEquals(FocusKind.FLIGHT, FocusCollection.classify(FocusKind.MESSAGE, "flight"))
        assertEquals(FocusKind.STAY, FocusCollection.classify(FocusKind.MESSAGE, "stay"))
        assertEquals(FocusKind.CAR, FocusCollection.classify(FocusKind.MESSAGE, "car"))
        assertEquals(FocusKind.RESERVATION, FocusCollection.classify(FocusKind.MESSAGE, "reservation"))
        assertEquals(FocusKind.MESSAGE, FocusCollection.classify(FocusKind.MESSAGE, null))
        val base = item("flight", FocusKind.FLIGHT, "[Test] Pebble Lake flight", "Confirmed for 2026-11-24")
        assertNull(FocusCollection.dated(base, ZoneOffset.UTC).departure)
        val ticket = FocusCollection.dated(base.copy(text = "Departure 2026-11-24 09:30 -07:00"), ZoneOffset.UTC).copy(score = .9f)
        assertEquals(ZonedDateTime.parse("2026-11-24T16:30Z").toInstant().toEpochMilli(), ticket.departure)
        assertEquals(FocusDates(dates.start, dates.start), FocusCollection.range(focus.title, listOf(ticket), now))
    }

    @Test fun liveAttachNeedsDistinctNewStrongSourceItemAndInitialGatherIsQuiet() {
        val first = item("one", FocusKind.PAGE, "[Test] Pebble Lake route")
        val booking = item("two", FocusKind.STAY, "[Test] Glass Slope hotel booking")
        val tentative = item("three", FocusKind.MESSAGE, "[Test] Aster Ridge weekend")
        val prior = FocusSources.project(focus, terms, FocusFeedback(), null, listOf(first))
        val next = FocusSources.project(focus, terms, FocusFeedback(), null, listOf(first, booking, tentative))
        assertTrue(FocusCollection.attached(prior, next.items, true))
        assertFalse(FocusCollection.attached(null, next.items, true))
        assertFalse(FocusCollection.attached(prior.copy(gathering = true), next.items, true))
        assertFalse(FocusCollection.attached(prior, next.items, false))
        assertFalse(FocusCollection.attached(next, next.items, true))
        val maybeOnly = FocusSources.project(focus, terms, FocusFeedback(), null, listOf(first, tentative))
        assertFalse(FocusCollection.attached(prior, maybeOnly.items, true))
    }

    @Test fun keepAndRemoveShiftFutureRankingAndSurviveRename() {
        val tentative = item("stay", FocusKind.NOTE, "[Test] Glass Slope trailheads")
        val related = item("next", FocusKind.NOTE, "[Test] Glass Slope trailheads index")
        val extra = item("third", FocusKind.NOTE, "[Test] Glass Slope trailheads tips")
        val empty = FocusFeedback(todos = listOf(FocusTodo("own:test", "[Test] Pack water")))
        val kept = FocusCollection.vote(empty, tentative, terms, true)
        assertEquals(1f, FocusCollection.score(tentative, terms, null, kept)?.score)
        assertTrue(requireNotNull(FocusCollection.score(related, terms, null, kept)).score > .49f)
        val learned = FocusCollection.vote(kept, related, terms, true)
        assertTrue(requireNotNull(FocusCollection.score(extra, terms, null, learned)).score >= .60f)
        val rejected = FocusCollection.vote(learned, tentative, terms, false)
        assertNull(FocusCollection.score(tentative, terms, null, rejected))
        assertEquals(empty, FocusCollection.vote(empty, tentative, terms, true).copy(kept = emptySet(), weights = emptyMap()))
        val root = tmp.newFolder()
        FocusFiles.write(root, focus, rejected)
        val renamed = focus.copy(title = "[Test] New trip title")
        assertEquals(rejected, FocusFiles.read(root, renamed))
        FocusFiles.ensure(root, renamed, rejected)
        val files = File(root, "mind/focus").listFiles().orEmpty()
        assertEquals(1, files.size)
        assertTrue(files.single().readText().contains("## Learned terms"))
        assertTrue(files.single().readText().contains("[Test] Pack water"))
        assertFalse(files.single().readText().contains(tentative.title))
        FocusFiles.prune(root, emptyList())
        assertTrue(File(root, "mind/focus").listFiles().orEmpty().isEmpty())
    }

    @Test fun relatedHubBookingsCanAnchorDatesWithoutAnExactTitleMatch() {
        fun reservation(id: String, title: String, kind: FocusKind, day: LocalDate) =
            item(id, kind, title).copy(start = day.atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli())
        val rows = listOf(reservation("air", "[Test] Silver Trailhead flight confirmed", FocusKind.FLIGHT, dates.start),
            reservation("stay", "[Test] Glass Slope hotel booked", FocusKind.STAY, dates.end),
            reservation("later", "[Test] Aster Ridge hotel booked", FocusKind.STAY, dates.end.plusDays(24)))
        val firstPass = FocusCollection.rank(rows, terms, null, FocusFeedback())
        assertEquals(dates, FocusCollection.range(focus.title, firstPass, now))
        assertEquals(listOf("later"), FocusCollection.rank(rows, terms, dates, FocusFeedback()).filter { it.score < .6f }.map { it.id })
    }

    @Test fun localFocusQueryAndResultsAreNotFedIntoLaterCloudTurns() {
        val query = AskTurn(10, AskRole.USER, "[Test] Focus request", directlySubmitted = true, localOnly = true)
        val booking = AskTurn(11, AskRole.LUMO, "[Test] Private booking", localOnly = true)
        val later = AskTurn(12, AskRole.USER, "[Test] Unrelated request", directlySubmitted = true)
        assertEquals(listOf(later), AskProtocol.cloudUserTurns(listOf(query, booking, later)))
        assertTrue(AskProtocol.cloudUserTurns(listOf(later, query)).isEmpty())
    }

    @Test fun tasksAndSharedToolAreLocalAndUseTheCollection() {
        val page = item("page", FocusKind.PAGE, "[Test] Pebble Lake plan", "- [ ] [Test] download maps\n- [x] [Test] bring hat")
        val model = FocusSources.project(focus, terms, FocusFeedback(todos = listOf(FocusTodo("own:1", "[Test] Pack water"))), dates, listOf(page))
        assertEquals(3, model.items.count { it.kind == FocusKind.TODO })
        assertEquals(1, model.items.count { it.done })
        assertEquals(focus.title, FocusTool.name("focus_items(\"${focus.title}\")"))
        assertEquals(focus.title, FocusTool.name("What's in my ${focus.title} focus?"))
        assertTrue(FocusTool.render(model).contains("Page: [Test] Pebble Lake plan"))
        assertTrue(FocusRuntime.summary(model, now).line.contains("5 days to go"))
        assertTrue(FocusTool.explicit("Show me my [Test] Lake focus"))
    }

    @Test fun overlappingFocusCanCombineWithoutInventingTripsOrLosingUserTasks() {
        val profile = FocusProfiles.local(focus.title, FocusSources.terms(focus.title)).copy(kind = FocusProfileKind.TRIP)
        val left = FocusModel(focus, dates = dates, profile = profile)
        val right = FocusModel(focus.copy(id = "second", title = "[Test] Pebble Lake vacation"), dates = dates.copy(start = dates.start.plusDays(1)),
            profile = profile.copy(entities = profile.entities + "Glass Slope"))
        assertTrue(FocusProfiles.sameIntent(left.focus.title, right.focus.title))
        assertTrue(FocusProfiles.related(left, right))
        assertFalse(FocusProfiles.related(left, right.copy(dates = FocusDates(dates.end.plusDays(3), dates.end.plusDays(4)))))
        val one = FocusTodo("own:left", "[Test] Pack water", done = true)
        val two = FocusTodo("own:right", "[Test] Check trail opening")
        val merged = FocusProfiles.merge(FocusFeedback(todos = listOf(one)), FocusFeedback(todos = listOf(two)), left, right)
        assertEquals(listOf(one, two), merged.todos)
        assertEquals(dates, merged.profile?.dates())
        assertTrue("Glass Slope" in merged.profile?.entities.orEmpty())
        assertFalse(checkNotNull(FocusRules.togglePin(listOf(focus), focus.id)).single().pinned)
    }

    @Test fun gapsRespectMissingEvidenceAndCheckoutDay() {
        val profile = FocusProfiles.local(focus.title, terms).copy(kind = FocusProfileKind.TRIP, start = dates.start.toString(), end = dates.end.toString())
        val departure = item("out", FocusKind.FLIGHT, "[Test] Outbound flight", day = dates.start)
        val checkout = dates.start.plusDays(1)
        val hotel = FocusCollection.dated(item("hotel", FocusKind.STAY, "[Test] Confirmed stay", "${dates.start} to $checkout"), ZoneOffset.UTC)
        val gaps = FocusProfiles.gaps(profile, dates, listOf(departure, hotel), ZoneOffset.UTC)
        assertTrue(gaps.contains("No return flight found"))
        assertTrue(gaps.any { it.startsWith("No hotel found for") && checkout.dayOfMonth.toString() in it })
        assertFalse(FocusProfiles.gaps(profile, dates, listOf(departure, hotel.copy(end = null)), ZoneOffset.UTC).any { it.startsWith("No hotel") })
        assertTrue(FocusProfiles.gaps(profile.copy(start = null, end = null), dates, emptyList(), ZoneOffset.UTC).isEmpty())
    }

    @Test fun vettedEmailIsLocalAndBulkUnknownOrPromotionsCannotBecomeEvidence() {
        val mail = EmailMessage("inbox", 9L, "fixture@example.test", subject = "[Test] Pebble Lake flight confirmation", date = 100L,
            text = "[Test] Departure 2026-11-24 09:30 Z")
        val travel = "flight"
        val booking = checkNotNull(FocusEvidence.mail("test-account", mail, travel, ZoneOffset.UTC))
        assertEquals(FocusKind.FLIGHT, booking.kind)
        assertEquals("email", booking.source)
        assertNull(FocusEvidence.mail("test-account", mail, null, ZoneOffset.UTC))
        assertNull(FocusEvidence.mail("test-account", mail.copy(text = "[Test] Weekly digest. Unsubscribe here."), null, ZoneOffset.UTC))
        assertNull(FocusEvidence.mail("test-account", mail.copy(folder = "CATEGORY_PROMOTIONS"), travel, ZoneOffset.UTC))
        assertNull(FocusEvidence.mail("test-account", mail.copy(subject = "[Test] Your verification code", text = "Your verification code is 771562"), travel, ZoneOffset.UTC))
    }

    @Test fun cloudProfileCannotSupplyBookingsOrOverrideDates() {
        val local = FocusProfiles.local(focus.title, terms).copy(start = dates.start.toString())
        val merged = FocusCloud.mergeReply(local, """{"kind":"project","start":"2027-03-04","entities":["Glass Slope","https://example.test"],"includes":["maps"]}""")
        assertEquals(FocusProfileKind.PROJECT, merged.kind)
        assertEquals(local.start, merged.start)
        assertTrue("Glass Slope" in merged.entities)
        assertFalse(merged.entities.any { "https:" in it })
        assertEquals(local, FocusCloud.mergeReply(local, "not a profile"))
    }

    @Test fun sourcesDoNotTurnMailAdsOrUnclassifiedMessagesIntoBookings() {
        val travel = LumoNotificationItem("test", "test.air", "[Test] Air", "Flight AA 345 confirmed [Test]",
            "Departure 2026-11-24 09:30 -07:00", now.toInstant().toEpochMilli(), canReply = false, canOpen = true,
            classification = NotificationClassification(NotificationMeaningKind.TRAVEL, .92f))
        val decision = decisionFixture(ContextBuilder.notification(travel), kind = "flight")
        assertEquals(FocusKind.FLIGHT, FocusSources.travelNotice(travel, ZoneOffset.UTC, decision)?.kind)
        assertNotNull(FocusSources.travelNotice(travel.copy(category = "email"), ZoneOffset.UTC, decision))
        assertNull(FocusSources.travelNotice(travel.copy(category = "promo"), ZoneOffset.UTC, decision))
        assertNull(FocusSources.travelNotice(travel, ZoneOffset.UTC, decision.copy(answers = decision.answers.mapValues { (_, answer) -> answer.copy(confidence = .69) })))
        val message = SearchHit("message:test", travel.title, travel.text, "sms", "content://sms/1")
        assertEquals(FocusKind.MESSAGE, FocusSources.indexedItem(message)?.kind)
        assertNull(FocusSources.indexedItem(message.copy(source = "notification")))
        assertNull(FocusSources.indexedItem(message.copy(source = "context", id = "message:web:gmail:test")))
        assertNull(FocusSources.indexedItem(message.copy(source = "web", path = "https://web.whatsapp.com.test/")))
        assertNull(FocusSources.indexedItem(message.copy(source = "web", path = "https://web.whatsapp.com/"))) // A cached URL is not a grant.
    }
}
