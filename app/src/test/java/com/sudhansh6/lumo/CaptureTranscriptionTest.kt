package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CaptureTranscriptionTest {
    @Test fun `stereo CameraX PCM is copied and resampled for the shared live session`() {
        val fake = FakeSession()
        val partials = mutableListOf<String>()
        val open = CountDownLatch(1)
        val tap = CaptureTranscription({ check(open.await(2, TimeUnit.SECONDS)); fake }, partials::add)
        val pcm = ByteBuffer.allocate(48_000 / 50 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(48_000 / 50) { pcm.putShort(12_000); pcm.putShort(4_000) }
        pcm.flip()
        tap.offer(pcm.asReadOnlyBuffer(), 48_000, 2)
        pcm.putShort(0, 0) // Encoder reuses its buffer; the queued PCM must not alias it.
        open.countDown()
        assertEquals(SpeechTranscript("नमस्ते", "hi"), tap.finish())
        assertEquals(listOf("नमस्ते"), partials)
        assertEquals(List(320) { 8_000.toShort() }, fake.samples)
        assertTrue(fake.closed.await(1, TimeUnit.SECONDS))
    }

    @Test fun `voice uses its mono frames and preserves final detected language`() {
        val fake = FakeSession()
        val tap = CaptureTranscription({ fake }) {}
        tap.offer(shortArrayOf(123, -456, 789), 2)
        assertEquals(SpeechTranscript("नमस्ते", "hi"), tap.finish())
        assertEquals(listOf<Short>(123, -456), fake.samples)
    }

    @Test fun `overflow does not produce an authoritative partial transcript`() {
        val open = CountDownLatch(1)
        val tap = CaptureTranscription({ open.await(); FakeSession() }) {}
        try {
            repeat(101) { tap.offer(shortArrayOf(123), 1) }
            assertNull(tap.finish())
        } finally { open.countDown(); tap.cancel() }
    }

    @Test fun `caption window keeps the newest characters without breaking a surrogate pair`() {
        val text = "prefix😀" + "a".repeat(2042) + "नमस्ते"
        assertEquals("a".repeat(2042) + "नमस्ते", captionTail(text))
        assertTrue(captionTail("😀" + "a".repeat(2047)).first() == 'a')
    }

    private class FakeSession : LiveTranscriber {
        val samples = mutableListOf<Short>()
        val closed = CountDownLatch(1)
        override val language = "hi"
        override fun acceptPcm16(samples: ShortArray, sampleCount: Int): String {
            this.samples.addAll(samples.take(sampleCount))
            return "नमस्ते"
        }
        override fun finish() = "नमस्ते"
        override fun close() = closed.countDown()
    }
}
