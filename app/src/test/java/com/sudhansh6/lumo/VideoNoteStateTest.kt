package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VideoNoteStateTest {
    @Test
    fun clockIsHoursMinutesSeconds() {
        assertEquals("00:00:00", VideoNoteState.clock(999))
        assertEquals("00:01:05", VideoNoteState.clock(65_400))
        assertEquals("01:02:03", VideoNoteState.clock(3_723_000))
    }

    @Test
    fun cameraBusyOnlyMovesCameraPhases() {
        val preview = VideoNoteState(phase = VideoNoteState.Phase.PREVIEW, torch = true, hasFlash = true)
        assertEquals(VideoNoteState.Phase.BUSY, preview.withCamera(hasFlash = true, busy = true).phase)
        assertEquals(VideoNoteState.Phase.PREVIEW, preview.withCamera(hasFlash = true, busy = true).withCamera(true, busy = false).phase)
        assertFalse(preview.withCamera(hasFlash = false, busy = false).torch) // front camera: no light
        val review = VideoNoteState(phase = VideoNoteState.Phase.REVIEW, clip = File("x.mp4"))
        assertEquals(VideoNoteState.Phase.REVIEW, review.withCamera(hasFlash = true, busy = true).phase)
    }

    @Test
    fun cancelConfirmsLongTakesOnly() {
        assertFalse(VideoNoteState(phase = VideoNoteState.Phase.RECORDING, elapsedMs = 9_000).cancelNeedsConfirm)
        assertTrue(VideoNoteState(phase = VideoNoteState.Phase.RECORDING, elapsedMs = 11_000).cancelNeedsConfirm)
        assertFalse(VideoNoteState(phase = VideoNoteState.Phase.PREVIEW, elapsedMs = 11_000).cancelNeedsConfirm)
    }

    @Test
    fun captionsReplaceThePartialAndNeverShowOutsideUnlockedRecording() {
        val recording = VideoNoteState(phase = VideoNoteState.Phase.RECORDING)
        val first = recording.withLiveText(" bon ", locked = false)
        assertEquals("bon", first.liveText)
        assertEquals("bonjour", first.withLiveText("bonjour", locked = false).liveText)
        assertEquals("", first.withLiveText("bonjour", locked = true).liveText)
        assertEquals("", first.copy(phase = VideoNoteState.Phase.FINALIZING).withLiveText("late", locked = false).liveText)
    }

    @Test
    fun transcriptPathSitsBesideTheClip() {
        assertEquals("notes/video/20261119-010203-004.txt", VideoNoteState.transcriptPath("notes/video/20261119-010203-004.mp4"))
    }
}
