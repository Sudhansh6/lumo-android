package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler

class MindLearningTest {
    @get:Rule val temp = TemporaryFolder()
    private val t = 1_800_000_000_000L

    private fun candidate(text: String, at: Long) = requireNotNull(MindLearning.request(if (text.startsWith("Forget")) text else "Remember that $text", at))
    private fun apply(root: File, candidate: MindCandidate, now: Long = candidate.observedAt): MindDecision {
        MindFiles.stage(root, candidate)
        val entry = MindFiles.pending(root, 24).singleOrNull { it.second == candidate } ?: return MindDecision.NOOP
        return MindFiles.consolidate(root, entry.first, entry.second, now).first
    }

    @Test fun durableReviewAdmitsAndPromotesAnActualSyntheticMemory() = kotlinx.coroutines.runBlocking {
        val root = temp.newFolder()
        val fact = candidate("I prefer tea for breakfast", t)
        assertNotNull(MindFiles.stage(root, fact))
        assertTrue(MindFiles.activeMemories(root, t).isEmpty())
        var checkpoint: MindCompanionWire.Kind? = null
        assertEquals(MindReviewRun.Result.REVIEWED, MindReviewRun.execute(null, { true }, { true },
            { kind -> if (kind == MindCompanionWire.Kind.MEMORY_BEGIN) MindCompanionWire.Outcome.RUN_LOCAL
                else MindCompanionWire.Outcome.valueOf(kind.name) },
            {
                val (pending, exact) = MindFiles.pending(root, 24).single()
                MindFiles.consolidate(root, pending, exact, t).first == MindDecision.ADD
            }, { checkpoint = it; true }))
        assertEquals("tea", MindFiles.activeMemories(root, t).single().text)
        assertTrue(MindFiles.pending(root, 24).isEmpty())
        assertEquals(MindReviewRun.Result.REVIEWED, MindReviewRun.execute(checkpoint, { true }, { true },
            { MindCompanionWire.Outcome.MEMORY_REVIEWED }, { error("No replay of stored fact") }, { error("Already saved") }))
    }

    @Test fun addNoopUpdateDeleteWithStableIdentityAndTimestamps() {
        val root = temp.newFolder()
        val add = candidate("I prefer tea for breakfast", t)
        assertEquals(MindDecision.ADD, apply(root, add))
        assertEquals(MindDecision.NOOP, apply(root, candidate("I prefer Tea for breakfast", t + 1)))
        assertEquals(t, MindFiles.activeMemories(root, t + 1).single().updatedAtMillis)
        assertEquals(MindDecision.UPDATE, apply(root, candidate("I now prefer coffee for breakfast", t + 2)))
        val current = MindFiles.activeMemories(root, t + 2).single()
        assertEquals(add.id, current.id)
        assertEquals(t, current.createdAtMillis)
        assertEquals(t + 2, current.updatedAtMillis)
        assertEquals("coffee", current.text)
        assertEquals(MindSource.ASK, current.source)
        assertEquals(MindMemoryStatus.CONFIRMED, current.status)
        assertEquals(MindDecision.DELETE, apply(root, candidate("Forget my preference for breakfast", t + 3)))
        assertEquals(MindDecision.NOOP, apply(root, add, now = t + 4))
        assertTrue(MindFiles.activeMemories(root, t + 4).isEmpty())
        val rows = File(root, "mind/episodes").listFiles()!!.single().readLines().filter { it.startsWith("- ") }
        assertEquals(listOf(t to "memory_added", t + 2 to "memory_updated", t + 3 to "memory_forgotten").map { (at, kind) ->
            "- ${java.time.Instant.ofEpochMilli(at)} | action | $kind | ASK | completed"
        }, rows) // No no-op or replay rows, no topic, content, or identifier.
    }

