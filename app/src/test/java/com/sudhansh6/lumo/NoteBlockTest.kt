package com.sudhansh6.lumo

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalBlockTest {
    @Test fun jsonRoundTripKeepsStableIdAndMedia() {
        val original = JournalBlock(id = "voice-123", kind = NoteKind.VOICE, text = "A transcript", createdAt = 12L, updatedAt = 15L, mediaPath = "notes/voice/voice-123.m4a")
        val decoded = Json.decodeFromString<JournalBlock>(Json.encodeToString(original))
        assertEquals(original, decoded)
        assertEquals("voice-123", decoded.copy(text = "edited").id)
    }

    @Test fun searchableTextIncludesTranscriptAndMediaName() {
        val block = JournalBlock(id = "v1", kind = NoteKind.VOICE, text = "team meeting", mediaPath = "notes/voice/recording-1.m4a")
        assertTrue(block.searchableText.contains("team meeting"))
        assertTrue(block.searchableText.contains("recording-1.m4a"))
    }
}
