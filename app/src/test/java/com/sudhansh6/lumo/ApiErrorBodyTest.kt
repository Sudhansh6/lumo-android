package com.sudhansh6.lumo

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiErrorBodyTest {
    private val google503 = """{"error":{"code":503,"message":"[Test] The service is currently unavailable.","status":"UNAVAILABLE",
        "details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"SERVICE_DISABLED","domain":"googleapis.com"},
        {"@type":"type.googleapis.com/google.rpc.Help","links":[]}]}}"""

    @Test fun googleErrorBodyIsReadWhole() {
        val e = ApiErrorBody.parse(google503)!!
        assertEquals(503, e.code)
        assertEquals("UNAVAILABLE", e.status)
        assertEquals(listOf("SERVICE_DISABLED"), e.reasons)
        assertEquals(listOf("ErrorInfo", "Help"), e.types)
        assertEquals("UNAVAILABLE · SERVICE_DISABLED: [Test] The service is currently unavailable.", e.summary)
        // streamGenerateContent without alt=sse wraps it in an array.
        assertEquals(e.summary, ApiErrorBody.parse("[$google503]")!!.summary)
    }

    @Test fun stringCodesPlainTextAndJunk() {
        assertEquals("invalid_request: [Test] bad tool", ApiErrorBody.parse("""{"error":{"code":"invalid_request","message":"[Test] bad tool"}}""")!!.summary)
        assertEquals("[Test] Service Unavailable", ApiErrorBody.parse("[Test] Service Unavailable")!!.summary)
        assertNull(ApiErrorBody.parse("<html><body>[Test]</body></html>"))
        assertNull(ApiErrorBody.parse(""))
        assertTrue(ApiErrorBody.parse("""{"error":{"code":500,"message":"${"x".repeat(900)}"}}""")!!.summary.length <= ApiErrorBody.MAX)
    }

    @Test fun liveClosesUseTheSameParser() {
        assertEquals("INTERNAL: [Test] Internal error encountered.", ApiErrorBody.fromLiveClose(1011, "[Test] Internal error encountered.")!!.summary)
        assertEquals("UNAVAILABLE", ApiErrorBody.fromLiveClose(1013, "")!!.summary)
        assertEquals("UNAVAILABLE · SERVICE_DISABLED: [Test] The service is currently unavailable.", ApiErrorBody.fromLiveClose(1011, google503)!!.summary)
        assertNull(ApiErrorBody.fromLiveClose(1000, null))
    }

    @Test fun openAiWithoutCreditSaysSoPlainly() {
        val body = """{"error":{"message":"[Test] Your credit balance is exhausted.","type":"insufficient_quota","code":"credit_balance_exhausted"}}"""
        val http = AiErrors.http(AiProviderKind.OPENAI, 429, error = ApiErrorBody.parse(body))
        assertEquals(AiErrorKind.QUOTA, http.kind)
        assertEquals("OpenAI has no API credit left. Add credit at platform.openai.com → Billing.", http.message)
        // In-stream: response.failed with the same code.
        val parser = OpenAiStream.Parser("gpt-test")
        val failed = parser.event("response.failed", """{"type":"response.failed","response":{"error":{"code":"credit_balance_exhausted","message":"[Test] no credit"}}}""")
        assertEquals(AiErrors.OPENAI_NO_CREDIT, (failed.single() as AiDelta.Error).message)
        // Anything else keeps the provider's words, not "couldn't finish".
        val other = AiErrors.openAiStream(kotlinx.serialization.json.Json.parseToJsonElement("""{"code":"server_error","message":"[Test] boom"}""").jsonObject, "OpenAI couldn't finish the answer")
        assertEquals("OpenAI couldn't finish the answer: server_error: [Test] boom.", other.message)
    }

    @Test fun providerErrorsStayEphemeralAndStatusKeepsOnlyFixedMetadata() {
        val reports = mutableListOf<GeminiStatus.Result>()
        val lines = mutableListOf<CloudLine>()
        val error = GeminiClient.httpError(503, null, google503)
        val failed = runCatching {
            GeminiFailover.call(listOf("gemini-a", "gemini-b"), false, report = { reports += it }, now = { 1L }, sleep = { }, log = { lines += it }) { throw error }
        }.exceptionOrNull() as GeminiCallFailed
        assertEquals("Gemini: overloaded (503) — UNAVAILABLE · SERVICE_DISABLED: [Test] The service is currently unavailable.", failed.line)
        assertEquals("gemini-a 503 UNAVAILABLE → gemini-b 503 UNAVAILABLE", reports.last().chain)
        GeminiStatus.record(reports.last())
        assertEquals("gemini-a 503 → gemini-b 503", GeminiStatus.last.value?.chain)
        assertEquals("Gemini: overloaded (503)", GeminiStatus.last.value?.line)
        assertTrue(lines.all { it.detail == error.error!!.summary && it.status == 503 })
    }

    @Test fun probeIsMinimalOncePerModelAndTellsPayloadFromProject() {
        val body = GeminiProbe.body()
        assertEquals(setOf("contents"), body.keys) // no systemInstruction, tools, thinking or generationConfig
        assertTrue(body.toString().contains(GeminiProbe.PROMPT))
        assertTrue(GeminiProbe.claim("gemini-probe-test", now = 0L))
        assertFalse(GeminiProbe.claim("gemini-probe-test", now = 60_000L))
        assertTrue(GeminiProbe.claim("gemini-probe-test", now = GeminiProbe.GAP_MS))
        val logged = mutableListOf<CloudLine>()
        val ok = GeminiProbe.run("gemini-a", "test-key-not-real", post = { url, _, _ -> assertTrue(url.endsWith("/models/gemini-a:generateContent")); 200 to "{}" }, gate = { }, log = { logged += it })
        assertTrue(ok.ok)
        assertTrue(ok.verdict.contains("Lumo's full request triggers the error"))
        val same = GeminiProbe.run("gemini-a", "test-key-not-real", post = { _, _, _ -> 503 to google503 }, gate = { }, log = { logged += it })
        assertTrue(same.verdict.startsWith("Also failed on a (HTTP 503, UNAVAILABLE · SERVICE_DISABLED"))
        assertTrue(same.verdict.endsWith("not Lumo's request"))
        assertEquals(listOf("probe", "probe UNAVAILABLE · SERVICE_DISABLED: [Test] The service is currently unavailable."), logged.map { it.detail })
        val off = GeminiProbe.run("gemini-a", "k", post = { _, _, _ -> error("must not send") }, gate = { throw CloudRequestBlocked("off") }, log = { })
        assertFalse(off.ok)
    }

    @Test fun anEchoedKeyNeverReachesTheScreenOrTheLog() {
        val sent = "test-key-not-real-1234"
        val body = """{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"API key not valid: $sent (also AIzaTESTTESTTESTTESTTESTTEST and sk-TESTTESTTESTTESTTEST)"}}"""
        val e = GeminiClient.httpError(400, null, ApiErrorBody.withoutSecrets(body, listOf("Bearer $sent")))
        val said = e.error!!.summary
        assertFalse(said, sent in said || "AIzaTEST" in said || "sk-TEST" in said)
        assertTrue(said, said.contains("[key]"))
        val discovery = runCatching { GeminiClient.discoverGeminiModels(sent) { 400 to body } }.exceptionOrNull()!!.message!!
        assertFalse(discovery, sent in discovery || "AIzaTEST" in discovery)
        assertFalse(ApiErrorBody.fromLiveClose(1008, "bad key AIzaTESTTESTTESTTESTTESTTEST")!!.summary.contains("AIzaTEST"))
    }
}
