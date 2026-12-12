package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.Base64

/** Reasons are classified, never copied from an untrusted close reason or response body. */
internal enum class LiveFailure(val message: String) {
    QUOTA("Gemini’s Live quota is exhausted."), UNAVAILABLE("Gemini Live is temporarily unavailable."),
    ACCESS("The provider denied this key access to Live audio."),
    KEY("Gemini rejected the configured key."), MODEL("This key has no compatible Gemini Live audio model."),
    SETUP("Gemini Live didn’t finish connecting."), REJECTED("Gemini rejected the Live setup."),
    CLOSED("Gemini closed the Live connection."), NETWORK("Couldn’t reach Gemini Live."),
    RESPONSE("Gemini didn’t send a spoken reply."), FORMAT("Gemini sent an unsupported audio format."),
    OUTPUT("Couldn’t play Live audio."), MEDIA_MUTED("Media volume is muted. Turn it up and retry."),
    FOCUS("Live couldn’t get audio focus."), MIC("Couldn’t start the microphone."),
    CONSENT("Live microphone permission is off."), PROVIDER("Configure a Gemini key to use Live."),
    BACKPRESSURE("Live audio couldn’t keep up."),
    MIND("The local Mind couldn’t start this voice session.");

    companion object {
        fun server(code: Int, reason: String = "", fallback: LiveFailure = REJECTED): LiveFailure {
            val text = reason.lowercase(java.util.Locale.ROOT)
            return when {
                code == 429 || "resource_exhausted" in text || "resource exhausted" in text || "quota" in text || "rate limit" in text -> QUOTA
                code == 503 || code == 1011 || code == 1012 || code == 1013 || "unavailable" in text || "overload" in text -> UNAVAILABLE
                code == 401 || code == 403 || "unauthenticated" in text || "permission_denied" in text || "api key" in text -> KEY
                code == 404 || "not found" in text && "model" in text || "not supported" in text && "model" in text -> MODEL
                code == 1002 || code == 1003 || code == 1007 || code == 1008 || code == 400 -> REJECTED
                else -> fallback
            }
        }
    }
}

internal enum class LiveStage {
    MODEL_SELECTED, SOCKET_OPEN, SETUP_SENT, SETUP_COMPLETE, MIC_FRAMES, AUDIO_CHUNKS,
    TRACK_PLAYING_PCM16_MONO_MEDIA, TURN_COMPLETE, CLOSED, FAILURE
}