    @Test fun directEditsAndRecoveredRequestsOnlyTouchTheExactTopic() {
        val root = temp.newFolder()
        val first = candidate("I prefer maps for morning commutes", t)
        val alias = candidate("I now prefer directions for commutes", t + 1)
        assertNotEquals(first.id, alias.id)
        assertEquals(MindDecision.ADD, apply(root, first))
        assertEquals(MindDecision.ADD, apply(root, alias))
        assertEquals(MindDecision.DELETE, apply(root, candidate("Forget my preference for commutes", t + 2)))
        assertEquals(first.id, MindFiles.activeMemories(root, t + 2).single().id)
    }

    @Test fun expiryPhysicallyDeletesAndCannotReplayExpiredEvidence() {
        val root = temp.newFolder()
        val routine = candidate("I walk every Monday", t)
        val expires = requireNotNull(routine.expiresAt)
        assertEquals(MindDecision.ADD, apply(root, routine))
        assertTrue(MindFiles.activeMemories(root, expires).isEmpty())
        assertEquals(listOf(routine.id), MindFiles.purgeExpired(root, expires))
        assertEquals(MindDecision.NOOP, apply(root, routine, now = expires))
        assertTrue(MindFiles.content(root, expires).files.none { it.relativePath.endsWith("${routine.id}.md") })
    }

    @Test fun forgetClearsOnlyTheSourceAndRejectsAnInFlightReplay() {
        val root = temp.newFolder()
        val original = File(root, "journal.md").apply { writeText("Original") }
        val ask = candidate("I live in Pune", t)
        assertEquals(MindDecision.ADD, apply(root, ask))
        val legacy = File(root, "mind/memories/prefs/legacy.md").apply {
            writeText("---\ntitle: Legacy\nsource: note\nstatus: confirmed\ncreated: $t\nupdated: $t\nconfidence: 1\n---\nTea\n")
        }
        val queued = candidate("I walk every Monday", t + 1)
        MindFiles.stage(root, queued)
        val pending = MindFiles.pending(root, 24).single()
        assertEquals(listOf(ask.id), MindFiles.forgetSourceIds(root, MindSource.ASK, t + 2))
        assertEquals(MindDecision.NOOP, MindFiles.consolidate(root, pending.first, pending.second, t + 3).first)
        assertFalse(MindFiles.recordEvent(root, "ask.turn", t + 1))
        assertTrue(MindFiles.pending(root, 24).isEmpty())
        assertEquals(MindDecision.NOOP, apply(root, ask, now = t + 3))
        assertEquals(listOf(legacy.nameWithoutExtension), MindFiles.activeMemories(root, t + 3).map { it.id })
        assertEquals("Original", original.readText())
        assertEquals(MindDecision.ADD, apply(root, candidate("I live in Hyderabad", t + 3)))
    }

    @Test fun calendarForgetCanExcludePriorRowsWithoutBlockingNewCalendarEvidence() {
        val root = temp.newFolder()
        assertEquals(emptySet<String>(), MindFiles.calendarExclusions(root))
        MindFiles.forgetSourceIds(root, MindSource.CALENDAR, t, setOf(42L))
        val exclusions = requireNotNull(MindFiles.calendarExclusions(root))
        assertTrue(MindLearning.digest("42") in exclusions)
        assertFalse(MindLearning.digest("43") in exclusions)
        assertFalse(MindFiles.accepts(root, MindSource.CALENDAR, t - 1))
        assertTrue(MindFiles.accepts(root, MindSource.CALENDAR, t + 1))
        MindFiles.forgetSourceIds(root, MindSource.CALENDAR, t + 2, calendarIds = null)
        assertNull(MindFiles.calendarExclusions(root))
    }

    @Test fun pauseFreezesPendingWorkAndGuardedRulesDoNotExtractSecretsOrQuestions() {
        val root = temp.newFolder()
        val fact = candidate("I live in Pune", t)
        MindFiles.stage(root, fact)
        MindFiles.setPaused(root, true)
        MindFiles.stage(root, candidate("I live in Mumbai", t + 1))
        assertTrue(MindFiles.pending(root, 24).isEmpty())
        MindFiles.setPaused(root, false)
        assertEquals(listOf(fact), MindFiles.pending(root, 24).map { it.second })
        for (text in listOf("I live in Pune", "Remember that I live in Pune?", "Remember that I live in Pune\nI like tea",
            "Remember that I prefer a password for logins", "Remember my home city is [REDACTED]", "Forget my home city when I move")) {
            assertNull(text, MindLearning.request(text, t))
        }
        assertEquals(MindLearning.id("prefs", "home city"), candidate("Forget my preference for home city", t).id)
    }

