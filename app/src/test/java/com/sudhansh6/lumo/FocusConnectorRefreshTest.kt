package com.sudhansh6.lumo

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class FocusConnectorRefreshTest {
    private val account = EmailAccount(EmailIds.forEmail("a@example.test"), "a@example.test", "mail.example.test",
        state = EmailState.SYNCED, addedAt = 1, lastSyncAt = 10)
    private fun mail(a: EmailAccount) = requireNotNull(FocusConnectorSource.mail(a))

    @Test fun workerSuccessNeedsANewerSuccessfulReadOfTheSameGrant() {
        val before = mail(account)
        val newer = account.copy(lastSyncAt = 11, folders = listOf(EmailFolder("INBOX", lastUid = 200)))
        assertEquals(FocusSyncStep.FRESH, before.finished(mail(newer), true))
        assertEquals(FocusSyncStep.STALE, before.finished(before, true))
        assertEquals(FocusSyncStep.FAILED, before.finished(mail(newer), false))
        assertEquals(FocusSyncStep.AUTH, before.finished(mail(newer.copy(state = EmailState.NEEDS_PASSWORD)), true))
        assertEquals(FocusSyncStep.FAILED, before.finished(mail(newer.copy(state = EmailState.FAILED)), true))
        assertEquals(FocusSyncStep.UNAVAILABLE, before.finished(null, true))
        assertEquals(FocusSyncStep.AUTH, before.retry(mail(account.copy(state = EmailState.NEEDS_PASSWORD))))
        assertEquals(FocusSyncStep.RETRY, before.retry(mail(account.copy(state = EmailState.FAILED))))
        assertEquals(FocusSyncStep.UNAVAILABLE, before.retry(null))
        for (changed in listOf(newer.copy(addedAt = 2), newer.copy(host = "elsewhere.test"),
            newer.copy(folders = listOf(EmailFolder("Other"))))) {
            assertFalse(mail(changed).canRun(before.grant))
            assertEquals(FocusSyncStep.UNAVAILABLE, before.finished(mail(changed), true))
        }
    }

    @Test fun onlyPreviouslyAuthorizedSourcesCanStart() {
        val ready = mail(account)
        assertTrue(ready.canRun(ready.grant))
        for (state in EmailState.entries - EmailState.SYNCED) assertFalse(mail(account.copy(state = state)).canRun(ready.grant))
        assertFalse(mail(account.copy(state = EmailState.NEEDS_PASSWORD)).canRun(ready.grant, retry = true))
        assertFalse(mail(account.copy(lastSyncAt = 0)).canRun(ready.grant))
        val url = "https://web.whatsapp.com/"
        val web = WebSource(WebSourceIds.forUrl(url), url, lastSyncAt = 5, state = WebSourceState.SYNCED)
        val source = requireNotNull(FocusConnectorSource.web(web))
        assertTrue(source.canRun(source.grant))
        assertNull(FocusConnectorSource.web(web.copy(url = "https://example.test/")))
        assertEquals(FocusSyncStep.AUTH, source.finished(FocusConnectorSource.web(web.copy(state = WebSourceState.NEEDS_SIGN_IN)), true))
    }

    @Test fun keepObservesTheAcceptedUuidAndNeverHistoricalSuccess() {
        val (old, requested, winner, other) = List(4) { UUID.randomUUID() }
        assertEquals(requested, acceptedFocusWork(requested, listOf(old), listOf(old, requested)))
        assertEquals(winner, acceptedFocusWork(requested, listOf(old), listOf(old, winner)))
        assertNull(acceptedFocusWork(requested, listOf(old), listOf(old)))
        assertNull(acceptedFocusWork(requested, listOf(old), listOf(winner, other)))
    }

    @Test fun offlineWaitIsBoundedAndDoesNotDiscardOtherCompletions() = runTest {
        val messages = mutableListOf<String>()
        val queued = flow { watchFocusSteps(MutableStateFlow(FocusSyncStep.QUEUED)) { emit(it) } }
        val finished = flow { emit(FocusSyncStep.RUNNING); delay(100); emit(FocusSyncStep.FRESH) }
        assertTrue(reportFocusSources(messages::add) { listOf(queued, finished, flowOf(FocusSyncStep.AUTH)) })
        assertEquals(8_000L, testScheduler.currentTime)
        assertTrue(messages.any { "refreshing" in it })
        for (word in listOf("1 refreshed", "1 still queued", "1 sign-in required")) assertTrue(word in messages.last())
    }

    @Test fun observationFollowsQueuedWorkThroughRunningToItsOutcome() = runTest {
        val state = MutableStateFlow(FocusSyncStep.QUEUED)
        val steps = mutableListOf<FocusSyncStep>()
        val observer = launch { watchFocusSteps(state) { steps += it } }
        testScheduler.runCurrent()
        state.value = FocusSyncStep.RUNNING
        testScheduler.runCurrent()
        state.value = FocusSyncStep.FRESH
        observer.join()
        assertEquals(listOf(FocusSyncStep.QUEUED, FocusSyncStep.RUNNING, FocusSyncStep.FRESH), steps.distinct())
    }

    @Test fun retriesAndUnavailableSourcesDoNotReportSuccess() = runTest {
        val messages = mutableListOf<String>()
        assertFalse(reportFocusSources(messages::add) { emptyList() })
        assertEquals("No connected sources available", messages.last())
        assertFalse(reportFocusSources(messages::add) { listOf(flowOf(FocusSyncStep.RETRY), flow { error("private provider error") }) })
        assertEquals("Connected sources: 1 waiting to retry · 1 unavailable", messages.last())
    }

    @Test fun reportsOnlyDistinctTerminalReasonsAndNeverProviderText() = runTest {
        val reasons = mutableListOf<FocusFailureReason>()
        reportFocusSources({}, reasons::add) { listOf(flowOf(FocusSyncStep.AUTH), flowOf(FocusSyncStep.AUTH),
            flowOf(FocusSyncStep.FAILED), flow { error("secret account") }, flowOf(FocusSyncStep.QUEUED),
            flowOf(FocusSyncStep.RETRY), flowOf(FocusSyncStep.STALE)) }
        assertEquals(listOf(FocusFailureReason.SIGN_IN, FocusFailureReason.SOURCE_READ, FocusFailureReason.SOURCE_UNAVAILABLE), reasons)
        reasons.clear()
        reportFocusSources({}, reasons::add) { emptyList() }
        assertTrue(reasons.isEmpty())
        val status = mutableListOf<String>()
        reportFocusSources(status::add, reasons::add) { error("private account") }
        assertEquals(listOf(FocusFailureReason.SOURCE_READ), reasons)
        assertEquals("Could not check connected sources", status.last())
    }

    @Test fun timeBudgetAndCallerCancellationReleaseObservers() = runTest {
        var released = 0
        val hang = flow { try { emit(FocusSyncStep.RUNNING); awaitCancellation() } finally { released++ } }
        val messages = mutableListOf<String>()
        val reasons = mutableListOf<FocusFailureReason>()
        assertFalse(reportFocusSources(messages::add, reasons::add) { listOf(hang) })
        assertEquals(90_000L, testScheduler.currentTime)
        assertEquals(listOf(FocusFailureReason.TIMEOUT), reasons)
        assertEquals(1, released)
        reasons.clear()
        val job = launch { reportFocusSources(messages::add, reasons::add) { listOf(hang) } }
        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertTrue(reasons.isEmpty())
        assertEquals(2, released)
    }
}
