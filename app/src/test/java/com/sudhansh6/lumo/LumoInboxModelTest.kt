package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Lumo Inbox (docs/design/NOTIFICATION_CENTER.md): classification, per-person merge, one-thing collapse, the sentence. */
class LumoInboxModelTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 11, 19)
    private val noon = day.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val min = 60_000L

    private fun item(
        key: String,
        pkg: String,
        title: String = key,
        text: String = "",
        at: Long = noon - min,
        app: String = pkg.substringAfterLast('.').replaceFirstChar(Char::uppercase),
        category: String? = null,
        importance: Int = 3,
        ongoing: Boolean = false,
        canReply: Boolean = false,
        sender: String? = null,
        conversation: String? = null,
        hasPeople: Boolean = false,
        progress: Pair<Int, Int>? = null,
        media: Boolean = false,
        actions: List<String> = emptyList()
    ) = LumoNotificationItem(
        key = key, packageName = pkg, app = app, title = title, text = text, postTime = at, canReply = canReply,
        ongoing = ongoing, category = category, importance = importance, hasPeople = hasPeople,
        sender = sender, conversation = conversation, actions = actions, media = media,
        progress = progress?.first ?: 0, progressMax = progress?.second ?: 0
    )

    private val asha = item("wa1", "com.whatsapp", title = "Asha", text = "Are we on for 7?", category = "msg", sender = "Asha", canReply = true, actions = listOf("Mark as read"))
    private val ride = item("uber", "com.ubercab", title = "Your driver is 4 min away", text = "Ramesh \u00b7 White Dzire \u00b7 KA 01 AB 1234", app = "Uber", ongoing = true)
    private val download = item("dl", "com.android.chrome", title = "report.pdf", text = "Downloading", category = "progress", importance = 2, ongoing = true, progress = 42 to 100)
    private val otp = item("otp", "com.hdfc", title = "HDFC Bank", text = "482913 is your OTP for login. Do not share it.")
    private val linkedin = listOf(
        item("li1", "com.linkedin.android", title = "Priya viewed your profile", app = "LinkedIn", at = noon - 3 * min),
        item("li2", "com.linkedin.android", title = "5 new jobs for you", app = "LinkedIn", at = noon - 2 * min)
    )
    private val promo = item("promo", "com.myntra.android", title = "Flat 60% off", category = "promo", importance = 2)

    private val skills = skillFixtures()
    private fun recorded(item: LumoNotificationItem): Decision {
        val base = decisionFixture(ContextBuilder.notification(item))
        val extra = skills.flatMap { it.ask.entries }.filter { (key, _) ->
            key == "in_motion" && item.packageName == "com.ubercab" || key == "matters" && item.key in setOf("li1", "li2", "g1", "g2")
        }.associate { (_, question) -> SkillEngine.questionKey(question) to Answer(noul = .99, confidence = .99) }
        return base.copy(answers = base.answers + extra)
    }
    private fun kind(i: LumoNotificationItem, rules: InboxRules = InboxRules(), contact: InboxPerson? = null) =
        InboxModel.kind(i, noon, rules, contact, skills = skills, decisions = mapOf(i.key to recorded(i)))
    private fun build(items: List<LumoNotificationItem>, now: Long, rules: InboxRules = InboxRules(),
                      contacts: (LumoNotificationItem) -> InboxPerson? = { null }, history: Map<String, List<TimelineStep>> = emptyMap()) =
        InboxModel.build(items, now, rules, contacts, history, skills = skills, decisions = items.associate { it.key to recorded(it) })

    // ---- classification ----

    @Test
    fun classifiesEachSectionFromAndroidSignals() {
        assertEquals(InboxKind.NEEDS, kind(asha))
        assertEquals(InboxKind.NEEDS, kind(item("mc", "com.samsung.android.dialer", title = "Missed call", text = "Ravi", category = "missed_call")))
        assertEquals(InboxKind.HELD, kind(item("rem", "com.google.android.calendar", title = "Standup in 10 min", category = "reminder")))
        assertEquals(InboxKind.MOTION, kind(ride))
        // A quiet download belongs in System, not an attention slot.
        assertEquals(InboxKind.HELD, kind(download))
        assertEquals(InboxKind.MOTION, kind(item("media", "com.spotify.music", title = "Song", text = "Artist", media = true, ongoing = true, category = "transport")))
        assertEquals(InboxKind.CODE, kind(otp))
        assertEquals(InboxKind.DIGEST, kind(linkedin[0]))
        assertEquals(InboxKind.HELD, kind(promo))
        // The user muted this chat: held, not Needs you.
        assertEquals(InboxKind.HELD, kind(asha.copy(importance = 2)))
        // A foreground-service notification ("Syncing…") isn't news.
        assertEquals(InboxKind.HELD, kind(item("svc", "com.sync", title = "Syncing", ongoing = true)))
    }

    @Test
    fun codesHideAfterTenMinutesAndAContactsMessageIsNeverACode() {
        assertEquals("482913", InboxModel.code(otp))
        assertEquals("553201", InboxModel.code(item("g", "com.google", title = "Google", text = "Your verification code is 553201")))
        assertEquals(InboxKind.HELD, kind(otp.copy(postTime = noon - 11 * min)))
        val friend = item("sms", "com.samsung.android.messaging", title = "Mom", text = "The wifi password is 40961234", sender = "Mom")
        assertEquals(InboxKind.NEEDS, kind(friend, contact = InboxPerson("7", "Mom")))
        assertNull(InboxModel.code(item("alert", "com.bank", title = "New sign-in to your account", text = "From Chrome on Mac")))
    }

    @Test
    fun aPersonMentioningADeliveryIsAPersonAndPromosAreNeverFlights() {
        assertEquals(InboxKind.NEEDS, kind(item("m", "com.whatsapp", title = "Ravi", text = "Your parcel is out for delivery btw", sender = "Ravi")))
        assertEquals(InboxKind.HELD, kind(item("fare", "com.goindigo", title = "Fly BLR to DEL from \u20b92,999", text = "Book your flight", category = "promo", importance = 2)))
        // "UPI to SBI" looks like a route to the typed-card parser; with no flight words it stays a digest line.
        assertEquals(InboxKind.HELD, kind(item("upi", "com.phonepe", title = "Paid \u20b9500", text = "Sent via UPI to SBI account")))
    }

    @Test
    fun teachingQuietsHidesAndAlwaysShows() {
        val quiet = InboxRules().with(TeachRule(TeachAction.QUIET_APP, "com.linkedin.android", "LinkedIn"))
        assertEquals(InboxKind.HELD, kind(linkedin[0], quiet))
        val never = quiet.with(TeachRule(TeachAction.NEVER_APP, "com.linkedin.android", "LinkedIn"))
        assertEquals(InboxKind.HIDDEN, kind(linkedin[0], never))
        // One standing rule per app: Never replaced Quiet.
        assertEquals(setOf("com.linkedin.android"), never.neverApps)
        assertTrue(never.quietApps.isEmpty())
        val always = InboxRules().with(TeachRule(TeachAction.ALWAYS_APP, "com.myntra.android", "Myntra"))
        assertEquals(InboxKind.HELD, kind(promo, always))
        val person = InboxRules().with(TeachRule(TeachAction.ALWAYS_PERSON, "asha", "Asha"))
        assertEquals(InboxKind.HELD, kind(asha.copy(importance = 2), person))
    }

    @Test
    fun twoFromOneAppAreOneLineWithACount() {
        // Q25 (SHELL-6): two price alerts from Gmail are one Digest line with both inside, newest first.
        val a = item("g1", "com.google.android.gm", title = "Amazon", text = "Price alert", app = "Gmail", category = "email", at = noon - 9 * min)
        val b = item("g2", "com.google.android.gm", title = "Flipkart", text = "Your weekly picks", app = "Gmail", category = "email", at = noon - 4 * min)
        val line = build(listOf(a, b), noon).digest.single()
        assertEquals(listOf("g2", "g1"), line.items.map { it.key })
        assertEquals("g2", line.latest.key)
    }

    @Test
    fun mailAndAttachedPeopleAreNotPeopleOrTypedCards() {
        // The user's "10 people need you": Gmail attaches each newsletter's sender as a Person.
        val newsletter = item("n1", "com.google.android.gm", title = "The Hustle", text = "Today's top stories", app = "Gmail", category = "email", hasPeople = true)
        assertEquals(InboxKind.HELD, kind(newsletter))
        // "Your package has shipped" in an unrelated email is not your package.
        val receipt = item("n2", "com.google.android.gm", title = "Store", text = "Your package has shipped.", app = "Gmail", hasPeople = true)
        assertNull(InboxModel.motionKind(receipt))
        assertEquals(InboxKind.HELD, kind(receipt))
        // A known contact's email is still that person.
        assertEquals(InboxKind.NEEDS, kind(newsletter.copy(title = "Mom"), contact = InboxPerson("42", "Mom")))
        // A social app's attached Person alone ("Priya viewed your profile") is a Digest line.
        assertEquals(InboxKind.DIGEST, kind(linkedin[0].copy(hasPeople = true)))
    }

    @Test
    fun theSentenceCountsOnlyConfidentItems() {
        val signIn = item("login", "test.bank", title = "[Test] New sign-in", text = "[Test] From a browser")
        val shipped = item("pkg", "test.carrier", title = "[Test] Shipped", text = "[Test] Your parcel has shipped")
        val inbox = build(listOf(signIn, shipped, asha), noon)
        assertEquals(1, inbox.needs.size)
        assertTrue(inbox.needs.single().confident)
        assertTrue(inbox.motion.isEmpty())
        assertTrue(build(listOf(signIn), noon).needs.isEmpty())
        assertTrue(build(listOf(otp), noon).codes.single().confident)
    }

    @Test
    fun rowActionsAreOnePillAndAnOverflow() {
        val mail = item("wa9", "com.whatsapp", title = "Asha", text = "See you", sender = "Asha", canReply = true, actions = listOf("Reply", "Archive", "Mark as read"))
        val row = build(listOf(mail), noon).needs.single()
        val a = InboxModel.actionsFor(row)
        assertEquals(RowAction.Reply, a.primary)
        assertEquals(listOf(RowAction.Done, RowAction.App("Archive"), RowAction.App("Mark as read"), RowAction.Snooze), a.more)
        // No RemoteInput: the app's first action leads; with no actions at all, Done does.
        val noReply = build(listOf(mail.copy(canReply = false)), noon).needs.single()
        assertEquals(RowAction.App("Archive"), InboxModel.actionsFor(noReply).primary)
        val bare = build(listOf(mail.copy(canReply = false, actions = emptyList())), noon).needs.single()
        assertEquals(RowActions(RowAction.Done, listOf(RowAction.Snooze)), InboxModel.actionsFor(bare))
        val call = build(listOf(item("mc", "com.samsung.android.dialer", title = "Missed call", text = "Ravi", category = "missed_call")), noon).needs.single()
        assertEquals(RowAction.CallBack, InboxModel.actionsFor(call).primary)
        // Media: play/pause leads; an ongoing card can't be cleared, so no Done/Snooze behind "⋯".
        val song = item("sp", "com.spotify.music", title = "Song", media = true, ongoing = true, actions = listOf("Previous", "Pause", "Next"))
        val media = InboxModel.actionsFor(build(listOf(song), noon).motion.single())
        assertEquals(RowActions(RowAction.App("Pause"), listOf(RowAction.App("Previous"), RowAction.App("Next"))), media)
        assertEquals(RowActions(null, emptyList()), InboxModel.actionsFor(build(listOf(ride), noon).motion.single()))
    }

    // ---- per-person merge ----

    @Test
    fun aContactsMessagesAcrossAppsMergeIntoOneRow() {
        val sms = item("sms1", "com.samsung.android.messaging", title = "Mom", text = "Call me when free", sender = "Mom", at = noon - 5 * min, canReply = true)
        val wa = item("wa2", "com.whatsapp", title = "Mom", text = "Did you eat?", sender = "Mom", at = noon - 2 * min)
        val mail = item("gm", "com.google.android.gm", title = "Mom", text = "Photos from Sunday", category = "email", at = noon - 9 * min)
        val mom = InboxPerson("42", "Mom", "+91 98450 00000")
        val inbox = build(listOf(sms, wa, mail), noon, contacts = { mom })
        assertEquals(1, inbox.needs.size)
        val row = inbox.needs.single()
        assertEquals("Mom", row.name)
        assertEquals("Did you eat?", row.message)
        assertEquals(listOf("com.whatsapp", "com.samsung.android.messaging", "com.google.android.gm"), row.badges)
        // The visible message has no RemoteInput. An older SMS cannot silently become its reply route.
        assertNull(row.replyTo)
        assertFalse(InboxModel.actionsFor(row).primary == RowAction.Reply)
    }

    @Test
    fun whenUnsureRowsStaySeparate() {
        val sms = item("sms1", "com.samsung.android.messaging", title = "Rahul", sender = "Rahul")
        val wa = item("wa2", "com.whatsapp", title = "Rahul", sender = "Rahul")
        val group = item("g1", "com.whatsapp", title = "Family", text = "Dinner at 8", sender = "Rahul", conversation = "Family")
        val inbox = build(listOf(sms, wa, group), noon)
        assertEquals(3, inbox.needs.size)
        assertEquals("Rahul: Dinner at 8", inbox.needs.first { it.name == "Family" }.message)
        // An email from someone who isn't a contact is not a person: it's a digest line.
        assertEquals(InboxKind.HELD, kind(item("news", "com.google.android.gm", title = "Weekly digest", category = "email")))
    }

    @Test
    fun missedCallsCountAndOfferCallBack() {
        val calls = listOf(
            item("mc1", "com.samsung.android.dialer", title = "Missed call", text = "Mom", category = "missed_call", at = noon - 9 * min),
            item("mc2", "com.samsung.android.dialer", title = "Mom", text = "2 missed calls", category = "missed_call", at = noon - 2 * min)
        )
        val row = build(calls, noon, contacts = { InboxPerson("42", "Mom", "+91 98450 00000") }).needs.single()
        assertEquals(3, row.missedCalls)
        assertEquals("Missed call \u00b7 3\u00d7", row.message)
        assertEquals("+91 98450 00000", row.phone)
        assertEquals("Ravi", InboxModel.senderOf(item("mc", "com.dialer", title = "Missed call", text = "Ravi", sender = "Ravi", category = "missed_call")))
    }

    // ---- in motion: one thing, one card ----

    @Test
    fun aNotificationUpdatedInPlaceKeepsItsEarlierSteps() {
        val first = ride.copy(key = "trip", title = "Driver assigned", postTime = noon - 60 * min)
        val later = first.copy(title = "Driver at pickup", postTime = noon - 5 * min)
        val history = InboxModel.advance(InboxModel.advance(emptyMap(), listOf(first)), listOf(later))
        assertEquals(listOf("Driver assigned", "Driver at pickup"), history.getValue("trip").map { it.label })
        val card = build(listOf(later), noon, history = history).motion.single()
        assertEquals(2, card.timeline.size)
        // A ride's countdown is the same step refreshed, not a new one; gone notifications are forgotten.
        val r1 = InboxModel.advance(emptyMap(), listOf(ride))
        val r2 = InboxModel.advance(r1, listOf(ride.copy(title = "Your driver is 3 min away")))
        assertEquals(listOf("Your driver is 3 min away"), r2.getValue("uber").map { it.label })
        assertTrue(InboxModel.advance(r2, emptyList()).isEmpty())
    }

    @Test
    fun liveCardsShowOnlyWhatTheNotificationSays() {
        val inbox = build(listOf(ride, download), noon)
        val rideCard = inbox.motion.first { it.kind == MotionKind.RIDE }
        assertEquals("Uber", rideCard.title)
        assertEquals(listOf("4 min away", "KA 01 AB 1234"), rideCard.facts)
        assertNull(rideCard.progress)
        assertFalse(inbox.motion.any { it.kind == MotionKind.PROGRESS })
        assertEquals(listOf(download.key), inbox.held.flatMap { it.items }.map { it.key })
    }

    // ---- the sentence ----

    @Test
    fun theSentenceSummarisesAndPointsAtSections() {
        val wa = item("wa3", "com.whatsapp", title = "Dev", text = "PR is up", sender = "Dev", category = "msg")
        val inbox = build(listOf(asha, wa, ride, otp) + linkedin + promo, noon)
        val phrases = InboxModel.sentence(inbox)
        assertEquals(listOf("2 people", "your ride", "a code", "2 updates"), phrases.map { it.bold })
        assertEquals(" is 4 min away", phrases[1].tail)
        assertEquals(" from LinkedIn", phrases[3].tail)
        assertEquals(listOf(InboxSection.NEEDS, InboxSection.MOTION, InboxSection.CODES, InboxSection.DIGEST), phrases.map { it.target })
        // One person by name; held is counted when there's room.
        val one = InboxModel.sentence(build(listOf(asha, promo), noon))
        assertEquals(listOf("Asha" to " needs you", "1 update" to " held"), one.map { it.bold to it.tail })
    }

    @Test
    fun sentenceSeparatorsOnlySitBetweenPhrasesOnALine() {
        // Q37: 3 phrases of 150 px, " · " is 20 px, a 340 px line: two fit (150+20+150), the third starts bare.
        assertEquals(listOf(listOf(0, 1), listOf(2)), InboxModel.sentenceLines(listOf(150, 150, 150), 20, 340))
        // Exactly full still fits; one px over wraps; a phrase wider than the line gets its own line.
        assertEquals(listOf(listOf(0, 1)), InboxModel.sentenceLines(listOf(160, 160), 20, 340))
        assertEquals(listOf(listOf(0), listOf(1)), InboxModel.sentenceLines(listOf(161, 160), 20, 340))
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), InboxModel.sentenceLines(listOf(100, 400, 100), 20, 340))
        assertTrue(InboxModel.sentenceLines(emptyList(), 20, 340).isEmpty())
    }

    @Test
    fun emptyAndHeldOnlyHaveNoCountOrCalendarSummary() {
        val held = build(listOf(promo), noon)
        assertFalse(held.isEmpty)
        assertEquals(1, held.heldCount)
        assertTrue(InboxModel.sentence(held).isEmpty())
        assertTrue(InboxModel.sentence(build(emptyList(), noon)).isEmpty())
    }

    // ---- teach storage, learned quieting, snooze ----

    @Test
    fun rulesRoundTripThroughPreferencesMarkdown() {
        val rules = InboxRules()
            .with(TeachRule(TeachAction.ALWAYS_PERSON, "asha", "Asha"))
            .with(TeachRule(TeachAction.QUIET_APP, "com.linkedin.android", "LinkedIn"))
        val markdown = rules.toMarkdown()
        assertTrue(markdown.contains("- Quiet app: LinkedIn (com.linkedin.android)"))
        assertEquals(rules, InboxRules.parse(markdown))
        assertEquals(InboxRules(), InboxRules.parse("# Notification preferences\n\nfree text the user wrote\n"))
        assertEquals(1, rules.without(TeachRule(TeachAction.ALWAYS_PERSON, "asha", "Asha")).rules.size)
    }

    @Test
    fun learnedQuietingSuggestsOnceAfterFiveClearsWithoutOpening() {
        var learning = InboxLearning()
        repeat(4) { learning = learning.cleared("com.linkedin.android") }
        assertNull(learning.suggestion(InboxRules()))
        learning = learning.cleared("com.linkedin.android")
        assertEquals("com.linkedin.android" to 5, learning.suggestion(InboxRules()))
        // Opening it resets the count; answering (either way) means it's never offered again.
        assertNull(learning.opened("com.linkedin.android").suggestion(InboxRules()))
        val answered = learning.answered("com.linkedin.android")
        repeat(6) { learning = answered.cleared("com.linkedin.android") }
        assertNull(learning.suggestion(InboxRules()))
        assertNull(InboxLearning(mapOf("com.x" to 9)).suggestion(InboxRules().with(TeachRule(TeachAction.QUIET_APP, "com.x", "X"))))
    }

    @Test
    fun snoozeChoicesDropTonightOnceItIsEvening() {
        val morning = InboxModel.snoozeChoices(day.atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), zone).map { it.label }
        assertEquals(listOf("1 hour", "Tonight 8 PM", "Tomorrow 9 AM"), morning)
        val evening = InboxModel.snoozeChoices(day.atTime(19, 45).toInstant(ZoneOffset.UTC).toEpochMilli(), zone).map { it.label }
        assertFalse("Tonight 8 PM" in evening)
    }
}
