package com.sudhansh6.lumo

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Fixed, payload-free reasons; neither source identifiers nor content go in the work record. */
internal enum class LauncherWake {
    START, SOURCE, CLOCK, ARRIVAL, CONFIG, HEARTBEAT;

    companion object {
        fun from(topic: String): LauncherWake? = MindPolicy.launcherWake(topic)
    }
}

/** A durable, coalesced invalidation for the launcher, separate from the diagnostic event history. */
internal class LauncherMaintenance(private val directory: File) {
    @Serializable
    data class State(
        val generation: Long = 0, val completed: Long = 0, val reasons: Set<LauncherWake> = emptySet(),
        val verifiedRevision: Long? = null, val active: Active? = null, val mindAppliedAt: Long? = null, val quietBackoff: Boolean = false,
        // Older checkpoints saved only the union. Preserve that union on recovery rather than guessing which wakes are new.
        val queuedReasons: Set<LauncherWake>? = null
    )
    @Serializable
    data class Active(val generation: Long, val reasons: Set<LauncherWake>, val id: String, val created: Long,
        val revision: Long, val completion: MindCompanionWire.Kind? = null)
    data class Work(val generation: Long, val reasons: Set<LauncherWake>)

    private val file = File(directory, "launcher-maintenance.json")
    private var cached: State? = null
    private var running: Long? = null

    @Synchronized fun state(): State = cached ?: read().also { cached = it }

    @Synchronized fun request(reason: LauncherWake) {
        val before = state()
        // After a restart an active job may have already committed its local effects. A new
        // event can't join that job even when its in-process lease hasn't been reacquired.
        val captured = maxOf(running ?: before.completed, before.active?.generation ?: before.completed)
        val pending = if (before.generation > captured) before.queuedReasons ?: before.reasons else emptySet()
        if (reason in pending) return
        save(before.copy(generation = before.generation + 1, reasons = before.reasons + reason,
            queuedReasons = (pending + reason).takeIf { captured > before.completed }))
    }

    @Synchronized fun begin(): Work? {
        val before = state()
        if (running != null || before.generation == before.completed) return null
        val work = before.active?.let { Work(it.generation, it.reasons) } ?: Work(before.generation, before.reasons)
        running = work.generation
        return work
    }

    @Synchronized fun complete(work: Work, revision: Long, appliedAt: Long? = null, quietBackoff: Boolean = false) {
        check(work.generation == running)
        val before = state()
        save(before.copy(completed = work.generation,
            verifiedRevision = revision.takeIf { it >= 0 } ?: before.verifiedRevision, active = null,
            mindAppliedAt = appliedAt ?: before.mindAppliedAt, quietBackoff = quietBackoff,
            reasons = if (work.generation == before.generation) emptySet() else before.queuedReasons ?: before.reasons,
            queuedReasons = null))
        running = null
    }

    @Synchronized fun release(work: Work) {
        if (running == work.generation) running = null
    }

    /** Renderer and worker read the same saved policy; callbacks may only acknowledge the snapshot they used. */
    suspend fun runNext(config: UiConfigStore, reconcile: suspend (UiConfigSnapshot, Set<LauncherWake>) -> Unit): Boolean {
        val work = begin() ?: return false
        try {
            val snapshot = config.load()
            reconcile(snapshot, work.reasons)
            complete(work, snapshot.revision)
        } finally {
            release(work)
        }
        return true
    }

    enum class Progress { EMPTY, WAITING, ADVANCED }

