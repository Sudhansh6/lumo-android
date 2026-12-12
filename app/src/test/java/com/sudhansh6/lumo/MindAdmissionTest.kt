package com.sudhansh6.lumo

import com.sudhansh6.lumo.MindAdmission.Lane.INTERACTIVE
import com.sudhansh6.lumo.MindAdmission.Lane.ROUTINE
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.util.UUID

class MindAdmissionTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun foregroundGoesFirstButCannotStarveRoutineWork() = runBlocking {
        withTimeout(3_000) {
            val mind = MindAdmission()
            val finish = CompletableDeferred<Unit>()
            val order = mutableListOf<String>()
            launch(start = UNDISPATCHED) { mind.run(ROUTINE) { finish.await() } }
            launch(start = UNDISPATCHED) { mind.run(ROUTINE) { order += "source" } }
            repeat(4) { i -> launch(start = UNDISPATCHED) { mind.run(INTERACTIVE) { order += "client$i" } } }
            finish.complete(Unit)
            // Join all the work in this scope before checking ordering.
            coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() }
            assertEquals(listOf("client0", "client1", "client2", "source", "client3"), order)
        }
    }

    @Test fun cancellationAndFullRoutineLaneDoNotBlockChat() = runBlocking {
        withTimeout(3_000) {
            val mind = MindAdmission()
            val finish = CompletableDeferred<Unit>()
            launch(start = UNDISPATCHED) { mind.run(ROUTINE) { finish.await() } }
            val background = List(16) { launch(start = UNDISPATCHED) { mind.run(ROUTINE) {} } }
            assertNull(mind.run(ROUTINE) { fail("Overflow must not run") })
            val cancelled = launch(start = UNDISPATCHED) { mind.run(INTERACTIVE) { fail("Cancelled turn ran") } }
            cancelled.cancelAndJoin()
            val chat = async(start = UNDISPATCHED) { mind.run(INTERACTIVE) { "answer" } }
            background.forEach { it.cancelAndJoin() }
            finish.complete(Unit)
            assertEquals("answer", chat.await())
        }
    }

    @Test fun homeCoalescesAndSavedSourceCanFinishAfterAHarnessRestart() = runBlocking {
        withTimeout(3_000) {
            val at = 1_800_000_000_000L
            val config = UiConfigStore(directory.root)
            val firstHome = LauncherMaintenance(directory.root)
            val mind = MindAdmission()
            val source = WebSource("fixture", "https://example.invalid", addedAt = at - 100)
            val job = MindSourceJobs.Job(UUID.randomUUID(), at - 5, source.addedAt)
            val httpResponse = CompletableDeferred<Unit>()
            var reads = 0
            val fetch = async(start = UNDISPATCHED) {
                mind.run(ROUTINE) { job.frame(MindCompanionWire.Kind.SOURCE_BEGIN, at) }
                reads++
                httpResponse.await()
                MindSourceJobs.stamp(source, job, MindSourceJobs.Phase.SYNCED)
            }
            assertEquals("chat ready", mind.run(INTERACTIVE) { "chat ready" })
            repeat(2) { firstHome.request(LauncherWake.SOURCE) }
            httpResponse.complete(Unit)
            val stored = fetch.await()

            val restartedMind = MindAdmission()
            val restartedHome = LauncherMaintenance(directory.root)
            val phase = restartedMind.run(ROUTINE) {
                MindSourceJobs.saved(stored, job) ?: error("Durable result lost; would repeat the read")
            }
            assertEquals(MindSourceJobs.Phase.SYNCED, phase)
            assertEquals(1, reads)
            var projections = 0
            assertTrue(restartedHome.runNext(config) { _, _ -> projections++ })
            assertFalse(restartedHome.runNext(config) { _, _ -> projections++ })
            assertEquals(1, projections)
        }
    }

    @Test fun sourceAndProviderEffectsNeverHoldAdmissionAcrossSuspension() = runBlocking {
        withTimeout(3_000) {
            val mind = MindAdmission()
            val sourceStarted = CompletableDeferred<Unit>()
            val sourceResponse = CompletableDeferred<Unit>()
            val providerResponse = CompletableDeferred<Unit>()
            val chatStarted = CompletableDeferred<Unit>()
            val source = async(start = UNDISPATCHED) {
                assertEquals(true, mind.run(ROUTINE) { true })
                sourceStarted.complete(Unit)
                sourceResponse.await()
                mind.run(ROUTINE) { "source saved" }
            }
            sourceStarted.await()
            val chat = async(start = UNDISPATCHED) {
                assertEquals(true, mind.run(INTERACTIVE) { true })
                chatStarted.complete(Unit)
                providerResponse.await()
            }
            chatStarted.await()
            assertFalse(source.isCompleted)
            sourceResponse.complete(Unit)
            assertEquals("source saved", source.await())
            assertFalse(chat.isCompleted)
            providerResponse.complete(Unit)
            chat.await()
        }
    }
}
