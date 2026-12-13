package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A local projection of observed steps, not an input, queue, grant, or store for job identity. */
internal object MindBackbone {
    const val LIMIT = 48
    const val AGE = 24L * 60 * 60 * 1000
    private const val KEY = "history"
    private val changed = MutableStateFlow(0L)
    val changes = changed.asStateFlow()
    private val pending by lazy {
        Channel<Pair<Context, Entry>>(capacity = LIMIT, onBufferOverflow = BufferOverflow.DROP_OLDEST).also { channel ->
            CoroutineScope(Dispatchers.IO).launch {
                for ((context, entry) in channel) save(context, entry)
            }
        }
    }

    @Serializable
    enum class Client(val label: String) {
        AGENT("Agent"), VOICE("Voice"), HOME("Home"), SOURCES("Sources"), LEARNING("Learning")
    }

    @Serializable
    enum class Trigger(val label: String) {
        REQUEST("Request"), HEARTBEAT("Heartbeat"), SOURCE("Context changed"), ARRIVAL("Arrival signal"),
        START("Launcher started"), CLOCK("Clock check"), CONFIG("Settings changed"),
        SCHEDULED("Scheduled check"), AUTOMATIC("Automatic review"), REVIEW("Review requested");

        companion object {
            fun home(wake: LauncherWake) = when (wake) {
                LauncherWake.START -> START
                LauncherWake.SOURCE -> SOURCE
                LauncherWake.CLOCK -> CLOCK
                LauncherWake.HEARTBEAT -> HEARTBEAT
                LauncherWake.ARRIVAL -> ARRIVAL
                LauncherWake.CONFIG -> CONFIG
            }
        }
    }

    @Serializable
    enum class Status(val label: String) {
        LOCAL("Handled locally"), STARTED("Started"), FINISHED("Finished"), QUIET("No change"),
        BACKOFF("Checking less often"), BLOCKED("Sign-in needed"), FAILED("Couldn’t finish"),
        SKIPPED("Skipped"), AUTHORIZED("Reasoning approved"), NOT_AUTHORIZED("Reasoning not started"),
        INTERRUPTED("Interrupted")
    }

    data class Origin(val client: Client, val triggers: Set<Trigger>)
    @Serializable
    data class Entry(val at: Long, val client: Client, val triggers: Set<Trigger>, val status: Status, val replayed: Boolean)

    fun status(outcome: MindCompanionWire.Outcome): Status? = when (outcome) {
        MindCompanionWire.Outcome.RUN_LOCAL -> Status.STARTED
        MindCompanionWire.Outcome.HOME_APPLIED, MindCompanionWire.Outcome.SOURCE_SYNCED,
        MindCompanionWire.Outcome.MEMORY_REVIEWED, MindCompanionWire.Outcome.REASON_RETURNED -> Status.FINISHED
        MindCompanionWire.Outcome.HOME_QUIET -> Status.QUIET
        MindCompanionWire.Outcome.HOME_BACKOFF -> Status.BACKOFF
        MindCompanionWire.Outcome.SOURCE_BLOCKED -> Status.BLOCKED
        MindCompanionWire.Outcome.SOURCE_FAILED -> Status.FAILED
        MindCompanionWire.Outcome.HOME_SUPERSEDED, MindCompanionWire.Outcome.SOURCE_SKIPPED,
        MindCompanionWire.Outcome.MEMORY_SKIPPED -> Status.SKIPPED
        MindCompanionWire.Outcome.REASON_PERMIT -> Status.AUTHORIZED
        MindCompanionWire.Outcome.REASON_WITHHELD -> Status.NOT_AUTHORIZED
        MindCompanionWire.Outcome.REASON_INTERRUPTED -> Status.INTERRUPTED
        else -> null
    }

    fun recent(rows: List<Entry>, now: Long): List<Entry> =
        rows.asSequence().filter { it.at in (now - AGE + 1)..now }.take(LIMIT).toList()

    fun decode(value: String?): List<Entry> = if (value.isNullOrEmpty() || value.length > 32_000) emptyList()
        else runCatching { Json.decodeFromString<List<Entry>>(value) }.getOrDefault(emptyList())

    private fun storage(context: Context) = context.getSharedPreferences("mind_backbone_view", Context.MODE_PRIVATE)

    fun read(context: Context): List<Entry> =
        if (context.phoneLocked()) emptyList()
        else recent(decode(storage(context).getString(KEY, null)), System.currentTimeMillis())

    fun local(context: Context, client: Client) =
        append(context, Origin(client, setOf(Trigger.REQUEST)), Status.LOCAL, false)

    fun record(context: Context, origin: Origin, outcome: MindCompanionWire.Outcome, replayed: Boolean) {
        status(outcome)?.let { append(context, origin, it, replayed) }
    }

    // The launcher sends only typed receipts. A slow diagnostics write cannot delay a work permit.
    private fun append(context: Context, origin: Origin, status: Status, replayed: Boolean) {
        if (origin.triggers.isEmpty() || context.phoneLocked()) return
        pending.trySend(context.applicationContext to Entry(System.currentTimeMillis(), origin.client, origin.triggers, status, replayed))
    }

    private fun save(context: Context, entry: Entry) {
        if (context.phoneLocked()) return
        runCatching {
            val storage = storage(context)
            val rows = recent(listOf(entry) + decode(storage.getString(KEY, null)), System.currentTimeMillis())
            storage.edit().putString(KEY, Json.encodeToString(rows)).apply()
            changed.value += 1
        }
    }
}
