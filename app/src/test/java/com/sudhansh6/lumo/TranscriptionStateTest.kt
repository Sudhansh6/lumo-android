package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptionStateTest {
    @Test
    fun completedAndNoSpeechStatesAreTerminal() {
        val done = TranscriptionStateMachine.success(1, 10_000L)
        val noSpeech = TranscriptionStateMachine.noSpeech(0, 10_000L)
        assertFalse(TranscriptionStateMachine.shouldQueue(done, Long.MAX_VALUE))
        assertFalse(TranscriptionStateMachine.shouldQueue(noSpeech, Long.MAX_VALUE))
        assertEquals(TranscriptionStateMachine.DONE, done.status)
        assertEquals(TranscriptionStateMachine.NO_SPEECH, noSpeech.status)
    }

    @Test
    fun failuresBackOffAndStopAfterThreeAttempts() {
        val first = TranscriptionStateMachine.failure(0, "transcription_error", 1_000L, TranscriptionStateMachine.localRetryAt(0, 1_000L))
        assertEquals(1, first.attempts)
        assertEquals(61_000L, first.retryAfterAt)
        assertFalse(TranscriptionStateMachine.shouldQueue(first, 60_999L))
        assertTrue(TranscriptionStateMachine.shouldQueue(first, first.retryAfterAt))

        val second = TranscriptionStateMachine.failure(first.attempts, "transcription_error", first.retryAfterAt, TranscriptionStateMachine.localRetryAt(first.attempts, first.retryAfterAt))
        assertEquals(10 * 60_000L, second.retryAfterAt - second.at)
        assertTrue(TranscriptionStateMachine.shouldQueue(second, second.retryAfterAt))

        val third = TranscriptionStateMachine.failure(second.attempts, "transcription_error", second.retryAfterAt, TranscriptionStateMachine.localRetryAt(second.attempts, second.retryAfterAt))
        assertEquals(TranscriptionStateMachine.MAX_ATTEMPTS, third.attempts)
        assertFalse(TranscriptionStateMachine.shouldQueue(third, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, third.retryAfterAt)
    }

    @Test
    fun retryAfterHeaderSupportsSecondsAndHttpDate() {
        assertEquals(60_000L, GeminiClient.parseRetryAfterMillis("60", 1_000L))
        assertEquals(60_000L, GeminiClient.parseRetryAfterMillis("Thu, 01 Jan 1970 00:02:00 GMT", 60_000L))
    }

    @Test
    fun stateUsesTranscriptSidecarBesideMedia() {
        assertEquals("clip.transcript.json", TranscriptionStateStore.sidecar(java.io.File("/tmp/voice/clip.m4a")).name)
    }

    @Test
    fun shortOrTinyMediaThresholdsAreExplicit() {
        assertEquals(1_500L, TranscriptionStateMachine.MIN_DURATION_MS)
        assertEquals(8 * 1024L, TranscriptionStateMachine.MIN_MEDIA_BYTES)
    }
}
