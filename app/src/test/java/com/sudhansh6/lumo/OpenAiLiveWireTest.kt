package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** Synthetic GA protocol fixtures. No sockets, credentials, microphones, or device settings. */
class OpenAiLiveWireTest {
    private class Fixture : GeminiLiveClient.Listener {
        val sent = mutableListOf<JsonObject>()
        val failures = mutableListOf<LiveFailure>()
        val callbacks = mutableListOf<String>()
        val visible = LiveConversation()
        val audio = mutableListOf<ByteArray>()
        val wire = OpenAiLiveWire(this, { sent += Json.parseToJsonElement(it).jsonObject }, { failures += it; wireReset() })
        private fun wireReset() { wire.clear() }
        override fun onSetupComplete() { callbacks += "setup" }
        override fun onInputTranscription(text: String, finished: Boolean) { visible.input(text); callbacks += "input:$finished" }
        override fun onOutputTranscription(text: String, finished: Boolean) { visible.output(text); callbacks += "output:$finished" }
        override fun onTurnComplete() { visible.turnComplete(); callbacks += "done" }
        override fun onInterrupted() { visible.turnComplete(); callbacks += "interrupt" }
        override fun onAudio(data: ByteArray) { audio += data }
        override fun onToolCalls(calls: List<LiveFunctionCall>) { throw AssertionError("No local tools") }
        fun setup() = wire.receive("""{"type":"session.created","session":${OpenAiLiveWire.session}}""")
        fun speech(id: String) = wire.receive("""{"type":"input_audio_buffer.speech_started","item_id":"$id"}""")
        fun finalInput(id: String, text: String = "hey") = wire.receive("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"$id","transcript":"$text"}""")
        fun created(resp: String, turn: String) = wire.receive("""{"type":"response.created","response":{"id":"$resp","metadata":{"turn":"$turn"}}}""")
        fun pcm(resp: String, data: String = "AAD//w==") = wire.receive("""{"type":"response.output_audio.delta","response_id":"$resp","item_id":"a","content_index":0,"delta":"$data"}""")
        fun done(resp: String, status: String) = wire.receive("""{"type":"response.done","response":{"id":"$resp","status":"$status"}}""")
        fun responding() { setup(); speech("i"); finalInput("i"); created("r", "i") }
    }

    @Test fun receiptStartsAtConfirmationAndCountsLateCancelledUsageExactlyOnce() {
        val mark = ModelAnalytics.book.state.value.calls.maxOfOrNull { it.id } ?: 0
        val f = Fixture(); f.setup(); f.speech("i"); f.finalInput("i")
        assertTrue(ModelAnalytics.book.state.value.calls.none { it.id > mark })
        f.created("r", "i"); f.speech("next")
        assertEquals(CallOutcome.RUNNING, ModelAnalytics.book.state.value.calls.first().outcome)
        repeat(2) { f.wire.receive("""{"type":"response.done","response":{"id":"r","status":"cancelled","usage":{"input_tokens":0,"total_tokens":7}}}""") }
        f.wire.clear()
        val row = ModelAnalytics.book.state.value.calls.single { it.id > mark }
        assertEquals(CallOutcome.STOPPED, row.outcome); assertEquals(AiUsage(0, totalTokens = 7), row.usage)
        assertEquals(UsageTag(UsageFeature.VOICE, UsageOrigin.USER), row.tag)
    }