    @Test fun reviewReceiptDistinguishesNoCandidatesFromNoChangeAndWrites() {
        assertEquals("No new memories to review.", MindConsolidation(emptyMap(), null).receipt())
        assertEquals("No memories changed.", MindConsolidation(mapOf(MindDecision.NOOP to 1), null).receipt())
        assertEquals("2 added · 1 removed", MindConsolidation(mapOf(MindDecision.ADD to 2, MindDecision.DELETE to 1), null).receipt())
    }



    @Test fun passiveSignalsAndOldUnrequestedCandidatesNeverBecomeNewMemories() {
        val root = temp.newFolder()
        val before = candidate("I live in Pune", t)
        for (topic in listOf("ask.turn", "note.saved", "note.edited", "transcript.ready", "notification.posted", "calendar.changed", "context.web", "mind.imported")) {
            MindFiles.recordEvent(root, topic, t)
        }
        for (source in MindSource.entries.filterNot { it in setOf(MindSource.CONTROLS, MindSource.LEARNED) }) {
            val old = before.copy(source = source, requested = false)
            assertNull(MindFiles.stage(root, old))
            // Same on-disk schema as a candidate awaiting review before the policy change.
            File(root, "mind/.pending/${source.name}.json").apply {
                parentFile!!.mkdirs()
                writeText("""{"id":"${old.id}","folder":"places","title":"Home city","text":"Pune","source":"${source.name}","observedAt":$t}""")
            }
        }
        val content = MindFiles.content(root, t)
        assertEquals(0, content.pendingCount)
        assertEquals(MindSignal(MindSource.IMPORT, t), content.recentSignal)
        MindFiles.forgetSourceIds(root, MindSource.IMPORT, now = t)
        assertNull(MindFiles.content(root, t).recentSignal) // No previous signal to replay.
        assertTrue(File(root, "mind/episodes").listFiles()!!.isEmpty())
        assertTrue(MindFiles.pending(root, 24).isEmpty())
        assertTrue(File(root, "mind/.pending").listFiles()!!.isEmpty())
        assertTrue(MindFiles.activeMemories(root, t).isEmpty())
    }

    @Test fun silentRoutineNeedsThreeDistinctDaysWithinOneWeekAndReview() {
        val root = temp.newFolder()
        val day = 86_400_000L
        fun record(offset: Int) = MindFiles.recordEvent(root, MindFiles.SILENT_EVENT, t + offset * day)
        assertTrue(record(0))
        assertFalse(record(0))
        assertTrue(record(7)) // day zero no longer counts
        assertTrue(record(8))
        assertEquals(2, MindFiles.content(root, t + 8 * day).silentDays)
        assertTrue(MindFiles.pending(root, 1).isEmpty())
        assertTrue(record(9))
        val at = t + 9 * day
        val status = MindFiles.content(root, at)
        assertEquals(3, status.silentDays)
        assertEquals(1, status.pendingCount)
        assertTrue(status.memories.isEmpty())
        val (key, c) = MindFiles.pending(root, 24).single()
        assertEquals(MindDecision.ADD, MindFiles.consolidate(root, key, c, at).first)
        val saved = MindFiles.activeMemories(root, at).single()
        assertEquals(MindMemoryStatus.SUGGESTED, saved.status)
        assertEquals(MindSource.CONTROLS, saved.source)
        assertEquals(0, MindFiles.content(root, at).pendingCount)
        assertTrue(File(root, "mind/episodes").listFiles()!!.isEmpty()) // Observations and suggestions are not outcomes.
        assertTrue(MindFiles.activeMemories(root, at + 14 * day).isEmpty())
        assertTrue(MindFiles.deleteMemory(root, saved.id))
        assertFalse(record(10))
        assertEquals(0, MindFiles.content(root, at).silentDays)
        assertTrue(MindFiles.content(root, at).silentRoutineHidden)
    }

