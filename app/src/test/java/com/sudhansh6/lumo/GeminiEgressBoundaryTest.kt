package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.time.ZonedDateTime

class GeminiEgressBoundaryTest {
    @Test fun restOnlyExposesGuardedModelInputs() {
        val type = GuardedText::class.java
        val rest = GeminiClient::class.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }
        val generate = rest.single { it.name == "generate" }
        assertEquals(listOf(type, type), generate.parameterTypes.drop(1).take(2))
        val home = rest.single { it.name.startsWith("generateHome") }
        assertEquals(type, home.parameterTypes[1])
        val edit = rest.single { it.name.startsWith("generateInterface") }
        assertEquals(type, edit.parameterTypes[2])
        val embed = rest.single { it.name.startsWith("embed") }
        assertEquals(type, embed.parameterTypes[2])
        assertFalse(rest.any { it.name.startsWith("transcribe") })
        assertFalse(GuardedText::class.java.constructors.any { !it.isSynthetic })
    }

    @Test fun redactedCapabilitiesCrossOnlyOpenRouterAndRestoreLocally() {
        val raw = "[Test] Ana Diaz: PNR ABC12D; +1 555 0100"
        val mask = PrivacyPatterns.Redaction(listOf("Ana Diaz"))
        val value = mask.redact(raw, requireNotNull(mask.find(raw)))
        val ctor = GuardedText::class.java.declaredConstructors.first { it.parameterCount == 2 }.apply { isAccessible = true }
        val text = ctor.newInstance(value, PrivacyVerdict.REDACT) as GuardedText
        GuardedText::class.java.getDeclaredField("redaction").apply { isAccessible = true }.set(text, mask)
        assertEquals(text, PrivacyAssessment(PrivacyVerdict.REDACT, egress = text).cloudAllow())
        val sources = setOf(CloudSource.NOTIFICATIONS)
        val gate = CloudRequestGate({ CloudConsent(true, sources, AiProviderKind.entries.toSet()) })
        gate.requireApprovedMessages(listOf(AiMessage.User(text)))
        assertEquals(value, gate.request(sources, AiProviderKind.OPENROUTER) { text.value })
        assertEquals("automatic_provider_required", assertThrows(CloudRequestBlocked::class.java) {
            gate.request(sources, AiProviderKind.OPENAI) { error("must stay local") }
        }.status)
        assertEquals(raw, text.restore(value))
        assertEquals("GuardedText", text.toString())
        val restore = AnswerRestorer(listOf(AiMessage.User(text)))
        assertTrue(restore.apply(AiDelta.Text("[na")).isEmpty())
        val restored = restore.apply(AiDelta.Text("me1] [co")) + restore.apply(AiDelta.Text("de]"))
        assertEquals("Ana Diaz ABC12D", restored.filterIsInstance<AiDelta.Text>().joinToString("") { it.text })
    }

    @Test fun liveDoesNotExposeRawTextAudioOrJsonSends() {
        val sends = GeminiLiveClient::class.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && it.name.startsWith("send") }
        assertEquals(setOf("sendText"), sends.map { it.name }.toSet())
        assertEquals(GuardedText::class.java, sends.single().parameterTypes.last())
        val live = GeminiLiveClient::class.java
        val session = LiveMicrophoneConsent::class.java
        assertTrue(live.declaredConstructors.all { session in it.parameterTypes })
        assertFalse(session.constructors.any { !it.isSynthetic })
        for (name in listOf("endAudioStream", "sendPcm16", "sendToolResponse")) {
            assertTrue(live.declaredMethods.single { it.name.startsWith(name) }.isSynthetic)
        }
    }

    @Test fun denyingTheNewestAskTurnCannotFallBackToOlderHistory() = runBlocking {
        val inspected = mutableListOf<String>()
        val result = AskProtocol.guardedPrompt(
            listOf(AskTurn(1, AskRole.USER, "Earlier", directlySubmitted = true), AskTurn(2, AskRole.LUMO, "Previous reply"),
                AskTurn(3, AskRole.USER, "Latest", directlySubmitted = true)),
            ZonedDateTime.parse("2026-11-19T09:30:00+05:30")
        ) { text -> inspected.add(text); null }
        assertNull(result)
        assertEquals(listOf("Latest"), inspected)
    }

    @Test fun askConsentDoesNotCoverAppSeedsOrAssistantOutput() {
        val direct = AskTurn(1, AskRole.USER, "Earlier", directlySubmitted = true)
        val seed = AskTurn(2, AskRole.USER, "Synthetic calendar subject")
        val localReply = AskTurn(3, AskRole.LUMO, "Synthetic note content")
        val latest = AskTurn(4, AskRole.USER, "Latest", directlySubmitted = true)
        assertEquals(listOf(direct, latest), AskProtocol.cloudUserTurns(listOf(direct, seed, localReply, latest)))
        assertTrue(AskProtocol.cloudUserTurns(listOf(direct, seed)).isEmpty())
    }

    @Test fun currentConversationKeepsEarlierDirectQuestionsAndTheFullNewQuestion() {
        val ordinary = (1L..7L).map { AskTurn(it, AskRole.USER, "[Test] message $it", directlySubmitted = true) }
        val private = AskTurn(8, AskRole.USER, "[Test] private follow-up", localOnly = true, directlySubmitted = true)
        val latest = AskTurn(9, AskRole.USER, "[Test] current question", directlySubmitted = true)
        assertEquals(ordinary + latest, AskProtocol.cloudUserTurns(ordinary + private + latest))
        val request = AskProtocol.cloudConversation("Today", ordinary.map { it.text }, latest.text, 3000).orEmpty()
        assertTrue(request.indexOf("message 1") < request.indexOf("message 7"))
        assertTrue(request.endsWith(latest.text))
        assertNull(AskProtocol.cloudConversation("Today", emptyList(), "q".repeat(3000), 3000))
    }

    @Test fun nonUserOrIncompleteLatestTurnCannotBuildCloudHistory() {
        val direct = AskTurn(1, AskRole.USER, "Earlier", directlySubmitted = true)
        assertTrue(AskProtocol.cloudUserTurns(listOf(direct, direct.copy(state = AskTurnState.PENDING))).isEmpty())
        assertTrue(AskProtocol.cloudUserTurns(listOf(direct, direct.copy(role = AskRole.LUMO))).isEmpty())
    }

    @Test fun modelDiscoveryRejectsUnencryptedAndCredentialBearingUrls() {
        for (url in listOf("http://127.0.0.1:1/v1", "https://synthetic-user@127.0.0.1:1/v1")) {
            val error = assertThrows(IllegalArgumentException::class.java) { GeminiClient.discoverModels(url, "synthetic") }
            assertTrue(error.message.orEmpty().contains("HTTPS"))
        }
    }
}