    @Test fun mintAndUpgradeUseSeparateCredentialsOnlyInHeaders() {
        val mint = OpenAiLiveClient.mintRequest("synthetic-owner-key")
        assertEquals("https://api.openai.com/v1/realtime/client_secrets", mint.url.toString())
        assertEquals("POST", mint.method)
        assertEquals("Bearer synthetic-owner-key", mint.header("Authorization"))
        val obj = Json.parseToJsonElement(Buffer().also { mint.body!!.writeTo(it) }.readUtf8()).jsonObject
        assertEquals(60, obj.getValue("expires_after").jsonObject.getValue("seconds").jsonPrimitive.int)
        val session = obj.getValue("session").jsonObject
        assertEquals("gpt-realtime", session.getValue("model").jsonPrimitive.content)
        assertTrue(session.getValue("max_output_tokens").jsonPrimitive.int in 1..4096)
        assertTrue(session.getValue("tools").jsonArray.isEmpty())
        assertFalse("modalities" in session || "input_audio_format" in session || "temperature" in session)
        val audio = session.getValue("audio").jsonObject
        for (dir in listOf("input", "output")) {
            val format = audio.getValue(dir).jsonObject.getValue("format").jsonObject
            assertEquals("audio/pcm", format.getValue("type").jsonPrimitive.content)
            assertEquals(24000, format.getValue("rate").jsonPrimitive.int)
        }
        val secret = OpenAiLiveClient.clientSecret("""{"value":"ek_fixture","expires_at":160}""", 100)
        val upgrade = OpenAiLiveClient.socketRequest(requireNotNull(secret))
        // OkHttp represents the secure WS handshake as an HTTPS request.
        assertEquals("https://api.openai.com/v1/realtime?model=gpt-realtime", upgrade.url.toString())
        assertEquals("Bearer ek_fixture", upgrade.header("Authorization"))
        assertFalse(upgrade.headers.names().any { it == "OpenAI-Beta" })
        for (body in listOf("""{"client_secret":{"value":"ek_fixture"}}""", """{"value":"sk_fake","expires_at":160}""",
            """{"value":"ek_fixture","expires_at":100}""", """{"value":"ek_fixture","expires_at":99999}""")) {
            assertNull(OpenAiLiveClient.clientSecret(body, 100))
        }
        assertThrows(IllegalArgumentException::class.java) { OpenAiLiveClient.socketRequest("synthetic-owner-key") }
    }

    @Test fun explicitConsentDenialNeverIssuesARequestOrRetries() {
        val failed = mutableListOf<LiveFailure>()
        val client = OpenAiLiveClient(LumoConfig("", "", ""), object : GeminiLiveClient.Listener {
            override fun onFailure(failure: LiveFailure) { failed += failure }
        }) { false }
        client.connect(); client.connect(); client.sendPcm16(ByteArray(640)); client.close()
        assertEquals(listOf(LiveFailure.CONSENT), failed)
        assertEquals(0, client.micFramesSent)
    }

    @Test fun machineErrorsDistinguishCredentialsAccessModelsAndQuotaWithoutMessages() {
        for ((status, code, failure) in listOf(
            Triple(401, "invalid_api_key", LiveFailure.KEY),
            Triple(403, "insufficient_permissions", LiveFailure.ACCESS),
            Triple(404, "model_not_found", LiveFailure.MODEL),
            Triple(429, "insufficient_quota", LiveFailure.QUOTA),
            Triple(400, "unknown_parameter", LiveFailure.REJECTED)
        )) assertEquals(failure, OpenAiLiveClient.mintFailure(status, """{"error":{"code":"$code","message":"[Test] never log me"}}"""))
        assertEquals(LiveFailure.ACCESS, OpenAiLiveClient.mintFailure(403, "{}"))
    }

    @Test fun realSessionAcknowledgementAndFormatAreRequiredBeforeMic() {
        val f = Fixture()
        assertFalse(f.wire.append(ByteArray(640)))
        f.wire.receive("""{"type":"session.created","session":{"type":"realtime"}}""")
        assertEquals(listOf(LiveFailure.SETUP), f.failures)
        val g = Fixture(); g.setup()
        for (invalid in listOf(ByteArray(0), ByteArray(1), ByteArray(3), ByteArray(6402))) assertFalse(g.wire.append(invalid))
        assertTrue(g.wire.append(ByteArray(640)))
        val event = g.sent.single()
        assertEquals("input_audio_buffer.append", event.getValue("type").jsonPrimitive.content)
        assertEquals(960, Base64.getDecoder().decode(event.getValue("audio").jsonPrimitive.content).size)
    }

    @Test fun resamplingIsSignedLittleEndianChunkIndependentAndClearsOnMute() {
        fun bytes(vararg samples: Int) = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            .apply { samples.forEach { putShort(it.toShort()) } }.array()
        val src = bytes(-32768, 32767, -10000, 10000, 0, 1)
        val whole = Mic16To24().convert(src)
        val r = Mic16To24()
        assertArrayEquals(whole, r.convert(src.copyOfRange(0, 2)) + r.convert(src.copyOfRange(2, 8)) + r.convert(src.copyOfRange(8, 12)))
        assertArrayEquals(bytes(-32768, -32768, (-32768 * 2 + 32767) / 3), whole.copyOfRange(0, 6))
        r.reset(); assertArrayEquals(Mic16To24().convert(src), r.convert(src))
        val f = Fixture(); f.setup(); f.speech("private"); f.wire.endAudioStream()
        assertEquals("input_audio_buffer.clear", f.sent.single().getValue("type").jsonPrimitive.content)
        assertFalse(f.wire.append(src)); f.finalInput("private"); assertEquals(1, f.sent.size)
        f.wire.receive("""{"type":"input_audio_buffer.cleared"}"""); assertTrue(f.wire.append(src))
        assertArrayEquals(whole, Base64.getDecoder().decode(f.sent.last().getValue("audio").jsonPrimitive.content))
    }

