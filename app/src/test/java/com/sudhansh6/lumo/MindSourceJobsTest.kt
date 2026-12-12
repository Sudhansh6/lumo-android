package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class MindSourceJobsTest {
    private val now = 1_798_000_000_000L
    private val job = MindSourceJobs.Job(UUID.fromString("8b0cac16-045a-4216-baa2-aa354ead55ed"), now - 1000, now - 5000)
    private val source = WebSource("w-000000000000000000000000", "https://example.invalid/private", addedAt = job.added)

    @Test fun completedReadIsRestoredOnlyForTheExactJobAndLinkGeneration() {
        assertNull(MindSourceJobs.saved(source, job))
        assertNull(MindSourceJobs.saved(MindSourceJobs.stamp(source, job, MindSourceJobs.Phase.RUNNING), job))
        val stored = MindSourceJobs.stamp(source, job, MindSourceJobs.Phase.SYNCED)
        assertEquals(MindSourceJobs.Phase.SYNCED, MindSourceJobs.saved(stored, job))
        assertNull(MindSourceJobs.saved(stored, job.copy(id = UUID.randomUUID())))
        assertNull(MindSourceJobs.saved(stored.copy(addedAt = job.added + 1), job))
        assertNull(MindSourceJobs.saved(null, job))
    }

    @Test fun immutableWorkIdentitySurvivesTwoShortTransportLeases() {
        val begin = job.frame(MindCompanionWire.Kind.SOURCE_BEGIN, now)
        val finish = job.frame(MindCompanionWire.Kind.SOURCE_BLOCKED, now + 150_000)
        assertEquals(begin.occurrence, finish.occurrence)
        assertEquals(begin.scope, finish.scope)
        assertTrue(MindSourceJobs.accepts(begin, now))
        assertFalse(MindSourceJobs.accepts(begin, now + MindSourceJobs.TRANSPORT_TTL))
        assertFalse(MindSourceJobs.accepts(begin.copy(scope = begin.scope.copy(generation = 2)), now))
        assertFalse(MindSourceJobs.valid(job, job.created + MindSourceJobs.MAX_AGE))
        assertTrue(MindSourceJobs.accepts(finish, now + 150_000))
        val rendered = MindCompanionWire.renderWake(finish)!!
        assertFalse(rendered.contains(source.id))
        assertFalse(rendered.contains(source.url))
        val response = MindCompanionWire.Receipt(finish.occurrence, finish.scope, finish.expiry,
            MindCompanionWire.Outcome.SOURCE_BLOCKED)
        assertTrue(MindDeviceRuntime.receiptMatches(response, finish, now + 150_001))
        assertFalse(MindDeviceRuntime.receiptMatches(response, begin, now + 150_001))
    }

    @Test fun noSuccessForNetworkWaitOrAnUnfinishedSourceRead() {
        assertNull(MindSourceJobs.Phase.from(WebSourceState.WAITING_FOR_NETWORK))
        assertNull(MindSourceJobs.Phase.from(WebSourceState.SYNCING))
        assertEquals(MindSourceJobs.Phase.BLOCKED, MindSourceJobs.Phase.from(WebSourceState.NEEDS_SIGN_IN))
        assertEquals(MindSourceJobs.Phase.FAILED, MindSourceJobs.Phase.from(WebSourceState.FAILED))
    }
}
