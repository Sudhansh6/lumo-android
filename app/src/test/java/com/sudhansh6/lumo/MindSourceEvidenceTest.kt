package com.sudhansh6.lumo

import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Assert.*
import org.junit.Test

class MindSourceEvidenceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun eventAfterRecoveryCheckpointGetsItsOwnReconciliation() = runBlocking {
        val config = UiConfigStore(temp.root)
        val directory = temp.newFolder("maintenance")
        val first = LauncherMaintenance(directory)
        val now = 1_800_000_000_000L
        first.request(LauncherWake.SOURCE)
        var reconciliations = 0
        assertEquals(LauncherMaintenance.Progress.WAITING, first.runInMind(config, { true }, { now },
            { wake -> if (wake.kind == MindCompanionWire.Kind.HOME_BEGIN) MindCompanionWire.Outcome.RUN_LOCAL else null }) { _, _ ->
            reconciliations++
            true
        })
        assertEquals(MindCompanionWire.Kind.HOME_APPLIED, first.state().active?.completion)
        val recovered = LauncherMaintenance(directory)
        recovered.request(LauncherWake.SOURCE)
        recovered.request(LauncherWake.SOURCE)
        assertEquals(2L, recovered.state().generation)
        suspend fun drain() = recovered.runInMind(config, { true }, { now + 1 },
            { wake -> if (wake.kind == MindCompanionWire.Kind.HOME_BEGIN) MindCompanionWire.Outcome.RUN_LOCAL
                      else MindCompanionWire.Outcome.HOME_APPLIED }) { _, _ ->
            reconciliations++
            true
        }
        assertEquals(LauncherMaintenance.Progress.ADVANCED, drain())
        assertEquals(1, reconciliations)
        assertEquals(LauncherMaintenance.Progress.ADVANCED, drain())
        assertEquals(2, reconciliations)
        assertEquals(LauncherMaintenance.Progress.EMPTY, drain())
    }

    @Test fun committedEvidenceSurvivesWithoutABusSubscriber() {
        val directory = temp.newFolder("before-publication")
        val queue = LauncherMaintenance(directory)
        var invalidated = 0
        // A source operation can finish before Home starts collecting display signals.
        repeat(2) {
            MindSourceEvidence.deliver(
                saveWake = { queue.request(LauncherWake.SOURCE) },
                invalidate = { invalidated++ },
                publish = { assertEquals(setOf(LauncherWake.SOURCE), LauncherMaintenance(directory).state().reasons) },
            )
        }
        assertEquals(2, invalidated)
        assertEquals(1L, LauncherMaintenance(directory).state().generation)
    }

    private val url = "https://example.org/"
    private val website = WebSource(WebSourceIds.forUrl(url), url, addedAt = 123, lastSyncAt = 456,
        state = WebSourceState.SYNCED, items = 1, readerRevision = "first")

    @Test fun unchangedRowsStillRestoreAfterFailureAndWithdrawOnLostAccess() {
        val signIn = website.copy(state = WebSourceState.NEEDS_SIGN_IN)
        assertEquals(0, MindSourceEvidence.website(website, signIn, 0))
        assertEquals(0, MindSourceEvidence.website(signIn, website, 0))
        assertEquals(0, MindSourceEvidence.website(website, website.copy(readerRevision = "second"), 0))
        assertEquals(1, MindSourceEvidence.website(website, website.copy(items = 0), 1))
        assertNull(MindSourceEvidence.website(website, website.copy(lastTriedAt = 999, lastSyncAt = 999), 0))
        assertNull(MindSourceEvidence.website(website, website.copy(addedAt = 321), 1))
        assertNull(MindSourceEvidence.website(signIn, signIn.copy(items = 3), 2))
    }

    @Test fun inFlightProgressDoesNotRevokeVerifiedEvidenceOrRestoreASignedOutSource() {
        val running = website.beginRefresh(1000)
        assertEquals(WebSourceState.SYNCED, running.state)
        assertEquals(website.lastSyncAt, running.lastSyncAt)
        assertTrue(running.refreshInProgress(1100, 200))
        assertFalse(running.refreshInProgress(1201, 200))
        assertNull(MindSourceEvidence.website(website, running, 0))

        val signedOut = website.copy(state = WebSourceState.NEEDS_SIGN_IN)
        assertEquals(0, MindSourceEvidence.website(running, signedOut, 0))
        val rechecking = signedOut.beginRefresh(1200)
        assertEquals(WebSourceState.NEEDS_SIGN_IN, rechecking.state)
        assertNull(MindSourceEvidence.website(signedOut, rechecking, 0))
        assertEquals(0, MindSourceEvidence.website(rechecking, website, 0))
    }

    @Test fun homeUsesOriginalRecordTimeAndWithdrawsWhenThatEvidenceIsLost() {
        val now = ZonedDateTime.parse("2026-12-13T11:00:00Z")
        val at = now.toInstant().toEpochMilli()
        val parsed = AuthoredConnectors.items(website.id, website.url,
            listOf(WebRow("Dated synthetic item", "", "2026-12-13T10:55:00Z", 0, "/one"),
                WebRow("Undated synthetic item", "", "", 0, "/two")), at, now.zone, false)!!
        val linked = WebDiff.apply(emptyList(), parsed, at).items
        val dated = linked.first()
        val undated = linked.last()
        assertEquals(at, undated.ts) // Available in Search, but never use observation time on Home.
        assertNull(AuthoredConnectors.homeItem(website, undated, at))
        assertNull(AuthoredConnectors.homeItem(website, dated.copy(sourceRecordAt = at + 1), at))
        val item = AuthoredConnectors.homeItem(website, dated, at)!!
        assertEquals(at - 300_000L, item.at)
        val rule = Skill("dates", "Dated source", listOf(SkillMatch(source = "web", facts = setOf("authored_record"))),
            SkillShow("updates", maxAge = 900), group = "item")
        assertEquals(listOf(item.id), HomeFloor.compose(listOf(item), listOf(rule), now).skills.map { it.item.id })
        assertTrue(HomeFloor.compose(listOf(item), listOf(rule), now.plusMinutes(20)).skills.isEmpty())
        val withdrawn = WebDiff.apply(linked, parsed.map { it.copy(sourceRecordAt = null, ts = 0) }, at + 1000)
        assertEquals(listOf(dated.thread), withdrawn.changed.map { it.thread })
        assertNull(AuthoredConnectors.homeItem(website, withdrawn.changed.single(), at + 1000))
        assertEquals(1, MindSourceEvidence.website(website, website, withdrawn.changed.size))
    }

    @Test fun mailIgnoresDuplicateSyncButReportsExactChangeAndRemoval() {
        val mail = EmailMessage("INBOX", 1, "sender@example.org", subject = "Reminder", date = 100, text = "Synthetic")
        val other = mail.copy(uid = 2)
        assertEquals(0, MindSourceEvidence.mail(listOf(mail, other), listOf(other, mail)))
        assertEquals(1, MindSourceEvidence.mail(listOf(mail), listOf(mail.copy(unread = true))))
        assertEquals(1, MindSourceEvidence.mail(listOf(mail), emptyList()))
        assertEquals(1, MindSourceEvidence.mail(emptyList(), listOf(mail)))
    }

    @Test fun lostMailScopeWithdrawsWithoutNewMessagesAndCannotBeReplacedByOldRead() {
        val address = "user@example.org"
        val account = EmailAccount(EmailIds.forEmail(address), address, "mail.example.org", addedAt = 10,
            state = EmailState.SYNCED, lastSyncAt = 40, messages = 1)
        val revoked = account.copy(state = EmailState.NEEDS_PASSWORD)
        assertEquals(0, MindSourceEvidence.mail(account, revoked, 0))
        assertEquals(0, MindSourceEvidence.mail(revoked, account, 0))
        val folderChanged = account.copy(folders = listOf(EmailFolder("OTHER")))
        assertEquals(0, MindSourceEvidence.mail(account, folderChanged, 0))
        assertFalse(MindSourceEvidence.mailCaptureMatches(account, folderChanged))
        assertFalse(MindSourceEvidence.mailCaptureMatches(account, account.copy(addedAt = 11)))
        assertTrue(MindSourceEvidence.mailCaptureMatches(account, account.copy(lastTriedAt = 50)))
    }

    @Test fun twoUnrelatedSourcesShareTheWakeAndOnlyCurrentEvidenceRenders() {
        val now = ZonedDateTime.parse("2026-12-13T11:00:00Z")
        val at = now.toInstant().toEpochMilli() - 30_000
        val update = Item("web:record", "web", title = "Synthetic status", at = at, facts = setOf("authored_record"))
        val reminder = Item("email:record", "mail", title = "Synthetic reminder", at = at)
        val rule = Skill("source-test", "Source test", listOf(SkillMatch(source = "web"), SkillMatch(source = "mail")),
            SkillShow("updates", maxAge = 600, priority = 70), group = "item")
        val skill = listOf(rule)
        fun shown(items: List<Item>, time: ZonedDateTime = now) =
            HomeFloor.compose(items, skill, time).skills.map { it.item.id }.toSet()

        assertEquals(emptySet<String>(), shown(emptyList()))
        assertEquals(LauncherWake.SOURCE, MindPolicy.launcherWake(MindSourceEvidence.Kind.WEBSITE.topic))
        assertEquals(LauncherWake.SOURCE, MindPolicy.launcherWake(MindSourceEvidence.Kind.MAIL.topic))
        assertTrue(HomeRefresh.affectsFloor(MindSourceEvidence.Kind.WEBSITE.topic))
        assertTrue(HomeRefresh.affectsFloor(MindSourceEvidence.Kind.MAIL.topic))
        assertFalse(HomeRefresh.affectsFloor(WEB_SOURCES_EVENT))
        assertEquals(setOf(update.id, reminder.id), shown(listOf(update, reminder)))
        assertEquals(setOf(reminder.id), shown(listOf(reminder)))
        assertEquals(emptySet<String>(), shown(listOf(reminder), now.plusMinutes(11)))
    }
}