/** WebSocket audio/lifecycle boundary, shared by OkHttp and the fake-socket unit tests. */
internal class LiveWire(
    private val listener: GeminiLiveClient.Listener,
    private val stage: (LiveStage, Int?, Int?, LiveFailure?) -> Unit
) {
    @Volatile var ready = false
        private set
    private var count = 0
    @Volatile var micFrames = 0
        private set
    @Volatile private var ended = false

    fun open(send: (String) -> Boolean, setup: () -> String) {
        if (ended) return
        stage(LiveStage.SOCKET_OPEN, null, null, null)
        if (send(setup())) stage(LiveStage.SETUP_SENT, null, null, null) else fail(LiveFailure.NETWORK)
    }

    /** Parse the real wire envelope; the caller handles transcripts and tools before playback dispatch. */
    fun receive(raw: String, onContent: (JsonObject, JsonObject?) -> Unit = { _, _ -> }) {
        val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return
        (root["error"] as? JsonObject)?.let { error ->
            val code = (error["code"] as? JsonPrimitive)?.intOrNull ?: -1
            fail(LiveFailure.server(code, error.text("status") + " " + error.text("message")), code)
            return
        }
        if (root["setupComplete"] is JsonObject) setupComplete()
        if (!ready || ended) return
        val server = root["serverContent"] as? JsonObject
        onContent(root, server)
        if (server == null || server.flag("interrupted")) return
        val parts = ((server["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
        for (part in parts) {
            val item = part as? JsonObject ?: continue
            val inline = (item["inlineData"] ?: item["inline_data"]) as? JsonObject ?: continue
            audio(inline.text("mimeType").ifBlank { inline.text("mime_type") }, inline.text("data"))
        }
        if (server.flag("turnComplete")) turnComplete()
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.content.orEmpty()
    private fun JsonObject.flag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true

    @Synchronized private fun setupComplete() {
        if (ended || ready) return
        ready = true
        stage(LiveStage.SETUP_COMPLETE, null, null, null)
        listener.onSetupComplete()
    }

    fun micFrameSent() {
        val total = ++micFrames
        if (total == 1 || total % 50 == 0) stage(LiveStage.MIC_FRAMES, total, null, null)
    }

    private fun audio(mime: String, encoded: String) {
        if (!ready || ended || !mime.startsWith("audio/", ignoreCase = true)) return
        val parts = mime.split(';').map(String::trim)
        val rate = parts.drop(1).firstOrNull { it.startsWith("rate=", true) }
        if (!parts[0].equals("audio/pcm", true) || rate != null && rate.substringAfter('=').toIntOrNull() != LiveAudioFormat.OUTPUT_RATE) {
            fail(LiveFailure.FORMAT); return
        }
        val pcm = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
        if (pcm == null || pcm.isEmpty() || pcm.size % 2 != 0) { fail(LiveFailure.FORMAT); return }
        count++
        if (count == 1 || count % 20 == 0) stage(LiveStage.AUDIO_CHUNKS, count, null, null)
        listener.onAudio(pcm)
    }

    private fun turnComplete() {
        if (!ready || ended) return
        stage(LiveStage.MIC_FRAMES, micFrames, null, null)
        stage(LiveStage.AUDIO_CHUNKS, count, null, null)
        stage(LiveStage.TURN_COMPLETE, null, null, null)
        listener.onTurnComplete()
    }

    @Synchronized fun closed(code: Int, reason: String) {
        if (ended) return
        val failure = LiveFailure.server(code, reason, if (ready) LiveFailure.CLOSED else LiveFailure.REJECTED)
        stage(LiveStage.CLOSED, null, code, failure)
        fail(failure, code)
    }

    @Synchronized fun fail(failure: LiveFailure, code: Int? = null) {
        if (ended) return
        ready = false
        ended = true
        stage(LiveStage.FAILURE, null, code, failure)
        listener.onFailure(failure)
    }

    companion object {
        private val modelName = Regex("models/[A-Za-z0-9._-]{1,100}")

        fun setupMessage(model: String, instruction: JsonArray, declarations: JsonArray): String = buildJsonObject {
            put("setup", buildJsonObject {
                put("model", model)
                put("generationConfig", buildJsonObject {
                    put("responseModalities", JsonArray(listOf(JsonPrimitive("AUDIO"))))
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject {
                            put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", "Aoede") })
                        })
                    })
                })
                // Provider VAD receives the post-consent stream; local VAD must not gate it.
                put("realtimeInputConfig", buildJsonObject { put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS") })
                put("inputAudioTranscription", buildJsonObject {})
                put("outputAudioTranscription", buildJsonObject {})
                put("systemInstruction", buildJsonObject { put("parts", instruction) })
                put("tools", JsonArray(listOf(buildJsonObject { put("functionDeclarations", declarations) })))
            })
        }.toString()
        fun modelPage(raw: String): Pair<List<String>, String?> {
            val page = Json.parseToJsonElement(raw) as JsonObject
            val ids = (page["models"] as? JsonArray).orEmpty().mapNotNull { entry ->
                val model = entry as? JsonObject ?: return@mapNotNull null
                val methods = (model["supportedGenerationMethods"] as? JsonArray).orEmpty()
                if (methods.none { (it as? JsonPrimitive)?.content == "bidiGenerateContent" }) return@mapNotNull null
                (model["name"] as? JsonPrimitive)?.content?.takeIf(modelName::matches)
            }
            return ids to (page["nextPageToken"] as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
        }

        fun selectModel(ids: List<String>, preferred: String? = null): String? {
            if (preferred != null) return preferred.takeIf { it in ids }
            return ids.distinct().sortedWith(compareByDescending<String> {
            when {
                it == "models/gemini-3.8-live" -> 3
                "native-audio" in it || "-live" in it && "extended-thinking" !in it -> 2
                "audio" in it -> 1
                else -> 0
            }
            }.thenByDescending { it }).firstOrNull()
        }
    }
}
