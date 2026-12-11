package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LiveWireTest {
    private class FakeSocket(private val wire: LiveWire) {
        val sent = mutableListOf<String>()
        fun open() = wire.open(sent::add) { LiveWire.setupMessage("models/gemini-3.8-live", JsonArray(emptyList()), JsonArray(emptyList())) }
        fun receive(message: String) = wire.receive(message)
        fun close(code: Int, reason: String) = wire.closed(code, reason)
    }

    @Test fun `fake socket setupComplete to server PCM to the AudioTrack write boundary`() {
        val write = CountDownLatch(1)
        var written = byteArrayOf()
        val errors = mutableListOf<Int>()
        val speaker = LiveSpeaker({}, {}, {}, errors::add) {
            object : LivePcmOutput {
                override fun write(bytes: ByteArray, offset: Int): Int {
                    written = bytes.copyOfRange(offset, bytes.size)
                    write.countDown()
                    return bytes.size - offset
                }
                override fun flush() = Unit
                override fun close() = Unit
            }
        }
        val stages = mutableListOf<LiveStage>()
        var state = SpeechConversationState.idle().step(SpeechConversationState.Event.StartOnline).state
        val epoch = state.socketEpoch
        var turns = 0
        val wire = LiveWire(object : GeminiLiveClient.Listener {
            override fun onSetupComplete() { state = state.step(SpeechConversationState.Event.SetupComplete(epoch)).state }
            override fun onAudio(data: ByteArray) {
                // Server VAD finds this turn even though the local meter never registered speech.
                state = state.step(SpeechConversationState.Event.ServerReplyStarted(epoch)).state
                assertTrue(state.acceptsReply(epoch, state.outputEpoch))
                assertTrue(speaker.play(data, state.outputEpoch))
            }
            override fun onTurnComplete() { turns++ }
        }) { stage, _, _, _ -> stages += stage }
        val socket = FakeSocket(wire)
        val packet = """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQACAA=="}}]},"turnComplete":true}}"""
        try {
            socket.open()
            val envelope = Json.parseToJsonElement(socket.sent.single()).jsonObject
            assertEquals(setOf("setup"), envelope.keys)
            val setup = envelope.getValue("setup").jsonObject
            assertEquals("models/gemini-3.8-live", setup.getValue("model").jsonPrimitive.content)
            val generation = setup.getValue("generationConfig").jsonObject
            assertEquals("AUDIO", generation.getValue("responseModalities").jsonArray.single().jsonPrimitive.content)
            assertEquals(setOf("activityHandling"), setup.getValue("realtimeInputConfig").jsonObject.keys)
            assertTrue("inputAudioTranscription" in setup && "outputAudioTranscription" in setup)
            socket.receive(packet)
            assertEquals(1L, write.count)
            socket.receive("""{"setupComplete":{}}""")
            assertTrue(wire.ready)
            wire.micFrameSent()
            socket.receive(packet)
            assertTrue(write.await(2, TimeUnit.SECONDS))
            assertArrayEquals(byteArrayOf(1, 0, 2, 0), written)
            assertTrue(errors.isEmpty())
            assertEquals(1, turns)
            assertEquals(listOf(LiveStage.SOCKET_OPEN, LiveStage.SETUP_SENT, LiveStage.SETUP_COMPLETE, LiveStage.MIC_FRAMES,
                LiveStage.AUDIO_CHUNKS, LiveStage.MIC_FRAMES, LiveStage.AUDIO_CHUNKS, LiveStage.TURN_COMPLETE), stages)
        } finally { speaker.shutdown() }
    }

    @Test fun `close code and reason surface a safe specific error and Retry without exposing reason text`() {
        var visible: LiveErrorUi? = null
        val stages = mutableListOf<Triple<LiveStage, Int?, LiveFailure?>>()
        val wire = LiveWire(object : GeminiLiveClient.Listener {
            override fun onFailure(failure: LiveFailure) { visible = visibleLiveError(failure, locked = false, starting = false) }
        }) { stage, _, code, reason -> stages += Triple(stage, code, reason) }
        val socket = FakeSocket(wire)
        socket.open()
        socket.close(1008, "Quota exceeded for private-project-123")
        socket.close(1000, "ignored")
        assertFalse(wire.ready)
        assertTrue(Triple(LiveStage.CLOSED, 1008, LiveFailure.QUOTA) in stages)
        assertEquals(LiveErrorUi("Gemini’s Live quota is exhausted.", "Retry"), visible)
        assertEquals(1, stages.count { it.first == LiveStage.FAILURE })
        assertNull(visibleLiveError(LiveFailure.QUOTA, locked = true, starting = false))
        assertEquals(LiveFailure.UNAVAILABLE, LiveFailure.server(503))
    }

    @Test fun `native list selects only names supporting bidi GenerateContent`() {
        val (ids, next) = LiveWire.modelPage("""{"models":[
            {"name":"models/gemini-pro","supportedGenerationMethods":["generateContent"]},
            {"name":"models/gemini-3.8-live","supportedGenerationMethods":["bidiGenerateContent"]},
            {"name":"models/gemini-native-audio","supportedGenerationMethods":["bidiGenerateContent"]}],"nextPageToken":"page2"}""")
        assertEquals(listOf("models/gemini-3.8-live", "models/gemini-native-audio"), ids)
        assertEquals("page2", next)
        assertEquals("models/gemini-3.8-live", LiveWire.selectModel(ids))
        assertEquals("models/gemini-native-audio", LiveWire.selectModel(ids.drop(1)))
        assertEquals("models/gemini-native-audio", LiveWire.selectModel(ids, "models/gemini-native-audio"))
        assertNull(LiveWire.selectModel(ids, "models/not-in-catalog"))
    }
}
