package com.sudhansh6.lumo

import com.sudhansh6.lumo.SpeechConversationState.Connection
import com.sudhansh6.lumo.SpeechConversationState.Event
import com.sudhansh6.lumo.SpeechConversationState.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechConversationStateTest {
    @Test fun micDoesNotStreamBeforeSetupAndMuteDoesNotEndTheSession() {
        val connecting = SpeechConversationState.idle().step(Event.StartOnline).state
        assertEquals(Connection.CONNECTING, connecting.connection)
        assertFalse(connecting.maySendMic)
        assertEquals(connecting, connecting.step(Event.SetupComplete(connecting.socketEpoch - 1)).state)
        val open = connecting.step(Event.SetupComplete(connecting.socketEpoch)).state
        assertTrue(open.maySendMic)
        val muted = open.step(Event.SetMuted(true)).state
        assertEquals(Connection.STREAMING, muted.connection)
        assertFalse(muted.maySendMic)
        assertTrue(muted.step(Event.SetMuted(false)).state.maySendMic)
    }

    @Test fun latencyIsMeasuredOnceAtPlaybackNotOnTheSocket() {
        val waiting = waiting()
        val played = waiting.step(Event.AudioStarted(waiting.socketEpoch, waiting.outputEpoch, 1_184))
        assertEquals(Turn.PLAYING_REPLY, played.state.turn)
        assertEquals(184L, played.firstAudioMs)
        assertNull(played.state.step(Event.AudioStarted(waiting.socketEpoch, waiting.outputEpoch, 1_200)).firstAudioMs)
        assertEquals(Turn.LISTENING, played.state.step(Event.ReplyDrained(waiting.socketEpoch, waiting.outputEpoch)).state.turn)
    }

    @Test fun localBargeInInvalidatesQueuedPlaybackAndPendingTools() {
        val waiting = waiting()
        val tagged = waiting.step(Event.ToolStarted(waiting.socketEpoch, waiting.outputEpoch, "call-1")).state
        val played = tagged.step(Event.AudioStarted(tagged.socketEpoch, tagged.outputEpoch, 1_200)).state
        val cut = played.step(Event.SpeechStarted)
        assertTrue(cut.stopPlayback)
        assertEquals(Turn.USER_SPEAKING, cut.state.turn)
        assertTrue(cut.state.pendingTools.isEmpty())
        assertTrue(cut.state.maySendMic)
        assertFalse(cut.state.acceptsReply(played.socketEpoch, played.outputEpoch))
        assertEquals(cut.state, cut.state.step(Event.ToolFinished(played.socketEpoch, played.outputEpoch, "call-1")).state)
        assertEquals(cut.state, cut.state.step(Event.ServerInterrupted(played.socketEpoch, played.outputEpoch)).state)
    }

    @Test fun serverInterruptFlushesAndMakesDuplicateInterruptInert() {
        val waiting = waiting()
        val event = Event.ServerInterrupted(waiting.socketEpoch, waiting.outputEpoch)
        val cut = waiting.step(event)
        assertTrue(cut.stopPlayback)
        assertEquals(Turn.LISTENING, cut.state.turn)
        assertFalse(cut.state.step(event).stopPlayback)
    }

    @Test fun aToolCanCompleteOnlyUnderItsOriginalTurnAndConnection() {
        val waiting = waiting()
        val started = Event.ToolStarted(waiting.socketEpoch, waiting.outputEpoch, "call-1")
        val tool = waiting.step(started).state
        assertEquals(setOf("call-1"), tool.pendingTools)
        assertEquals(tool, tool.step(started).state)
        assertEquals(tool, tool.step(Event.ToolFinished(waiting.socketEpoch + 1, waiting.outputEpoch, "call-1")).state)
        assertTrue(tool.step(Event.ToolFinished(waiting.socketEpoch, waiting.outputEpoch, "call-1")).state.pendingTools.isEmpty())
    }

    @Test fun reconnectRequiresFreshSetupThenFailureFallsBackAndEndIsTerminal() {
        val waiting = waiting()
        val disconnected = waiting.step(Event.Disconnected(waiting.socketEpoch, canReconnect = true))
        assertTrue(disconnected.stopPlayback)
        val reconnecting = disconnected.state
        assertEquals(1, reconnecting.reconnects)
        assertFalse(reconnecting.maySendMic)
        assertEquals(reconnecting, reconnecting.step(Event.SetupComplete(waiting.socketEpoch)).state)
        val restored = reconnecting.step(Event.SetupComplete(reconnecting.socketEpoch)).state
        assertTrue(restored.maySendMic)
        val offline = restored.step(Event.Disconnected(restored.socketEpoch, canReconnect = true)).state
        assertEquals(Connection.OFFLINE, offline.connection)
        assertFalse(offline.maySendMic)
        val ended = offline.step(Event.End).state
        assertEquals(Connection.ENDED, ended.connection)
        assertFalse(ended.mayCaptureMic)
        assertEquals(ended, ended.step(Event.StartOnline).state)
        assertEquals(ended, ended.step(Event.SetupComplete(restored.socketEpoch)).state)
    }

    @Test fun offlineIsHalfDuplexAndNeverAcceptsCloudTools() {
        val ready = SpeechConversationState.idle().step(Event.StartOffline).state
        assertTrue(ready.mayCaptureMic)
        val waiting = ready.step(Event.SpeechStarted).state.step(Event.SpeechEnded(1_000)).state
        val tool = waiting.step(Event.ToolStarted(waiting.socketEpoch, waiting.outputEpoch, "cloud"))
        assertEquals(waiting, tool.state)
        val speaking = waiting.step(Event.AudioStarted(waiting.socketEpoch, waiting.outputEpoch, 1_450)).state
        assertFalse(speaking.mayCaptureMic)
        assertEquals(speaking, speaking.step(Event.SpeechStarted).state)
        assertTrue(speaking.step(Event.ReplyDrained(waiting.socketEpoch, waiting.outputEpoch)).state.mayCaptureMic)
    }

    @Test fun vadUsesRecentPreRollAndEndsAtLastVoicedFrame() {
        val vad = LiveVad()
        val silence = ByteArray(640)
        val speech = ByteArray(640) { if (it % 2 == 0) 0 else 8 }
        repeat(10) { assertFalse(vad.frame(silence, it * 20L).start) }
        assertFalse(vad.frame(speech, 200L).start)
        val onset = vad.frame(speech, 220L)
        assertTrue(onset.start)
        assertEquals(5, onset.frames.size)
        assertTrue(onset.frames.takeLast(2).all { it === speech })
        assertNull(vad.frame(speech, 240L).endedAtMs)
        assertNull(vad.frame(silence, 659L).endedAtMs)
        assertEquals(240L, vad.frame(silence, 660L).endedAtMs)
        assertTrue(vad.frame(silence, 680L).frames.isEmpty())
    }

    @Test fun clearingVadDiscardsBufferedMicFrames() {
        val vad = LiveVad()
        val first = ByteArray(640) { if (it % 2 == 0) 0 else 8 }
        val next = first.copyOf()
        vad.frame(first, 20L)
        vad.clear()
        assertFalse(vad.frame(next, 40L).start)
        val onset = vad.frame(next, 60L)
        assertTrue(onset.start)
        assertEquals(2, onset.frames.size)
        assertTrue(onset.frames.all { it === next })
    }

    private fun waiting(): SpeechConversationState {
        val start = SpeechConversationState.idle().step(Event.StartOnline).state
        return start.step(Event.SetupComplete(start.socketEpoch)).state.step(Event.SpeechStarted).state
            .step(Event.SpeechEnded(1_000)).state
    }
}
