package com.sudhansh6.lumo

/** Control plane only: no audio, captions, tool arguments, or search results are retained here. */
@ConsistentCopyVisibility
internal data class SpeechConversationState private constructor(
    val connection: Connection = Connection.IDLE,
    val socketEpoch: Long = 0,
    val outputEpoch: Long = 0,
    val turn: Turn = Turn.LISTENING,
    val muted: Boolean = false,
    val reconnects: Int = 0,
    val pendingTools: Set<String> = emptySet(),
    private val endOfSpeechMs: Long? = null
) {
    enum class Connection { IDLE, CONNECTING, STREAMING, OFFLINE, ENDED }
    enum class Turn { LISTENING, USER_SPEAKING, WAITING_FOR_REPLY, PLAYING_REPLY }

    sealed interface Event {
        data object StartOnline : Event
        data object StartOffline : Event
        data class SetupComplete(val epoch: Long) : Event
        data class Disconnected(val epoch: Long, val canReconnect: Boolean) : Event
        data class SetMuted(val muted: Boolean) : Event
        data object SpeechStarted : Event
        data class SpeechEnded(val nowMs: Long) : Event
        /** Provider VAD may recognize a turn the local meter/VAD did not. */
        data class ServerReplyStarted(val epoch: Long) : Event
        /** Timestamp at the output boundary, not at WebSocket frame receipt. */
        data class AudioStarted(val epoch: Long, val output: Long, val nowMs: Long) : Event
        data class ServerInterrupted(val epoch: Long, val output: Long) : Event
        data class ReplyDrained(val epoch: Long, val output: Long) : Event
        data class ToolStarted(val epoch: Long, val output: Long, val id: String) : Event
        data class ToolFinished(val epoch: Long, val output: Long, val id: String) : Event
        data object End : Event
    }

    data class Transition(
        val state: SpeechConversationState,
        /** True when both the pending playback queue and the AudioTrack must be flushed. */
        val stopPlayback: Boolean = false,
        /** Present once per reply, only if a matching local end-of-speech was measured. */
        val firstAudioMs: Long? = null
    )

    val maySendMic: Boolean get() = connection == Connection.STREAMING && !muted
    val mayCaptureMic: Boolean get() = maySendMic ||
        (connection == Connection.OFFLINE && !muted && turn != Turn.PLAYING_REPLY)

    fun acceptsReply(epoch: Long, output: Long): Boolean =
        isCurrentReply(epoch, output) && turn in setOf(Turn.WAITING_FOR_REPLY, Turn.PLAYING_REPLY)

    fun step(event: Event): Transition = when (event) {
        Event.StartOnline -> if (connection != Connection.IDLE) unchanged() else
            Transition(copy(connection = Connection.CONNECTING, socketEpoch = socketEpoch + 1))
        Event.StartOffline -> when (connection) {
            Connection.IDLE, Connection.CONNECTING, Connection.STREAMING -> changeConnection(Connection.OFFLINE)
            else -> unchanged()
        }
        is Event.SetupComplete -> if (connection != Connection.CONNECTING || socketEpoch != event.epoch) unchanged()
            else Transition(copy(connection = Connection.STREAMING))
        is Event.Disconnected -> if (connection !in setOf(Connection.CONNECTING, Connection.STREAMING) || socketEpoch != event.epoch) unchanged()
            else if (event.canReconnect && reconnects == 0) changeConnection(Connection.CONNECTING, reconnects = 1)
            else changeConnection(Connection.OFFLINE)
        is Event.SetMuted -> if (connection in setOf(Connection.IDLE, Connection.ENDED) || event.muted == muted) unchanged()
            else Transition(copy(muted = event.muted, turn = if (event.muted && turn == Turn.USER_SPEAKING) Turn.LISTENING else turn))
        Event.SpeechStarted -> if (!mayCaptureMic || turn == Turn.USER_SPEAKING) unchanged() else interrupt(Turn.USER_SPEAKING)
        is Event.SpeechEnded -> if (!mayCaptureMic || turn != Turn.USER_SPEAKING) unchanged()
            else Transition(copy(turn = Turn.WAITING_FOR_REPLY, endOfSpeechMs = event.nowMs))
        is Event.ServerReplyStarted -> if (connection == Connection.STREAMING && socketEpoch == event.epoch &&
            (turn == Turn.LISTENING || turn == Turn.USER_SPEAKING)) Transition(copy(turn = Turn.WAITING_FOR_REPLY)) else unchanged()
        is Event.AudioStarted -> if (!acceptsReply(event.epoch, event.output) || turn != Turn.WAITING_FOR_REPLY) unchanged()
            else Transition(copy(turn = Turn.PLAYING_REPLY, endOfSpeechMs = null), firstAudioMs = endOfSpeechMs?.let { (event.nowMs - it).takeIf { ms -> ms >= 0 } })
        is Event.ServerInterrupted -> if (connection != Connection.STREAMING || !acceptsReply(event.epoch, event.output)) unchanged()
            else interrupt(Turn.LISTENING)
        is Event.ReplyDrained -> if (!acceptsReply(event.epoch, event.output)) unchanged()
            else Transition(copy(turn = Turn.LISTENING, pendingTools = emptySet(), endOfSpeechMs = null))
        is Event.ToolStarted -> if (connection != Connection.STREAMING || !acceptsReply(event.epoch, event.output) ||
            event.id.isBlank() || event.id in pendingTools || pendingTools.size >= MAX_PENDING_TOOLS) unchanged()
            else Transition(copy(pendingTools = pendingTools + event.id))
        is Event.ToolFinished -> if (!isCurrentReply(event.epoch, event.output) || event.id !in pendingTools) unchanged()
            else Transition(copy(pendingTools = pendingTools - event.id))
        Event.End -> if (connection == Connection.ENDED) unchanged() else changeConnection(Connection.ENDED)
    }

    private fun isCurrentReply(epoch: Long, output: Long) =
        (connection == Connection.STREAMING || connection == Connection.OFFLINE) && socketEpoch == epoch && outputEpoch == output

    private fun interrupt(next: Turn) = Transition(copy(
        outputEpoch = outputEpoch + 1, turn = next, pendingTools = emptySet(), endOfSpeechMs = null
    ), stopPlayback = turn == Turn.PLAYING_REPLY || turn == Turn.WAITING_FOR_REPLY)

    private fun changeConnection(next: Connection, reconnects: Int = this.reconnects) = Transition(copy(
        connection = next, socketEpoch = socketEpoch + 1, outputEpoch = outputEpoch + 1,
        turn = Turn.LISTENING, reconnects = reconnects, pendingTools = emptySet(), endOfSpeechMs = null
    ), stopPlayback = connection == Connection.STREAMING || connection == Connection.OFFLINE)

    private fun unchanged() = Transition(this)

    companion object {
        private const val MAX_PENDING_TOOLS = 8
        fun idle() = SpeechConversationState()
    }
}
