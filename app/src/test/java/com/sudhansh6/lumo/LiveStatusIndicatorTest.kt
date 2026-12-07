package com.sudhansh6.lumo

import com.sudhansh6.lumo.SpeechConversationState.Connection
import com.sudhansh6.lumo.SpeechConversationState.Turn
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveStatusIndicatorTest {
    @Test fun `marks listening and replies only in a connected or offline session`() {
        for (connection in listOf(Connection.STREAMING, Connection.OFFLINE)) {
            assertTrue(liveStatusShowsAiDot(connection, Turn.LISTENING, muted = false))
            assertTrue(liveStatusShowsAiDot(connection, Turn.USER_SPEAKING, muted = false))
            assertTrue(liveStatusShowsAiDot(connection, Turn.WAITING_FOR_REPLY, muted = true))
            assertTrue(liveStatusShowsAiDot(connection, Turn.PLAYING_REPLY, muted = true))
            assertFalse(liveStatusShowsAiDot(connection, Turn.LISTENING, muted = true))
        }
        for (connection in listOf(Connection.IDLE, Connection.CONNECTING, Connection.ENDED)) {
            assertFalse(liveStatusShowsAiDot(connection, Turn.LISTENING, muted = false))
        }
    }
}
