package com.sudhansh6.lumo

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Fixed, payload-free reasons; neither source identifiers nor content go in the work record. */
internal enum class LauncherWake {
    START, SOURCE, CLOCK, ARRIVAL, CONFIG;

    companion object {
        fun from(topic: String): LauncherWake? = when (topic) {
            "notification.posted", "notification.removed", "notification.feed.changed", "calendar.changed",
            "note.saved", "note.edited", "notes.synced", "note.deleted", "notes.imported", "transcript.ready",
            "battery.outing.changed", "recipes.changed", "context.web", "context.email", WEB_SOURCES_EVENT -> SOURCE
            "clock.changed", "time.tick" -> CLOCK
            "device.arrived" -> ARRIVAL
            "launcher.config.changed" -> CONFIG
            else -> null
        }
    }
}

/** A durable, coalesced invalidation for the launcher, separate from the diagnostic event history. */
internal class LauncherMaintenance(private val directory: File) {
    @Serializable
    data class State(
        val generation: Long = 0, val completed: Long = 0, val reasons: Set<LauncherWake> = emptySet(),
        val verifiedRevision: Long? = null
    )
    data class Work(val generation: Long, val reasons: Set<LauncherWake>)

    private val file = File(directory, "launcher-maintenance.json")
    private var cached: State? = null
    private var running: Long? = null

    @Synchronized fun state(): State = cached ?: read().also { cached = it }

    @Synchronized fun request(reason: LauncherWake) {
        val before = state()
        if (before.generation > before.completed && reason in before.reasons && running != before.generation) return
        save(before.copy(generation = before.generation + 1, reasons = before.reasons + reason))
    }

    @Synchronized fun begin(): Work? {
        val before = state()
        if (running != null || before.generation == before.completed) return null
        running = before.generation
        return Work(before.generation, before.reasons)
    }

    @Synchronized fun complete(work: Work, revision: Long) {
        check(work.generation == running)
        val before = state()
        save(before.copy(completed = work.generation, verifiedRevision = revision,
            reasons = if (work.generation == before.generation) emptySet() else before.reasons))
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

    private fun read(): State {
        if (!file.isFile) return State()
        return try {
            require(file.length() in 1..4096)
            Json.decodeFromString<State>(file.readText()).also {
                require(it.completed in 0..it.generation && it.generation < Long.MAX_VALUE &&
                    (it.generation > it.completed) == it.reasons.isNotEmpty() &&
                    (it.verifiedRevision == null || it.verifiedRevision >= 0))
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