    /** The durable inbox coalesces later wakes while this exact job crosses process boundaries.
     * Local effects are checkpointed before acknowledging Pi; an interrupted uncommitted evaluation may retry.
     */
    suspend fun runInMind(
        config: UiConfigStore,
        unlocked: () -> Boolean,
        now: () -> Long,
        step: suspend (MindCompanionWire.Wake) -> MindCompanionWire.Outcome?,
        reconcile: suspend (UiConfigSnapshot, Set<LauncherWake>) -> Boolean,
    ): Progress {
        if (!unlocked()) return Progress.WAITING
        val work = begin() ?: return Progress.EMPTY
        try {
            val snapshot = config.load()
            if (!unlocked()) return Progress.WAITING
            val active = prepare(work, snapshot.revision, now())
            if (!LocalMindJob.live(active.created, now())) {
                request(LauncherWake.CLOCK)
                complete(work, -1)
                return Progress.ADVANCED
            }
            val purpose = MindCompanionWire.Purpose.HOME_JOB
            fun frame(kind: MindCompanionWire.Kind) = LocalMindJob.frame(active.id, active.created, purpose, kind, now())
            val admitted = step(frame(MindCompanionWire.Kind.HOME_BEGIN)) ?: return Progress.WAITING
            fun completeFrom(terminal: MindCompanionWire.Kind, result: MindCompanionWire.Outcome): Progress {
                val backoff = result == MindCompanionWire.Outcome.HOME_BACKOFF
                if (result.name != terminal.name && !(terminal == MindCompanionWire.Kind.HOME_QUIET && backoff))
                    return Progress.WAITING
                val applied = terminal != MindCompanionWire.Kind.HOME_SUPERSEDED
                complete(work, if (applied) active.revision else -1, appliedAt = now().takeIf { applied }, quietBackoff = backoff)
                return Progress.ADVANCED
            }
            when (admitted) {
                MindCompanionWire.Outcome.HOME_APPLIED, MindCompanionWire.Outcome.HOME_QUIET,
                MindCompanionWire.Outcome.HOME_BACKOFF, MindCompanionWire.Outcome.HOME_SUPERSEDED -> {
                    return completeFrom(active.completion ?: return Progress.WAITING, admitted)
                }
                MindCompanionWire.Outcome.RUN_LOCAL -> Unit
                else -> return Progress.WAITING
            }
            var terminal = active.completion
            if (terminal == null) {
                if (!unlocked()) return Progress.WAITING
                val before = config.load()
                if (!unlocked()) return Progress.WAITING
                terminal = if (before.revision == active.revision) {
                    val useful = reconcile(before, active.reasons)
                    if (config.load().revision != active.revision) MindCompanionWire.Kind.HOME_SUPERSEDED
                    else if (!useful && active.reasons == setOf(LauncherWake.SOURCE)) MindCompanionWire.Kind.HOME_QUIET
                    else MindCompanionWire.Kind.HOME_APPLIED
                } else MindCompanionWire.Kind.HOME_SUPERSEDED
                if (terminal == MindCompanionWire.Kind.HOME_SUPERSEDED) request(LauncherWake.CONFIG)
                checkpoint(work, active.copy(completion = terminal))
            }
            if (!unlocked()) return Progress.WAITING
            return completeFrom(terminal, step(frame(terminal)) ?: return Progress.WAITING)
        } finally {
            release(work)
        }
    }

    @Synchronized
    private fun prepare(work: Work, revision: Long, at: Long): Active {
        check(running == work.generation)
        val before = state()
        return before.active ?: Active(work.generation, work.reasons, UUID.randomUUID().toString(), at, revision).also {
            save(before.copy(active = it,
                queuedReasons = before.queuedReasons.takeIf { before.generation > work.generation }))
        }
    }

    @Synchronized
    private fun checkpoint(work: Work, active: Active) {
        check(running == work.generation && state().active?.id == active.id)
        save(state().copy(active = active))
    }

    private fun read(): State {
        if (!file.isFile) return State()
        return try {
            require(file.length() in 1..4096)
            Json.decodeFromString<State>(file.readText()).also {
                require(it.completed in 0..it.generation && it.generation < Long.MAX_VALUE &&
                    (it.generation > it.completed) == it.reasons.isNotEmpty() &&
                    (it.verifiedRevision == null || it.verifiedRevision >= 0) && (it.mindAppliedAt == null || it.mindAppliedAt > 0))
                it.active?.let { row ->
                    require(row.generation in (it.completed + 1)..it.generation && row.reasons.isNotEmpty() &&
                        row.reasons.all { reason -> reason in it.reasons } && row.created > 0 && row.revision >= 0 &&
                        UUID.fromString(row.id).let { id -> id.toString() == row.id && id.version() == 4 } &&
                        row.completion in setOf(null, MindCompanionWire.Kind.HOME_APPLIED, MindCompanionWire.Kind.HOME_QUIET, MindCompanionWire.Kind.HOME_SUPERSEDED))
                }
            }
        } catch (_: IllegalArgumentException) {
            // This is derived work, not user policy. An invalid checkpoint triggers a fresh reconciliation.
            State(generation = 1, reasons = setOf(LauncherWake.START))
        }
    }

    @Throws(IOException::class)
    private fun save(next: State) {
        check(directory.isDirectory || directory.mkdirs())
        val temp = File.createTempFile("launcher-maintenance-", ".tmp", directory)
        try {
            FileOutputStream(temp).use {
                it.write(Json.encodeToString(State.serializer(), next).encodeToByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            cached = next
        } finally {
            temp.delete()
        }
    }
}