    @Test fun pauseAndForgetCoverRepeatedObservationsAndQueuedReview() {
        val root = temp.newFolder()
        val day = 86_400_000L
        fun record(i: Int) = MindFiles.recordEvent(root, MindFiles.SILENT_EVENT, t + i * day)
        assertTrue(record(0))
        MindFiles.setPaused(root, true)
        assertFalse(record(1))
        MindFiles.setPaused(root, false)
        assertTrue(record(2)); assertTrue(record(3))
        val (key, c) = MindFiles.pending(root, 1).single()
        MindFiles.forgetSourceIds(root, MindSource.CONTROLS, now = t + 3 * day)
        assertEquals(MindDecision.NOOP, MindFiles.consolidate(root, key, c, t + 3 * day).first)
        assertFalse(record(3)); assertTrue(record(4))
        assertEquals(1, MindFiles.content(root, t + 4 * day).silentDays)
        assertTrue(MindFiles.pending(root, 1).isEmpty())
        assertTrue(MindFiles.activeMemories(root, t + 4 * day).isEmpty())
    }

    @Test fun threeDistinctSequencesOfferOnceAndConfirmationIsNotExecution() {
        val root = MindFiles.readyRoot(temp.newFolder())
        val sequence = listOf(MindStep.SILENT_ON, MindStep.WIFI_SETTINGS)
        assertTrue(MindSkills.record(root, "one", t, sequence))
        assertFalse(MindSkills.record(root, "one", t + 1, sequence))
        assertTrue(MindSkills.record(root, "two", t + 2, sequence))
        assertTrue(MindSkills.record(root, "different", t + 3, listOf(MindStep.SILENT_ON, MindStep.BLUETOOTH_SETTINGS)))
        assertNull(MindSkills.offer(root, t + 3))
        assertTrue(MindSkills.record(root, "three", t + 4, sequence))
        val id = requireNotNull(MindSkills.offer(root, t + 4))
        assertEquals(MindSkillStatus.SUGGESTED, MindSkills.read(root).single().status)
        assertNull(MindSkills.plan(root, id))
        assertNull(MindSkills.offer(root, t + 5))
        assertTrue(MindSkills.approve(root, id))
        assertNull(MindSkills.read(root).single().lastRunAtMillis)
        assertEquals(sequence, MindSkills.plan(root, id))
        MindSkills.finish(root, id, true, t + 6)
        MindSkills.finish(root, id, false, t + 7)
        assertEquals(sequence, MindSkills.plan(root, id))
        MindSkills.finish(root, id, false, t + 8)
        val disabled = MindSkills.read(root).single()
        assertEquals(MindSkillStatus.DISABLED, disabled.status)
        assertEquals(1, disabled.successCount)
        assertEquals(2, disabled.failureCount)
        assertNotNull(disabled.disabledReason)
        assertNull(MindSkills.plan(root, id))
        assertTrue(MindSkills.delete(root, id))
        assertFalse(MindSkills.record(root, "four", t + 9, sequence))
    }

    @Test fun onlyOneProposalAtATimeAndOrderMatters() {
        val root = MindFiles.readyRoot(temp.newFolder())
        val one = listOf(MindStep.SILENT_ON, MindStep.WIFI_SETTINGS)
        val two = listOf(MindStep.SILENT_OFF, MindStep.BLUETOOTH_SETTINGS)
        assertFalse(MindSkills.record(root, "invalid", t, one.reversed()))
        repeat(3) {
            assertTrue(MindSkills.record(root, "first-$it", t + it, one))
            assertTrue(MindSkills.record(root, "second-$it", t + it, two))
        }
        val offered = requireNotNull(MindSkills.offer(root, t + 3))
        assertNull(MindSkills.offer(root, t + 4))
        assertTrue(MindSkills.delete(root, offered))
        assertNotNull(MindSkills.offer(root, t + 5))
    }
}
