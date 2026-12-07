package com.sudhansh6.lumo

import java.io.File
import java.util.Locale

/** Pure UI state for Lumo's camera and its review card. The activity drives it; VideoNoteStateTest covers it. */
data class VideoNoteState(
    val phase: Phase = Phase.STARTING,
    val elapsedMs: Long = 0,
    val hasFlash: Boolean = false,
    val torch: Boolean = false,
    val confirmingCancel: Boolean = false,
    val clip: File? = null,
    val saved: Boolean = false,
    val transcript: String = "",
    val liveText: String = ""
) {
    enum class Phase { STARTING, PREVIEW, BUSY, RECORDING, FINALIZING, REVIEW, CLOSING }

    val cancelNeedsConfirm: Boolean
        get() = phase == Phase.RECORDING && elapsedMs > VoiceNoteState.CONFIRM_DISCARD_AFTER_MS

    /** Camera availability changed; only the camera phases react to it. */
    fun withCamera(hasFlash: Boolean, busy: Boolean): VideoNoteState = when (phase) {
        Phase.STARTING, Phase.PREVIEW, Phase.BUSY -> copy(hasFlash = hasFlash, torch = torch && hasFlash, phase = if (busy) Phase.BUSY else Phase.PREVIEW)
        else -> copy(hasFlash = hasFlash)
    }

    internal fun withLiveText(text: String, locked: Boolean): VideoNoteState =
        copy(liveText = text.trim().takeIf { phase == Phase.RECORDING && !locked }.orEmpty())

    companion object {
        /** iOS camera style: "00:00:12". */
        fun clock(elapsedMs: Long): String {
            val s = elapsedMs / 1000
            return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        }

        /** The transcription pipeline writes `<media>.txt` beside the clip and reports that path. */
        fun transcriptPath(mediaRelative: String): String = mediaRelative.substringBeforeLast('.') + ".txt"
    }
}
