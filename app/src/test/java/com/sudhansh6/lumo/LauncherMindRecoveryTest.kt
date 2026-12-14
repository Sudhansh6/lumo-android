package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LauncherMindRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val now = 1_800_000_010_000L
    private fun at() = now

    @Test fun aRealLedgerReopensAndFinishesWithoutRepeatingTheLocalWork() = runBlocking {
        val dir = folder.newFolder()
        val config = UiConfigStore(folder.root)
        val ledger = LauncherMaintenance(dir)
        ledger.request(LauncherWake.SOURCE)
        var calls = 0
        var first: String? = null
        val queued = ledger.runInMind(config, { true }, ::at, step = { wake ->
            when (wake.kind) {
                MindCompanionWire.Kind.HOME_BEGIN -> {
                    first = wake.occurrence
                    MindCompanionWire.Outcome.RUN_LOCAL
                }
                MindCompanionWire.Kind.HOME_APPLIED -> null // killed after durable native effect, before Pi acknowledgement
                else -> error("unexpected")
            }
        }) { _, reasons ->
            calls++
            assertEquals(setOf(LauncherWake.SOURCE), reasons)
            ledger.request(LauncherWake.CONFIG)
            ledger.request(LauncherWake.CONFIG)
            assertEquals(2L, ledger.state().generation)
            true
        }
        assertEquals(LauncherMaintenance.Progress.WAITING, queued)
        assertEquals(1, calls)
        val reopened = LauncherMaintenance(dir)
        assertEquals(first, reopened.state().active?.id)
        val advanced = reopened.runInMind(config, { true }, ::at, step = { wake ->
            assertEquals(first, wake.occurrence)
            MindCompanionWire.Outcome.valueOf(wake.kind.name.takeUnless { it == "HOME_BEGIN" } ?: "RUN_LOCAL")
        }) { _, _ -> error("Completed launcher work must not repeat") }
        assertEquals(LauncherMaintenance.Progress.ADVANCED, advanced)
        assertNull(reopened.state().active)
        assertEquals(now, reopened.state().mindAppliedAt)
        assertTrue(reopened.state().generation > reopened.state().completed)
        assertEquals(1, calls)
        assertEquals(LauncherMaintenance.Progress.ADVANCED, reopened.runInMind(config, { true }, ::at,
            step = { wake -> if (wake.kind == MindCompanionWire.Kind.HOME_BEGIN) MindCompanionWire.Outcome.RUN_LOCAL
                else MindCompanionWire.Outcome.HOME_APPLIED }) { _, reasons ->
            assertEquals(setOf(LauncherWake.CONFIG), reasons)
            true
        })
        assertEquals(reopened.state().generation, reopened.state().completed)
    }

    @Test fun sameSignalAfterClaimIsKeptButDuplicatesStillFold() = runBlocking {
        val ledger = LauncherMaintenance(folder.newFolder())
        val config = UiConfigStore(folder.root)
        ledger.request(LauncherWake.SOURCE)
        ledger.request(LauncherWake.HEARTBEAT)
        assertTrue(ledger.runNext(config) { _, reasons ->
            assertEquals(setOf(LauncherWake.SOURCE, LauncherWake.HEARTBEAT), reasons)
            ledger.request(LauncherWake.SOURCE)
            ledger.request(LauncherWake.SOURCE)
        })
        assertEquals(3L, ledger.state().generation)
        assertTrue(ledger.runNext(config) { _, reasons -> assertEquals(setOf(LauncherWake.SOURCE), reasons) })
        assertFalse(ledger.runNext(config) { _, _ -> error("duplicate follow-up wake") })
    }

    @Test fun lockDoesNotConsumeOrAdmitPendingWork() = runBlocking {
        val dir = folder.newFolder()
        val config = UiConfigStore(folder.root)
        val ledger = LauncherMaintenance(dir)
        ledger.request(LauncherWake.CLOCK)
        val before = ledger.state()
        assertEquals(LauncherMaintenance.Progress.WAITING, ledger.runInMind(config, { false }, ::at,
            step={ error("locked must not reach Pi") }) { _, _ -> error("locked must not evaluate") })
        assertEquals(before, LauncherMaintenance(dir).state())
    }
    @Test fun durableQuietDecisionLengthensOnlyRoutineSourceWorkAndSurvivesReopen() = runBlocking {
        val dir = folder.newFolder()
        val config = UiConfigStore(folder.root)
        val ledger = LauncherMaintenance(dir)
        ledger.request(LauncherWake.SOURCE)
        assertEquals(LauncherMaintenance.Progress.ADVANCED, ledger.runInMind(config, { true }, ::at,
            step = { claim ->
                if (claim.kind == MindCompanionWire.Kind.HOME_BEGIN) MindCompanionWire.Outcome.RUN_LOCAL
                else {
                    assertEquals(MindCompanionWire.Kind.HOME_QUIET, claim.kind)
                    MindCompanionWire.Outcome.HOME_BACKOFF
                }
            }) { _, _ -> false })
        val current = LauncherMaintenance(dir).state()
        assertTrue(current.quietBackoff)
        assertEquals(now, current.mindAppliedAt)
        val budget = HomeWakeBudget().also { it.started(100L) }
        assertEquals(59_900L, budget.waitFor(setOf(LauncherWake.SOURCE), 200L, current.quietBackoff))
        assertEquals(900L, budget.waitFor(setOf(LauncherWake.SOURCE, LauncherWake.CONFIG), 200L, current.quietBackoff))
        assertEquals(29_900L, budget.waitFor(setOf(LauncherWake.CLOCK), 200L, current.quietBackoff))
    }

}
