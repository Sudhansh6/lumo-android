package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * In-process publish/subscribe bus for context events.
 * Owned by the orchestrator chat, which may extend it (persistence, hooks).
 * Keep publish() and events stable: other modules call them.
 */
data class LumoEvent(
    /** Dotted topic, e.g. "notification.posted", "calendar.changed", "note.saved". */
    val type: String,
    /** Small JSON-serializable payload; never put secrets here. */
    val payload: Map<String, String> = emptyMap(),
    val at: Long = System.currentTimeMillis()
)

object LumoBus {
    private val flow = MutableSharedFlow<LumoEvent>(extraBufferCapacity = 64)
    @Volatile private var appContext: Context? = null

    fun attach(context: Context) { appContext = context.applicationContext }
    val events: SharedFlow<LumoEvent> = flow.asSharedFlow()

    fun publish(event: LumoEvent) {
        appContext?.let { OrchestratorStore.recordEvent(it.filesDir, event) }
        Milestone.of(event.type)?.let { runCatching { LumoLog.record(LogEvent.MILESTONE, state = it) } }
        flow.tryEmit(event)
    }

    internal fun invalidateDisplay(type: String) { flow.tryEmit(LumoEvent(type)) }

    fun publish(type: String, vararg payload: Pair<String, String>) = publish(LumoEvent(type, payload.toMap()))
}

/**
 * The bus topics docs/e2e.sh asserts on, logged as `MILESTONE state=<name>`: a fixed name only, never
 * the payload, so a functional test can see a note save or an Ask turn complete without reading content.
 */
internal enum class Milestone(val topic: String) {
    NOTE_SAVED("note.saved"), NOTE_EDITED("note.edited"), NOTE_DELETED("note.deleted"),
    TRANSCRIPT_READY("transcript.ready"), ASK_TURN("ask.turn"),
    NOTIFICATION_FEED("notification.feed.changed"), NOTIFICATION_REMOVED("notification.removed");

    companion object {
        fun of(topic: String): Milestone? = entries.firstOrNull { it.topic == topic }
    }
}
