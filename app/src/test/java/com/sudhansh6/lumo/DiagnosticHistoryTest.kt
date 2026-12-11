package com.sudhansh6.lumo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticHistoryTest {
    @Test fun summariesSeparateReasonsAndSurfacesAndPutFrequentEventsFirst() {
        val a = DiagnosticIssue("Sources", "Source unavailable")
        val b = DiagnosticIssue("Home", "Source unavailable")
        val c = DiagnosticIssue("Sources", "Timed out")
        val events = listOf(DiagnosticEntry(1, a.component, a.reason), DiagnosticEntry(8, b.component, b.reason),
            DiagnosticEntry(9, c.component, c.reason), DiagnosticEntry(3, a.component, a.reason))
        assertEquals(listOf(DiagnosticIssueCount(a, 2, 3), DiagnosticIssueCount(c, 1, 9), DiagnosticIssueCount(b, 1, 8)),
            summarizeIssues(events))
        assertTrue(summarizeIssues(emptyList()).isEmpty())
    }

    @Test fun updatesWhileOpenAndExpiresAtTheBoundaryWithoutAnotherWrite() = runTest {
        val history = DiagnosticHistory { testScheduler.currentTime }
        val emissions = mutableListOf<List<DiagnosticEntry>>()
        val collector = launch { history.lastHour.toList(emissions) }
        runCurrent()
        history.record(LogEvent.NOTIFICATION_SAVE_FAILED)
        runCurrent()
        assertEquals(listOf("Notifications"), emissions.last().map { it.component })
        advanceTimeBy(1_000)
        history.record(LogEvent.FOCUS_REFRESH_FAILED, state = FocusFailureReason.SOURCE_READ)
        runCurrent()
        assertEquals(listOf("Focus", "Notifications"), emissions.last().map { it.component })
        advanceTimeBy(DiagnosticHistory.HOUR_MS - 1_001)
        assertEquals(2, emissions.last().size)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(1_000L), emissions.last().map { it.at })
        advanceTimeBy(1_000); runCurrent()
        assertTrue(emissions.last().isEmpty())
        collector.cancelAndJoin()
    }

    @Test fun keepsBoundedRecentHistoryAndRecomputesOnReopen() = runTest {
        var now = 0L
        val history = DiagnosticHistory { now }
        repeat(DiagnosticHistory.LIMIT + 12) { now++; history.record(LogEvent.ASK_FAILED) }
        val rows = history.lastHour.first()
        assertEquals(DiagnosticHistory.LIMIT, rows.size)
        assertEquals(now, rows.first().at)
        assertEquals(13L, rows.last().at)
        now += DiagnosticHistory.HOUR_MS
        assertTrue(history.lastHour.first().isEmpty())
    }

    @Test fun projectsOnlyFixedReasonsNeverExceptionMessagesOrUnrelatedEnums() = runTest {
        val history = DiagnosticHistory { 123 }
        history.record(LogEvent.FOCUS_REFRESH_FAILED, state = FocusFailureReason.SOURCE_UNAVAILABLE)
        history.record(LogEvent.LIVE_SERVER_ERROR, state = LiveFailure.MIC)
        history.record(LogEvent.CLOUD_REQUEST_FAILED, code = 429)
        history.record(LogEvent.GEMINI_REQUEST_FAILED, failure = UnknownHostException("secret.fake"))
        history.record(LogEvent.WEB_SYNC_FAILED, state = ArbitraryState.contentAndAccountID, failure = IllegalStateException("private token"))
        history.record(LogEvent.GEMINI_REQUEST, code = 429)
        history.record(LogEvent.ASK_FAILED, failure = CancellationException("private"))
        val rows = history.lastHour.first()
        assertEquals(listOf("Could not finish syncing a source.", "The service could not be reached.",
            "The provider's request limit was reached.", LiveFailure.MIC.message, FocusFailureReason.SOURCE_UNAVAILABLE.label), rows.map { it.reason })
        assertFalse(rows.toString().contains("private"))
        assertTrue(LogEvent.entries.filter { it.priority >= android.util.Log.WARN }.all { it.component != null && it.problem != null })
    }

    @Test fun openAiFailuresStayProviderSpecificAcrossJournalReload() {
        val record = requireNotNull(DiagnosticRecord.capture(123, LogEvent.OPENAI_LIVE_FAILED, 403, LiveFailure.ACCESS, null))
        val restored = requireNotNull(DiagnosticRecord.decode(record.encode())).row()
        assertEquals("OpenAI Live", restored.component)
        assertEquals("This OpenAI key is not allowed to start Realtime sessions.", restored.reason)
        assertFalse(record.encode().contains("Gemini"))
    }

    @Test fun deviceSnapshotHidesArbitraryStringsAndFiltersBothSidesOfWindow() {
        val now = 86_400_000L + DiagnosticHistory.HOUR_MS
        val line = SystemLog.Line(now, 123, 'E', "private.package", "secret-token")
        val p = SystemLog.Problem(now, SystemLog.Kind.CRASH, "private.package", "secret-exception")
        val view = DeviceLogView.from(SystemLog.Snapshot(true, listOf(p, p.copy(at = 1)), listOf(
            line, line.copy(at = now - 1, tag = "LumoLog", message = "NOTIFICATION_SAVE_FAILED exception=secret"),
            line.copy(at = now + 1), line.copy(at = now - DiagnosticHistory.HOUR_MS))), now, ZoneId.of("UTC"))
        assertEquals(1, view.problemCount)
        assertEquals(2, view.errorCount)
        assertEquals(listOf("Android app", "Android log", "Notifications"), view.rows.map { it.component })
        assertFalse(view.toString().contains("private"))
        assertFalse(view.toString().contains("secret"))
    }

    private enum class ArbitraryState { contentAndAccountID }
}
