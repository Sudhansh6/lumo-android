package com.sudhansh6.lumo

import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10

/** Pure UI state for the voice-note sheet. The activity drives it; VoiceNoteStateTest covers it. */
data class VoiceNoteState(
    val phase: Phase = Phase.STARTING,
    val elapsedMs: Long = 0,
    val levels: List<Float> = emptyList(),
    /** The live transcriber's full current text; each update replaces it. */
    val liveText: String = "",
    val confirmingCancel: Boolean = false
) {
    enum class Phase { STARTING, RECORDING, PAUSED, UNAVAILABLE, CLOSING }

    val active: Boolean get() = phase == Phase.RECORDING || phase == Phase.PAUSED

    /** Cancel discards at once for short takes; longer ones ask first. */
    val cancelNeedsConfirm: Boolean get() = elapsedMs > CONFIRM_DISCARD_AFTER_MS

    fun withFrame(level: Float, elapsedMs: Long): VoiceNoteState =
        copy(levels = (levels + level).takeLast(MAX_LEVELS), elapsedMs = elapsedMs)

    companion object {
        const val CONFIRM_DISCARD_AFTER_MS = 10_000L
        const val MAX_LEVELS = 96
        private const val FLOOR_DB = 50.0

        /** Peak amplitude (0..32767) → 0..1 on a log scale with a -50 dB floor. */
        fun level(amplitude: Int): Float {
            if (amplitude <= 0) return 0f
            val db = 20 * log10(amplitude.coerceAtMost(32_767) / 32_767.0)
            return ((db + FLOOR_DB) / FLOOR_DB).coerceIn(0.0, 1.0).toFloat()
        }

        fun peak(samples: ShortArray, count: Int): Int {
            var max = 0
            for (i in 0 until count) max = maxOf(max, abs(samples[i].toInt()))
            return max
        }

        /** 48 kHz → 16 kHz for the live transcriber: average each group of three samples (a cheap low-pass). */
        fun downsample3(samples: ShortArray, count: Int): ShortArray =
            ShortArray(count / 3) { i -> ((samples[3 * i] + samples[3 * i + 1] + samples[3 * i + 2]) / 3).toShort() }

        /** "0:07.3", "12:40.0": tenths, like Voice Memos, without hours noise. */
        fun format(elapsedMs: Long): String {
            val tenths = elapsedMs / 100
            val seconds = tenths / 10
            return String.format(Locale.US, "%d:%02d.%d", seconds / 60, seconds % 60, tenths % 10)
        }
    }
}