    @Test fun deltasAndFinalSnapshotsFormExactlyOneExchange() {
        val f = Fixture(); f.setup(); f.speech("i")
        f.wire.receive("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"i","delta":"ha"}""")
        f.wire.receive("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"i","delta":"ha"}""")
        assertEquals("haha", f.visible.currentUser); assertTrue(f.sent.isEmpty())
        f.finalInput("i", "haha!"); f.finalInput("i", "haha!")
        val create = f.sent.single().getValue("response").jsonObject
        assertEquals("none", create.getValue("conversation").jsonPrimitive.content)
        assertEquals("i", create.getValue("input").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
        f.created("r", "i"); f.pcm("r")
        f.wire.receive("""{"type":"response.output_audio_transcript.delta","response_id":"r","delta":"Yes."}""")
        f.wire.receive("""{"type":"response.output_audio_transcript.done","response_id":"r","transcript":"Yes."}""")
        f.done("r", "completed"); f.done("r", "completed")
        assertEquals(listOf(LiveExchange("haha!", "Yes.")), f.visible.visible)
        assertEquals(listOf("setup", "input:false", "input:false", "input:true", "output:false", "output:true", "done"), f.callbacks)
        assertArrayEquals(byteArrayOf(0, 0, -1, -1), f.audio.single())
    }

    @Test fun finalOnlyTranscriptWorksAndConflictingFinalCannotPoisonAnotherTurn() {
        val f = Fixture(); f.responding()
        f.wire.receive("""{"type":"response.output_audio_transcript.done","response_id":"r","transcript":"Thanks"}""")
        assertEquals(listOf(LiveExchange("hey", "Thanks")), f.visible.visible)
        val g = Fixture(); g.setup(); g.speech("i")
        g.wire.receive("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"i","delta":"tentative"}""")
        g.finalInput("i", "replacement")
        assertEquals(listOf(LiveFailure.FORMAT), g.failures)
        assertTrue(g.sent.isEmpty())
    }

    @Test fun bargeInStopsLocalPlaybackAndCancelsOnlyTheSupersededResponse() {
        val f = Fixture(); f.responding(); f.pcm("r"); f.speech("new")
        val cancel = f.sent.last()
        assertEquals("response.cancel", cancel.getValue("type").jsonPrimitive.content)
        assertEquals("r", cancel.getValue("response_id").jsonPrimitive.content)
        f.pcm("r"); f.done("r", "cancelled"); f.finalInput("i", "late transcript")
        assertEquals(1, f.audio.size); assertEquals("interrupt", f.callbacks.last())
        f.finalInput("new"); f.created("r2", "new"); f.pcm("r2"); f.done("r2", "completed")
        f.speech("again") // completed generation may still be in the local speaker queue
        assertEquals(listOf("interrupt", "done", "interrupt"), f.callbacks.filter { it == "done" || it == "interrupt" })
        assertTrue(f.failures.isEmpty())
    }

    @Test fun staleResponseCreationMalformedAudioAndServerToolsStayLocal() {
        val f = Fixture(); f.setup(); f.speech("first"); f.finalInput("first"); f.speech("second")
        f.created("old", "first"); f.pcm("old"); f.done("old", "completed")
        assertTrue(f.audio.isEmpty()); assertFalse("done" in f.callbacks)
        f.wire.receive("""{"type":"response.function_call_arguments.done","name":"notes_append","arguments":"{}"}""")
        f.finalInput("second"); f.created("current", "second"); f.pcm("current", "AA==")
        assertEquals(listOf(LiveFailure.FORMAT), f.failures)
        f.pcm("current"); assertTrue(f.audio.isEmpty()); assertFalse(f.wire.append(ByteArray(640)))
    }
}
