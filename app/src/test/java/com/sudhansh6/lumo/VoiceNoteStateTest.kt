package com.sudhansh6.lumo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceNoteStateTest {
    @Test
    fun cancelConfirmsOnlyAfterTenSeconds() {
        assertFalse(VoiceNoteState(elapsedMs = 10_000).cancelNeedsConfirm)
        assertTrue(VoiceNoteState(elapsedMs = 10_001).cancelNeedsConfirm)
    }

    @Test
    fun framesUpdateElapsedAndKeepALimitedWaveform() {
        var s = VoiceNoteState()
        repeat(VoiceNoteState.MAX_LEVELS + 5) { i -> s = s.withFrame(0.5f, (i + 1) * 40L) }
        assertEquals(VoiceNoteState.MAX_LEVELS, s.levels.size)
        assertEquals((VoiceNoteState.MAX_LEVELS + 5) * 40L, s.elapsedMs)
    }

    @Test
    fun levelsAreLogScaled() {
        assertEquals(0f, VoiceNoteState.level(0), 0f)
        assertEquals(1f, VoiceNoteState.level(32_767), 0.001f)
        assertEquals(1f, VoiceNoteState.level(32_768), 0.001f) // |Short.MIN_VALUE|
        assertEquals(0.6f, VoiceNoteState.level(3_277), 0.01f) // -20 dB
    }

    @Test
    fun peakUsesOnlyValidSamples() {
        val pcm = shortArrayOf(10, -300, 200, Short.MIN_VALUE)
        assertEquals(300, VoiceNoteState.peak(pcm, 3))
        assertEquals(32_768, VoiceNoteState.peak(pcm, 4))
    }

    @Test
    fun downsampleAveragesTriplesFor16kHz() {
        val pcm = shortArrayOf(3, 6, 9, -30, -30, -30, 1000, 1000)
        assertArrayEquals(shortArrayOf(6, -30), VoiceNoteState.downsample3(pcm, pcm.size))
        assertArrayEquals(shortArrayOf(6), VoiceNoteState.downsample3(pcm, 5))
        val loud = ShortArray(3) { Short.MAX_VALUE }
        assertArrayEquals(shortArrayOf(Short.MAX_VALUE), VoiceNoteState.downsample3(loud, 3)) // no overflow
    }

    @Test
    fun timerShowsTenths() {
        assertEquals("0:00.0", VoiceNoteState.format(0))
        assertEquals("0:07.3", VoiceNoteState.format(7_349))
        assertEquals("12:40.0", VoiceNoteState.format(760_000))
    }
}
