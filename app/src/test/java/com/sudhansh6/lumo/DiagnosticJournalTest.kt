package com.sudhansh6.lumo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticJournalTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "lumo-errors-v1.tsv")

    @Test fun twoProcessesCommitWithoutOverwritingEachOther() {
        val classes = listOf(DiagnosticJournalWriter::class.java, DiagnosticRecord::class.java, Unit::class.java,
            Job::class.java, LiveFailure::class.java, LogEvent::class.java)
        val cp = classes.map { File(requireNotNull(it.protectionDomain).codeSource.location.toURI()).path }.distinct().joinToString(File.pathSeparator)
        val workers = listOf(1, 41).map { start ->
            ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path, "-cp", cp,
                DiagnosticJournalWriter::class.java.name, file.path, start.toString()).redirectErrorStream(true).start()
        }
        try {
            for (worker in workers) {
                assertTrue(worker.waitFor(20, TimeUnit.SECONDS))
                assertEquals(worker.inputStream.bufferedReader().readText(), 0, worker.exitValue())
            }
            assertEquals((80L downTo 1L).toList(), DiagnosticJournal(file).exchange { 100L }.map { it.at })
        } finally { workers.forEach { it.destroyForcibly() } }
    }

    @Test fun onlyFixedFieldsSurviveRestartAndExpiredRowsArePrunedFromDisk() = runTest {
        var now = 123L
        val io = StandardTestDispatcher(testScheduler)
        val writer = DiagnosticHistory(io) { now }
        writer.record(LogEvent.WEB_SYNC_FAILED, state = Thread.State.BLOCKED, failure = Exception("super secret"))
        writer.attach(temp.root, backgroundScope) { emptyFlow() }
        runCurrent()
        writer.record(LogEvent.FOCUS_REFRESH_FAILED, state = FocusFailureReason.SIGN_IN)
        writer.record(LogEvent.LIVE_SERVER_ERROR, state = LiveFailure.MIC)
        writer.record(LogEvent.GEMINI_REQUEST_FAILED, code = 429)
        runCurrent()
        assertEquals(listOf("123\tGEMINI_REQUEST_FAILED\tRATE_LIMIT", "123\tLIVE_SERVER_ERROR\tMIC",
            "123\tFOCUS_REFRESH_FAILED\tSIGN_IN", "123\tWEB_SYNC_FAILED\tDEFAULT"), file.readLines())
        val restarted = DiagnosticHistory(io) { now }
        restarted.attach(temp.root, backgroundScope) { emptyFlow() }
        assertEquals(listOf("The provider's request limit was reached.", LiveFailure.MIC.message,
            FocusFailureReason.SIGN_IN.label, "Could not finish syncing a source."), restarted.view.first().rows.map { it.reason })
        now += DiagnosticHistory.HOUR_MS
        assertTrue(restarted.view.first().rows.isEmpty())
        assertEquals("", file.readText())
    }

    @Test fun rejectsUnknownRowsBothTimeBoundsAndOversizeInputAndKeepsNewest128() {
        val store = DiagnosticJournal(file)
        file.writeText("0\tASK_FAILED\tDEFAULT\n3600001\tASK_FAILED\tDEFAULT\n3600000\tPRIVATE\tDEFAULT\n2\tASK_FAILED\tsensitive raw text\n")
        assertTrue(store.exchange { 3_600_000L }.isEmpty())
        assertEquals("", file.readText())
        file.writeText("x".repeat(40_000))
        val rows = (200L downTo 1).map { requireNotNull(DiagnosticRecord.capture(it, LogEvent.ASK_FAILED, null, null, null)) }
        assertEquals((200L downTo 73).toList(), store.exchange(rows) { 200L }.map { it.at })
        assertEquals(128, file.readLines().size)
        assertTrue(file.length() < 32 * 1024)
    }

    @Test fun openCollectorSeesExternalWriteAndExpiresWithoutAnotherProducer() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val reader = DiagnosticHistory(io) { testScheduler.currentTime }
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        reader.attach(temp.root, backgroundScope) { changes }
        val updates = mutableListOf<DiagnosticView>()
        val watch = launch { reader.view.toList(updates) }
        runCurrent()
        assertEquals(DiagnosticView(emptyList(), true), updates.last())
        val external = DiagnosticJournal(file)
        advanceTimeBy(1)
        external.exchange(listOf(requireNotNull(DiagnosticRecord.capture(1, LogEvent.ASK_FAILED, null, null, null)))) { 1L }
        changes.emit(Unit); runCurrent()
        assertEquals(listOf(1L), updates.last().rows.map { it.at })
        // Simulate a dropped filesystem notification; the open collector still reconciles.
        advanceTimeBy(1)
        external.exchange(listOf(requireNotNull(DiagnosticRecord.capture(2, LogEvent.ASK_FAILED, null, null, null)))) { 2L }
        advanceTimeBy(DiagnosticHistory.RECHECK_MS); runCurrent()
        assertEquals(listOf(2L, 1L), updates.last().rows.map { it.at })
        advanceTimeBy(DiagnosticHistory.HOUR_MS - DiagnosticHistory.RECHECK_MS); runCurrent()
        assertTrue(updates.last().rows.isEmpty())
        assertEquals("", file.readText())
        watch.cancelAndJoin()
    }

    @Test fun unreadableStoreIsNotShownAsEmptySuccessAndRetriesBufferedEvents() = runTest {
        val dir = temp.newFile("not-a-directory")
        val history = DiagnosticHistory(StandardTestDispatcher(testScheduler)) { 10L }
        history.attach(dir, backgroundScope) { emptyFlow() }
        history.record(LogEvent.ASK_FAILED)
        assertFalse(history.view.first().durable)
        assertEquals("Agent", history.view.first().rows.single().component)
        assertTrue(dir.delete()); assertTrue(dir.mkdir())
        // No collector or new producer is needed for a failed write to retry and commit.
        advanceTimeBy(1_001); runCurrent()
        assertEquals(1, DiagnosticJournal(File(dir, file.name)).exchange { 10L }.size)
        assertTrue(history.view.first().durable)
    }
}

/** Real independent JVMs, not two wrappers around the same JVM monitor. */
internal object DiagnosticJournalWriter {
    @JvmStatic fun main(args: Array<String>) {
        val journal = DiagnosticJournal(File(args[0]))
        repeat(40) { index ->
            val row = requireNotNull(DiagnosticRecord.capture(args[1].toLong() + index, LogEvent.ASK_FAILED, null, null, null))
            journal.exchange(listOf(row)) { 100L }
        }
    }
}
