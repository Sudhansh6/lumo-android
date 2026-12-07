package com.sudhansh6.lumo

import android.media.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SpeechEngineTest {
    @Test fun resamplerDownmixesAndKeepsPhaseAcrossBuffers() {
        val output = mutableListOf<Float>()
        val codec = SpeechPcm.Converter(48_000, 2, AudioFormat.ENCODING_PCM_16BIT, output::add)
        fun chunk(vararg samples: Int): ByteBuffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            samples.forEach { putShort(it.toShort()) }
            flip()
        }
        codec.accept(chunk(24_576, 8_192, 0, 16_384))
        assertTrue(output.isEmpty())
        codec.accept(chunk(0, -8_192))
        assertEquals(listOf((0.5f + 0.25f - 0.125f) / 3), output)
    }

    @Test fun liveRunsOffTheSuppliedSampleCountAndReplacesPartials() {
        var calls = 0
        val session = SpeechLiveSession { _, _, _ -> if (++calls < 3) "hello" else "hello there" }
        val first = ShortArray(SpeechPcm.RATE * 6 / 5 + 100)
        assertNull(session.acceptPcm16(first, SpeechPcm.RATE * 4 / 5 - 1))
        assertEquals("hello", session.acceptPcm16(first, 1))
        assertNull(session.acceptPcm16(first, SpeechPcm.RATE * 6 / 5))
        assertEquals("hello there", session.acceptPcm16(first, SpeechPcm.RATE * 6 / 5))
        assertEquals("hello there", session.finish())
        session.close()
    }

    @Test fun liveCommitsWindowsAndKeepsTheRemainingSamples() {
        val counts = mutableListOf<Int>()
        val session = SpeechLiveSession { _, count, partial ->
            assertTrue(partial)
            counts.add(count)
            "word"
        }
        val frames = ShortArray(SpeechPcm.RATE * 4)
        assertEquals("word", session.acceptPcm16(frames))
        assertEquals("word word", session.finish())
        assertEquals(frames.size, counts.takeLast(2).sum())
        session.close()
        assertFalse(counts.isEmpty())
    }
}
