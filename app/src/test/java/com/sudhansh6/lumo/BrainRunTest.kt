package com.sudhansh6.lumo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BrainRunTest {
    @Test fun foregroundAndWorkerCoalesceInEitherOrderWithTheOriginalOrigin() = runBlocking {
        for (first in listOf(UsageOrigin.USER, UsageOrigin.HOME, UsageOrigin.BACKGROUND)) {
            val gate = BrainRunGate()
            val finish = CompletableDeferred<Unit>()
            val origins = mutableListOf<UsageOrigin>()
            val owner = async(start = CoroutineStart.UNDISPATCHED) {
                gate.run(first) {
                    origins += homeUsageTag(GeminiPriority.USER).origin
                    finish.await()
                    assertEquals(first, usageOrigin())
                    BrainRunState.FINISHED
                }
            }
            assertEquals(listOf(first), origins) // computation entered immediately, before yielding
            assertEquals(BrainRunState.RUNNING, gate.state.value.phase)
            for (duplicate in listOf(UsageOrigin.BACKGROUND, UsageOrigin.USER, UsageOrigin.USER)) {
                assertEquals(BrainRunState.ALREADY_RUNNING, gate.run(duplicate) { error("overlap ran twice") })
            }
            assertEquals(BrainRunState.ALREADY_RUNNING, gate.state.value.phase)
            gate.detail("[Test] Home used Gemini.")
            assertTrue(gate.state.value.manual)
            finish.complete(Unit)
            assertEquals(BrainRunState.FINISHED, owner.await())
            assertEquals(BrainRunState.FINISHED, gate.state.value.phase)
            assertEquals("[Test] Home used Gemini.", gate.state.value.detail)
            assertTrue(gate.state.value.finishedAt != null)
            assertEquals(listOf(first), origins)
        }
    }

    @Test fun cancellationAndFailureReleaseAdmissionAndNeverPublishFinished() {
        val gate = BrainRunGate()
        runBlocking {
            val worker = launch(start = CoroutineStart.UNDISPATCHED) {
                gate.run(UsageOrigin.BACKGROUND) { awaitCancellation() }
            }
            assertTrue(gate.state.value.phase.running)
            worker.cancelAndJoin()
            assertEquals(BrainRunState.STOPPED, gate.state.value.phase)
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { gate.run(UsageOrigin.USER) { error("fake runner failed") } }
        }
        assertEquals(BrainRunState.FAILED, gate.state.value.phase)
        runBlocking { gate.run(UsageOrigin.USER) { BrainRunState.FINISHED } }
        assertEquals(BrainRunState.FINISHED, gate.state.value.phase)
    }

    @Test fun deniedAndBlockedOutcomesStayDistinctFromFailureAndSuccess() = runBlocking {
        val gate = BrainRunGate()
        val outcomes = listOf(BrainRunState.NO_PERMISSION, BrainRunState.CONSENT_OFF, BrainRunState.LOCKED,
            BrainRunState.NO_SOURCE, BrainRunState.NO_APPROVED_ITEMS,
            BrainRunState.NO_PROVIDER, BrainRunState.CLOUD_BLOCKED, BrainRunState.NO_MODEL, BrainRunState.FAILED)
        for (outcome in outcomes) {
            assertEquals(outcome, gate.run(UsageOrigin.USER) { outcome })
            assertEquals(outcome, gate.state.value.phase)
            assertFalse(gate.state.value.phase.running)
            assertFalse(outcome.line.isNullOrBlank())
        }
        assertEquals(outcomes.size, outcomes.map { it.line }.distinct().size)
    }

    @Test fun missingPermissionNeverAddsASourceOrSubstitutesAnUnselectedInput() {
        val denied = setOf(CloudSource.CALENDAR, CloudSource.NOTIFICATIONS)
        val calendarAndInstructions = setOf(CloudSource.CALENDAR, CloudSource.HOME_STEERING)
        assertNull(BrainRunner.readableSources(calendarAndInstructions) { it !in denied })
        assertEquals(setOf(CloudSource.NOTES),
            BrainRunner.readableSources(denied + CloudSource.NOTES) { it !in denied })
        assertEquals(setOf(CloudSource.CALENDAR), BrainRunner.readableSources(setOf(CloudSource.CALENDAR)) { true })
    }

}
