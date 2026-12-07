package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.Base64

/** GA protocol (not the beta flat session schema). Called serially by the transport. */
internal class OpenAiLiveWire(
    private val listener: GeminiLiveClient.Listener,
    private val send: (String) -> Unit,
    private val fail: (LiveFailure) -> Unit
) {
    var ready = false
        private set
    private val resampler = Mic16To24()
    private var clearing = false
    private var turn: String? = null
    private var requested: String? = null
    private var response: String? = null
    // Server-acknowledged responses only, never socket opens or microphone frames. Correlation IDs stay in memory.
    private val receipts = linkedMapOf<String, Long>()
    private var sessionModel = MODEL
    private var mayHavePlayback = false
    private val input = Caption(listener::onInputTranscription)
    private val output = Caption(listener::onOutputTranscription)

    /** Do not permit server-side session defaults to silently change format, VAD or tool scope. */
    fun receive(raw: String) {
        if (raw.length > MAX_EVENT_CHARS) { fail(LiveFailure.BACKPRESSURE); return }
        val event = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return fail(LiveFailure.FORMAT)
        val kind = event.text("type")
        if (kind == "error") {
            val error = event.obj("error")
            // A cancel can race response.done on a full-duplex socket. Ignore only this operation's error.
            if (error?.text("event_id")?.startsWith("lumo_cancel_") == true &&
                error.text("code") in setOf("response_cancel_not_active", "response_cancel_not_found")) return
            fail(serverFailure(error?.text("code").orEmpty())); return
        }
        if (kind == "session.created" || kind == "session.updated") {
            if (!compatible(event.obj("session"))) return fail(LiveFailure.SETUP)
            sessionModel = event.obj("session")?.text("model") ?: MODEL
            if (!ready) { ready = true; listener.onSetupComplete() }
            return
        }
        if (!ready) return
        val item = event.id("item_id")
        when (kind) {
            "input_audio_buffer.cleared" -> clearing = false
            "input_audio_buffer.speech_started" -> if (!clearing && item != null && item != turn) {
                interrupt()
                turn = item
                input.reset()
            }
            "conversation.item.input_audio_transcription.delta" -> if (item != null && item == turn) {
                input.delta(event.text("delta"))
            }
            "conversation.item.input_audio_transcription.completed" -> if (item != null && item == turn) {
                // Transcription runs independently of generation. Request the response *after* this callback,
                // otherwise a late user caption starts a second exchange in LiveConversation.
                turn = null
                if (!input.finish(event.text("transcript"))) return
                requested = item
                send(message("response.create") {
                    put("response", buildJsonObject {
                        put("conversation", "none")
                        put("metadata", buildJsonObject { put("turn", item) })
                        put("input", buildJsonArray { add(buildJsonObject { put("type", "item_reference"); put("id", item) }) })
                    })
                })
            }
            "conversation.item.input_audio_transcription.failed" -> if (item != null && item == turn) fail(LiveFailure.RESPONSE)
            "response.created" -> {
                val created = event.obj("response") ?: return
                val id = created.id("id") ?: return
                val owner = created.obj("metadata")?.id("turn")
                if (requested == null || requested != owner) { cancel(id); return }
                if (receipts.size == 8) receipts.remove(receipts.keys.first())?.let { ModelAnalytics.book.end(it, CallOutcome.STOPPED) }
                receipts[id] = ModelAnalytics.book.begin(UsageProvider.OPENAI, sessionModel, UsageTag(UsageFeature.VOICE, UsageOrigin.USER))
                requested = null
                response = id
                output.reset()
            }
            "response.output_audio.delta" -> if (matches(event)) {
                val encoded = event.text("delta")
                val pcm = if (encoded.length <= MAX_PCM_BYTES / 3 * 4) {
                    runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
                } else null
                if (pcm == null || pcm.isEmpty() || pcm.size % 2 != 0) return fail(LiveFailure.FORMAT)
                mayHavePlayback = true
                listener.onAudio(pcm)
            }
            "response.output_audio_transcript.delta" -> if (matches(event)) output.delta(event.text("delta"))
            "response.output_audio_transcript.done" -> if (matches(event)) output.finish(event.text("transcript"))
            "response.done" -> {
                val done = event.obj("response") ?: return
                val doneId = done.id("id") ?: return
                receipts.remove(doneId)?.let { id -> ModelAnalytics.book.end(id, when (done.text("status")) {
                    "completed" -> CallOutcome.OK
                    "cancelled" -> CallOutcome.STOPPED
                    else -> CallOutcome.ERROR
                }, AiUsage.openAi(done.obj("usage"))) }
                if (response == null || response != doneId) return
                response = null
                output.reset()
                when (done.text("status")) {
                    "completed" -> listener.onTurnComplete()
                    "cancelled" -> { mayHavePlayback = false; listener.onInterrupted() }
                    else -> fail(LiveFailure.RESPONSE)
                }
            }
            // Never surface server tool directives or send tool output, history, or local notes.
        }
    }

    private fun matches(event: JsonObject) = response != null && response == event.id("response_id")

    private fun interrupt() {
        // This includes already-generated responses still queued in AudioTrack. The listener flushes them.
        // Responses are out-of-band: no unheard assistant item exists in the conversation to truncate.
        if (requested != null || response != null || mayHavePlayback) listener.onInterrupted()
        requested = null
        response?.let(::cancel)
        response = null
        mayHavePlayback = false
        output.reset()
    }

    private fun cancel(id: String) = send(message("response.cancel") { put("response_id", id); put("event_id", "lumo_cancel_$id") })

    fun append(frame: ByteArray): Boolean {
        if (!ready || clearing || frame.size !in 2..6_400 || frame.size % 2 != 0) return false
        val pcm = resampler.convert(frame)
        send(message("input_audio_buffer.append") { put("audio", Base64.getEncoder().encodeToString(pcm)) })
        return true
    }

    fun endAudioStream() {
        turn = null
        input.reset()
        resampler.reset()
        if (!ready || clearing) return
        // Mute is not a turn commit. Discard the uncommitted utterance; a reply already requested may finish.
        clearing = true
        send(message("input_audio_buffer.clear"))
    }

    fun clear(outcome: CallOutcome = CallOutcome.STOPPED) {
        receipts.values.forEach { ModelAnalytics.book.end(it, outcome) }; receipts.clear()
        ready = false; clearing = false; mayHavePlayback = false
        turn = null; requested = null; response = null
        resampler.reset(); input.reset(); output.reset()
    }

    /** GA deltas are increments; .done is a *snapshot*, never a final delta. The UI's merge is append-only. */
    private inner class Caption(private val emit: (String, Boolean) -> Unit) {
        private val partial = StringBuilder()
        private var finished = false
        fun delta(text: String) {
            if (finished || text.isEmpty()) return
            if (partial.length + text.length > MAX_CAPTION_CHARS) return fail(LiveFailure.FORMAT)
            // Prefix with the current UI tail so repeated tokens are not mistaken for cumulative chunks.
            val previous = partial.toString().trimStart().takeLast(LiveConversation.MAX_CHARS)
            partial.append(text)
            emit(previous + text, false)
        }
        fun finish(text: String): Boolean {
            if (finished) return false
            // The listener cannot retract streamed text. Fail closed on an inconsistent final snapshot
            // rather than saving a wrong caption or appending a second copy of the utterance.
            if (text.length > MAX_CAPTION_CHARS || !text.startsWith(partial)) {
                fail(LiveFailure.FORMAT); return false
            }
            finished = true
            val previous = partial.toString().trimStart().takeLast(LiveConversation.MAX_CHARS)
            emit(previous + text.substring(partial.length), true)
            partial.clear()
            return true
        }
        fun reset() { finished = false; partial.clear() }
    }

    companion object {
        const val MODEL = "gpt-realtime"
        const val SESSION_MINUTES = 60L
        const val SECRET_SECONDS = 60
        private const val MAX_EVENT_CHARS = 256 * 1024
        private const val MAX_CAPTION_CHARS = 32 * 1024
        private const val MAX_PCM_BYTES = 96_000 // LiveSpeaker's bounded queue entry size.
        private val ID = Regex("[A-Za-z0-9_:-]{1,128}")
        private val MODEL_ID = Regex("gpt-realtime(?:-[0-9]{4}-[0-9]{2}-[0-9]{2})?")
        private val format = buildJsonObject { put("type", "audio/pcm"); put("rate", 24_000) }
        val session = buildJsonObject {
            put("type", "realtime"); put("model", MODEL)
            put("output_modalities", JsonArray(listOf(JsonPrimitive("audio"))))
            put("instructions", "You are Lumo. Answer the current spoken turn briefly and naturally. You have no access to apps, notes, tools or earlier conversations.")
            put("max_output_tokens", 1024)
            put("tool_choice", "none"); put("tools", JsonArray(emptyList()))
            put("audio", buildJsonObject {
                put("input", buildJsonObject {
                    put("format", format)
                    put("transcription", buildJsonObject { put("model", "gpt-4o-mini-transcribe") })
                    put("turn_detection", buildJsonObject {
                        put("type", "server_vad"); put("create_response", false); put("interrupt_response", false)
                    })
                })
                put("output", buildJsonObject { put("format", format); put("voice", "marin") })
            })
        }
        internal fun serverFailure(code: String, status: Int = 0): LiveFailure = when (code) {
            "rate_limit_exceeded", "insufficient_quota" -> LiveFailure.QUOTA
            "invalid_api_key", "invalid_client_secret" -> LiveFailure.KEY
            "model_not_found", "unsupported_model" -> LiveFailure.MODEL
            "insufficient_permissions", "permission_denied" -> LiveFailure.ACCESS
            "session_expired" -> LiveFailure.CLOSED
            else -> if (status == 403) LiveFailure.ACCESS else LiveFailure.server(status)
        }

        fun mintBody() = buildJsonObject {
            put("expires_after", buildJsonObject { put("anchor", "created_at"); put("seconds", SECRET_SECONDS) }); put("session", session)
        }.toString()

        private fun compatible(s: JsonObject?): Boolean {
            val audio = s?.obj("audio") ?: return false
            val input = audio.obj("input") ?: return false
            val vad = input.obj("turn_detection") ?: return false
            return s.text("type") == "realtime" && MODEL_ID.matches(s.text("model")) &&
                s["output_modalities"] == session["output_modalities"] && s.text("tool_choice") == "none" &&
                s["tools"] == session["tools"] && listOf(input, audio.obj("output")).all {
                    val fmt = it?.obj("format")
                    fmt?.text("type") == "audio/pcm" && (fmt["rate"] as? JsonPrimitive)?.intOrNull == 24_000
                } && input.obj("transcription")?.text("model") == "gpt-4o-mini-transcribe" && vad.text("type") == "server_vad" &&
                (vad["create_response"] as? JsonPrimitive)?.booleanOrNull == false && (vad["interrupt_response"] as? JsonPrimitive)?.booleanOrNull == false
        }
        private fun message(type: String, fields: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) =
            buildJsonObject { put("type", type); fields() }.toString()
        private fun JsonObject.obj(key: String) = get(key) as? JsonObject
        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        private fun JsonObject.id(key: String) = text(key).takeIf(ID::matches)
    }
}

/** Stateful 3:2 linear interpolation. A one-input-sample delay avoids reading ahead across frame boundaries. */
internal class Mic16To24 {
    private var last: Int? = null
    private var phase = 0 // sub-sample thirds; emit every two thirds of an input sample interval
    fun reset() { last = null; phase = 0 }
    fun convert(pcm: ByteArray): ByteArray {
        require(pcm.size in 2..6_400 && pcm.size % 2 == 0)
        val samples = pcm.size / 2
        val bytes = ByteArray(((samples * 3 + 1 - phase) / 2) * 2)
        var out = 0
        for (i in pcm.indices step 2) {
            val current = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)
            val previous = last ?: current
            while (phase < 3) {
                val sample = (previous * (3 - phase) + current * phase) / 3
                bytes[out++] = sample.toByte(); bytes[out++] = (sample shr 8).toByte()
                phase += 2
            }
            phase -= 3
            last = current
        }
        return bytes
    }
}
