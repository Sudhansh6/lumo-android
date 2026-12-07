package com.sudhansh6.lumo

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.log10
import kotlin.math.sqrt

/** One exchange in a Live session: what the user said and what Lumo answered. */
data class LiveExchange(val user: String = "", val model: String = "")

/**
 * Accumulates Gemini Live transcription chunks into exchanges. The Live screen shows the last [keep].
 * Chunks normally arrive as deltas; a chunk that repeats everything so far (cumulative delivery) replaces it.
 * Not thread-safe: call from the main thread, as the Live listener does.
 */
class LiveConversation(private val keep: Int = 2) {
    private val exchanges = ArrayDeque<LiveExchange>()
    private var turnOpen = false

    val visible: List<LiveExchange> get() = exchanges.toList()
    val currentUser: String get() = exchanges.lastOrNull()?.user.orEmpty()

    fun input(chunk: String) {
        val last = exchanges.lastOrNull()
        if (last == null || !turnOpen || last.model.isNotEmpty()) start()
        replaceLast { it.copy(user = mergeTranscript(it.user, chunk)) }
    }

    fun output(chunk: String) {
        if (exchanges.isEmpty() || !turnOpen) start()
        replaceLast { it.copy(model = mergeTranscript(it.model, chunk)) }
    }

    /** The model finished its reply; the next words start a new exchange. */
    fun turnComplete() { turnOpen = false }

    fun clear() { exchanges.clear(); turnOpen = false }

    private fun start() {
        exchanges.addLast(LiveExchange())
        while (exchanges.size > keep) exchanges.removeFirst()
        turnOpen = true
    }

    private fun replaceLast(change: (LiveExchange) -> LiveExchange) {
        exchanges[exchanges.lastIndex] = change(exchanges.last())
    }

    companion object { const val MAX_CHARS = 1_200 }
}

internal fun mergeTranscript(current: String, chunk: String): String {
    if (chunk.isEmpty()) return current
    val merged = when {
        current.isEmpty() -> chunk.trimStart()
        chunk.trimStart().startsWith(current) -> chunk.trimStart()
        else -> current + chunk
    }
    return merged.takeLast(LiveConversation.MAX_CHARS)
}

/** The last [max] characters of [text], cut at a word boundary and led by an ellipsis, so the newest words stay on screen. */
internal fun liveTail(text: String, max: Int): String {
    val clean = text.trim()
    if (clean.length <= max) return clean
    val cut = clean.takeLast(max)
    val space = cut.indexOf(' ')
    return "…" + if (space in 0 until max / 3) cut.substring(space + 1) else cut
}

/** Root-mean-square of little-endian PCM16 samples. */
internal fun pcmRms(pcm: ByteArray, count: Int = pcm.size): Double {
    val end = minOf(count, pcm.size) and 1.inv()
    if (end < 2) return 0.0
    var squares = 0.0
    var offset = 0
    while (offset < end) {
        val sample = (pcm[offset].toInt() and 0xff) or (pcm[offset + 1].toInt() shl 8)
        squares += sample * sample.toDouble()
        offset += 2
    }
    return sqrt(squares / (end / 2))
}

/** Loudness for the Live orb: -60 dBFS (silence) → 0, -12 dBFS (loud speech) → 1. */
internal fun pcmLevel(pcm: ByteArray, count: Int = pcm.size): Float {
    val rms = pcmRms(pcm, count)
    if (rms < 1.0) return 0f
    val db = 20 * log10(rms / 32_768.0)
    return ((db + 60) / 48).toFloat().coerceIn(0f, 1f)
}

enum class LiveCardKind { TICKET, DAY, ITEM }

/** A typed card Live shows while the user talks (a booking, a calendar day, a saved item). Never free HTML. */
data class LiveCard(val kind: LiveCardKind, val title: String, val detail: String = "", val meta: String = "", val search: String = "") {
    val key: String get() = "${kind.name}:${title.lowercase()}"
}

/** Session-only card stack for Live, newest first. Memory only, so nothing private outlives the session. */
object LiveCards {
    const val MAX = 3
    private val state = MutableStateFlow<List<LiveCard>>(emptyList())
    val cards: StateFlow<List<LiveCard>> = state.asStateFlow()

    fun show(incoming: List<LiveCard>): Boolean {
        val fresh = incoming.filter { it.title.isNotBlank() }
        if (fresh.isEmpty()) return false
        state.value = stack(state.value, fresh)
        return true
    }

    fun clear() { state.value = emptyList() }

    internal fun stack(current: List<LiveCard>, incoming: List<LiveCard>): List<LiveCard> =
        (incoming + current).distinctBy { it.key }.take(MAX)
}
