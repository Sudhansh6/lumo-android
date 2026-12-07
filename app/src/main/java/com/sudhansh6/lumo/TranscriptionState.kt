package com.sudhansh6.lumo

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class TranscriptionState(
    val status: String,
    val attempts: Int,
    val lastError: String,
    val at: Long,
    val retryAfterAt: Long = 0L
)

object TranscriptionStateMachine {
    const val DONE = "done"
    const val NO_SPEECH = "no_speech"
    const val FAILED = "failed"
    const val MAX_ATTEMPTS = 3
    const val MIN_MEDIA_BYTES = 8 * 1024L
    const val MIN_DURATION_MS = 1_500L

    fun shouldQueue(state: TranscriptionState?, now: Long): Boolean = when (state?.status) {
        DONE, NO_SPEECH -> false
        FAILED -> state.attempts < MAX_ATTEMPTS && now >= state.retryAfterAt
        else -> true
    }

    fun success(attempts: Int, now: Long) = TranscriptionState(DONE, attempts.coerceAtLeast(1), "", now)

    fun noSpeech(attempts: Int, now: Long) = TranscriptionState(NO_SPEECH, attempts.coerceAtLeast(0), "", now)

    fun failure(previousAttempts: Int, errorCode: String, now: Long, retryAt: Long = Long.MAX_VALUE): TranscriptionState {
        val attempts = (previousAttempts + 1).coerceAtMost(MAX_ATTEMPTS)
        return TranscriptionState(FAILED, attempts, safeErrorCode(errorCode), now, retryAt)
    }

    fun localRetryAt(previousAttempts: Int, now: Long): Long = when (previousAttempts) {
        0 -> now + 60_000L
        1 -> now + 600_000L
        else -> Long.MAX_VALUE
    }

    private fun safeErrorCode(value: String): String = value.lowercase()
        .filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        .take(80)
        .ifBlank { "transcription_error" }
}

object TranscriptionStateStore {
    private val json = Json { ignoreUnknownKeys = true }

    fun sidecar(media: File): File = File(media.parentFile ?: File("."), "${media.nameWithoutExtension}.transcript.json")

    fun read(media: File): TranscriptionState? {
        val file = sidecar(media)
        return if (file.isFile) runCatching { json.decodeFromString<TranscriptionState>(file.readText()) }.getOrNull() else null
    }

    fun write(media: File, state: TranscriptionState) {
        MemoryStore.writeAtomically(sidecar(media), json.encodeToString(state))
    }
}
