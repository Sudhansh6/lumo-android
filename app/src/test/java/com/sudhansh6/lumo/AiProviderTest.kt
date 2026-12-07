package com.sudhansh6.lumo

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Fake SSE servers replaying recorded-shape streams; all content is invented test data. */
class AiProviderTest {
    private val json = Json
    private val routes = java.util.concurrent.ConcurrentHashMap<String, (java.io.OutputStream) -> Unit>()
    private val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val base get() = "http://127.0.0.1:${socket.localPort}"
    private val lastBody = AtomicReference<String>()
    private val lastHeaders = AtomicReference<Map<String, String>>()
    private val gate = CloudRequestGate({ CloudConsent(true, setOf(CloudSource.ASK), AiProviderKind.entries.toSet()) })

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    client.use { c ->
                        val input = c.getInputStream().buffered()
                        fun line(): String { val b = StringBuilder(); while (true) { val ch = input.read(); if (ch < 0 || ch == '\n'.code) break; if (ch != '\r'.code) b.append(ch.toChar()) }; return b.toString() }
                        val path = line().split(" ").getOrElse(1) { "/" }
                        val headers = generateSequence { line().takeIf { it.isNotEmpty() } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                        val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { var n = 0; while (n < it.size) { val r = input.read(it, n, it.size - n); if (r < 0) break; n += r } }
                        lastHeaders.set(headers); lastBody.set(String(body))
                        val route = routes.entries.firstOrNull { path.startsWith(it.key) }?.value
                        val out = c.getOutputStream()
                        if (route == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); return@use }
                        route(out)
                    }
                }
            }
        }
    }

    @After fun stop() = socket.close()

    private fun guarded(text: String, redaction: PrivacyPatterns.Redaction? = null): GuardedText {
        val verdict = if (redaction == null) PrivacyVerdict.ALLOW else PrivacyVerdict.REDACT
        val ctor = GuardedText::class.java.declaredConstructors.first { it.parameterCount == 2 }
        ctor.isAccessible = true
        return (ctor.newInstance(text, verdict) as GuardedText).also { guarded ->
            GuardedText::class.java.getDeclaredField("redaction").apply { isAccessible = true }.set(guarded, redaction)
        }
    }

    private fun serve(path: String, status: Int = 200, chunks: List<String>, holdOpenMs: Long = 0, closed: CountDownLatch? = null) {
        routes[path] = { out ->
            try {
                val type = if (status == 200) "text/event-stream" else "application/json"
                out.write("HTTP/1.1 $status X\r\nContent-Type: $type\r\nConnection: close\r\n\r\n".toByteArray()); out.flush()
                chunks.forEach { out.write(it.toByteArray()); out.flush() }
                if (holdOpenMs > 0) {
                    val until = System.currentTimeMillis() + holdOpenMs
                    while (System.currentTimeMillis() < until) { Thread.sleep(50); out.write(": keep-alive\n\n".toByteArray()); out.flush() }
                }
            } catch (_: java.io.IOException) { closed?.countDown() }
        }
    }

    private val logged = java.util.concurrent.CopyOnWriteArrayList<CloudLine>()
    private fun gemini() = GeminiProvider({ "  test-key-not-real\n" }, gate, endpoint = { "$base/gemini/$it" }, admit = { models, _, call -> call(models.first()) }, log = { logged += it })
    private fun openAi() = OpenAiProvider({ "test-key-not-real" }, gate, endpoint = "$base/openai", log = { logged += it })
    private fun ask(text: String, tools: List<AiTool> = emptyList()) = AiRequest("gemini-3.8-flash", "[Test] system", listOf(AiMessage.User(guarded(text))), tools)

    private val geminiFrames = listOf(
        """{"candidates":[{"content":{"role":"model","parts":[{"text":"**Checking the zone**\nTokyo is UTC+9.","thought":true}]}}]}""",
        """{"candidates":[{"content":{"role":"model","parts":[{"text":"It's 9:30 PM ","thoughtSignature":"c2lnLTE="}]}}]}""",
        """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"show_card","args":{"header":"[Test] Times","rows":[]}},"thoughtSignature":"c2lnLTI="}]}}]}""",
        """{"candidates":[{"content":{"role":"model","parts":[{"text":"in Tokyo."}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":8,"thoughtsTokenCount":40}}"""
    ).map { "data: $it\r\n\r\n" }

    @Test fun openRouterRequestAndUsageContractKeepsZdrAndAutomaticCaching() = runBlocking {
        for (sources in listOf(setOf(CloudSource.ASK), setOf(CloudSource.NOTIFICATIONS), setOf(CloudSource.MAIL), setOf(CloudSource.CALENDAR))) {
            val body = OpenRouterStream.body(ask("[Test] question").copy(model = "openai/gpt-6-luna", sources = sources, thinking = ThinkingLevel.HIGH))
            assertEquals(buildJsonObject { put("zdr", true); put("data_collection", "deny") }, body["provider"])
            assertTrue("order" !in body.getValue("provider").jsonObject)
            assertTrue("cache_control" !in body.toString())
            assertEquals(JsonPrimitive(false), body["store"])
            assertEquals("high", body["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
            assertEquals(JsonPrimitive(false), OpenAiStream.body(ask("[Test] direct question"))["store"])
        }
        val questions = Json.parseToJsonElement("""{
            "needs_action":{"type":"noul","instructions":"[Test] Does this need action?"},
            "kind":{"type":"choice","instructions":"[Test] Pick a kind","criteria":{"important_mail":"[Test] Important mail"}},
            "urgency":{"type":"score","instructions":"[Test] How urgent?","criteria":["[Test] Low","[Test] High"]}}
        """).jsonObject
        val state = guarded("[Test] state")
        val body = OpenRouterStream.decisionsBody("typesafe/jev-1.14", state, questions)
        assertEquals(buildJsonObject { put("zdr", true); put("data_collection", "deny") }, body["provider"])
        assertEquals(JsonPrimitive("[Test] state"), body["state"])
        assertTrue("order" !in body.getValue("provider").jsonObject)
        assertTrue(body.getValue("questions").jsonObject.getValue("kind").jsonObject["criteria"] is JsonObject)
        assertTrue(body.getValue("questions").jsonObject.getValue("urgency").jsonObject["criteria"] is JsonArray)
        assertEquals(null, openAi().decide(state, questions, setOf(CloudSource.NOTIFICATIONS)))
        assertEquals(null, AiRouter.decisions(AiSettings()))
        assertEquals(null, OpenRouterProvider({ "[Test] key" }, CloudRequestGate({ CloudConsent() }), log = {}).decide(state, questions, setOf(CloudSource.NOTIFICATIONS)))
        val usage = AiUsage.compatibility(Json.parseToJsonElement("""{"prompt_tokens":100,"completion_tokens":5,"prompt_tokens_details":{"cached_tokens":80,"cache_write_tokens":10},"cost":0.000018}""").jsonObject)
        assertEquals(AiUsage(100, 5, cachedTokens = 80, cacheWriteTokens = 10, cost = 0.000018), usage)
        assertEquals(80, AiUsage.openAi(Json.parseToJsonElement("""{"input_tokens":100,"input_tokens_details":{"cached_tokens":80}}""").jsonObject).cachedTokens)
        assertEquals(listOf("test/strict"), OpenRouterModels.parse("""{"data":[{"model_id":"test/safety","safety_retention":true},{"model_id":"test/strict","safety_retention":false},{"model_id":"meta/muse-ember","safety_retention":false}]}"""))
        assertTrue(AiErrors.http(AiProviderKind.OPENROUTER, 402).message.contains("Add OpenRouter credits"))
        val missing = AiErrors.http(AiProviderKind.OPENROUTER, 404)
        assertEquals("This model has no zero-retention endpoint — pick another", missing.message)
        OpenRouterStatus.record(missing)
        OpenRouterStatus.recordDecision(AiDelta.Done("[Test] decisions", AiUsage(), JsonArray(emptyList())))
        assertEquals(missing.message, OpenRouterStatus.last.value)
        assertEquals("Last request completed with zero data retention.", OpenRouterStatus.decisions.value)
        OpenRouterStatus.record(AiDelta.Done("[Test] generation", AiUsage(), JsonArray(emptyList())))
    }

    @Test fun openRouterStreamsRestoreOnThePhoneIncludingSplitTokensAndToolArguments() = runBlocking {
        val raw = "[Test] Ana Diaz PNR ABC12D"
        val mask = PrivacyPatterns.Redaction(listOf("Ana Diaz"))
        val prompt = guarded(mask.redact(raw, requireNotNull(mask.find(raw))), mask)
        serve("/router", chunks = listOf(
            "data: {\"choices\":[{\"delta\":{\"content\":\"[name\"}}]}\n\n",
            "data: {\"choices\":[{\"delta\":{\"content\":\"1] has [code]\"}}]}\n\n",
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"test-call\",\"function\":{\"name\":\"show_card\",\"arguments\":\"{\\\"header\\\":\\\"[name1]\\\",\\\"rows\\\":[]}\"}}]},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":4}}\n\n",
            "data: [DONE]\n\n"
        ))
        val provider = OpenRouterProvider({ "[Test] fake-key" }, gate, "$base/router", { logged += it })
        val out = provider.stream(AiRequest("openai/gpt-6.2-sol", "[Test] system", listOf(AiMessage.User(prompt)))).toList()
        assertEquals("Ana Diaz has ABC12D", out.filterIsInstance<AiDelta.Text>().joinToString("") { it.text })
        assertEquals("Ana Diaz", out.filterIsInstance<AiDelta.ToolCall>().single().arguments["header"]!!.jsonPrimitive.content)
        assertEquals(AiUsage(10, 4), (out.last() as AiDelta.Done).usage)
        val body = Json.parseToJsonElement(lastBody.get()).jsonObject
        assertEquals(JsonPrimitive(true), body["provider"]!!.jsonObject["zdr"])
        assertTrue("Ana Diaz" !in lastBody.get() && "ABC12D" !in lastBody.get())
    }

    @Test fun neitherProviderSendsUnreviewedToolResultsOrModelReplay() = runBlocking {
        for (provider in listOf(OpenRouterProvider({ "[Test] key" }, gate, "$base/router", { logged += it }))) {
            val request = ask("[Test] approved question")
            val unsafe = listOf(
                AiMessage.ToolResult("call", "search", buildJsonObject { put("note", "[Test] local note") }),
                AiMessage.Model("[Test] local answer")
            )
            for (message in unsafe) {
                val delta = provider.stream(request.copy(messages = request.messages + message)).toList().single() as AiDelta.Error
                assertEquals(AiErrorKind.BLOCKED, delta.kind)
                assertEquals(null, lastBody.get())
            }
        }
    }

    @Test fun geminiReplaysSignedPartsAndToolResultsUnchanged() {
        val replay = JsonArray(listOf(buildJsonObject { put("functionCall", buildJsonObject { put("name", "show_card") }); put("thoughtSignature", "c2lnLTI=") }))
        val body = GeminiStream.body(AiRequest("gemini-3.8-flash", "s", listOf(
            AiMessage.User(guarded("[Test] q")), AiMessage.Model("", replay, AiProviderKind.GEMINI),
            AiMessage.ToolResult("show_card", "show_card", buildJsonObject { put("shown", true) }))))
        val contents = body["contents"]!!.jsonArray
        assertEquals(replay, contents[1].jsonObject["parts"])
        assertEquals("show_card", contents[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        // Gemini 2.5 takes a budget, not a level.
        assertTrue("thinkingBudget" in GeminiStream.thinkingConfig("gemini-2.5-flash", ThinkingLevel.LOW))
    }

    @Test fun cancelDisconnectsTheHttpCall() = runBlocking {
        val last = ModelAnalytics.book.state.value.calls.maxOfOrNull { it.id } ?: 0
        val closed = CountDownLatch(1)
        serve("/router", chunks = listOf(
            "data: {\"choices\":[{\"delta\":{\"reasoning\":\"[Test] Checking\"}}]}\n\n",
            "data: {\"choices\":[{\"delta\":{\"content\":\"It's 9:30 PM \"}}]}\n\n"
        ), holdOpenMs = 10_000, closed = closed)
        val first = withTimeout(5_000) { OpenRouterProvider({ "[Test] key" }, gate, "$base/router", { logged += it }).stream(ask("[Test] hi")).take(2).toList() }
        assertEquals(AiDelta.Text("It's 9:30 PM "), first[1])
        assertTrue("server saw the socket close", closed.await(3, TimeUnit.SECONDS))
        val row = ModelAnalytics.book.state.value.calls.single { it.id > last }
        assertEquals(CallOutcome.STOPPED, row.outcome); assertNullUsage(row.usage)
    }

    @Test fun consentOffSendsNothing() = runBlocking {
        val before = ModelAnalytics.book.state.value.calls
        serve("/gemini", chunks = geminiFrames)
        val off = GeminiProvider({ "k" }, CloudRequestGate({ CloudConsent(false) }), endpoint = { "$base/gemini/$it" }, admit = { m, _, c -> c(m.first()) }, log = { logged += it })
        assertEquals(AiErrorKind.BLOCKED, (off.stream(ask("[Test] hi")).first() as AiDelta.Error).kind)
        assertEquals(null, lastBody.get())
        assertEquals(before, ModelAnalytics.book.state.value.calls)
    }

    private fun assertNullUsage(usage: AiUsage) = assertEquals(AiUsage(), usage)

    @Test fun openAiReplaysReasoningItemsAndSendsFunctionCallOutput() {
        val items = JsonArray(listOf(buildJsonObject { put("type", "reasoning"); put("encrypted_content", "ZW5j") }))
        val input = OpenAiStream.body(AiRequest("luna-test", "s", listOf(AiMessage.User(guarded("[Test] q")),
            AiMessage.Model("", items, AiProviderKind.OPENAI), AiMessage.ToolResult("call_1", "show_card", buildJsonObject { put("shown", true) }))))["input"]!!.jsonArray
        assertEquals(items[0], input[1])
        assertEquals("function_call_output", input[2].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("call_1", input[2].jsonObject["call_id"]!!.jsonPrimitive.content)
    }

    @Test fun sseJoinsMultilineDataAndIgnoresComments() {
        val seen = mutableListOf<Pair<String?, String>>()
        val sse = SseReader { e, d -> seen += e to d }
        listOf(": hello", "event: a", "data: 1", "data: 2", "", "data: [DONE]", "").forEach(sse::line)
        assertEquals(listOf("a" to "1\n2", null to "[DONE]"), seen)
    }

    @Test fun askReducerShowsThinkingThenStreamsTextAndCard() {
        var turn = AskTurn(1, AskRole.LUMO, "", state = AskTurnState.PENDING)
        turn = AskStreamReducer.apply(turn, AiDelta.Thought("**Checking the zone**\nTokyo is UTC+9."))
        assertEquals(AskTurnState.STREAMING, turn.state)
        assertEquals("Checking the zone", AskStreamReducer.liveThought(turn.thinking))
        turn = AskStreamReducer.apply(turn, AiDelta.Text("It's 9:30 PM "))
        turn = AskStreamReducer.apply(turn, AiDelta.Text("in Tokyo."))
        assertTrue(turn.thinkingDone)
        turn = AskStreamReducer.apply(turn, AiDelta.ToolCall("c", "show_ui", Json.parseToJsonElement(
            """{"program":"root = Stack([Group([Row(\"[Test] Tokyo\", \"UTC+9\")])])"}""").jsonObject))
        turn = AskStreamReducer.apply(turn, AiDelta.Done("m", AiUsage(), JsonArray(emptyList())))
        assertEquals(AskTurnState.DONE, turn.state)
        assertEquals("It's 9:30 PM in Tokyo.", turn.text)
        assertTrue(turn.ui.startsWith("root = Stack"))
        val failed = AskStreamReducer.apply(turn.copy(state = AskTurnState.STREAMING), AiDelta.Error(AiErrorKind.AUTH, 401, "Gemini rejected the API key (HTTP 401)."))
        assertEquals(AskTurnState.FAILED, failed.state)
        assertEquals("Gemini rejected the API key (HTTP 401).", failed.error)
        assertEquals(null, AskStreamReducer.stopped(AskTurn(2, AskRole.LUMO, "", state = AskTurnState.PENDING)))
        assertTrue(AskStreamReducer.stopped(turn.copy(state = AskTurnState.STREAMING))!!.stopped)
    }

    @Test fun hydrogenBodyIsTheNativeShape() {
        val body = GeminiStream.body(AiRequest("gemini-4-hydrogen", "[Test] system", listOf(AiMessage.User(guarded("[Test] hi"))), listOf(AskTools.showUi), ThinkingLevel.LOW))
        assertEquals(setOf("systemInstruction", "contents", "tools", "generationConfig"), body.keys)
        val thinking = (body["generationConfig"] as JsonObject)["thinkingConfig"] as JsonObject
        assertEquals("low", thinking["thinkingLevel"]!!.jsonPrimitive.content)
        assertEquals(null, thinking["thinkingBudget"])
        val tool = (((body["tools"] as JsonArray)[0] as JsonObject)["functionDeclarations"] as JsonArray)[0] as JsonObject
        assertEquals("show_ui", tool["name"]!!.jsonPrimitive.content)
        assertTrue("small request", body.toString().length < 4_000)
        assertEquals("component prompt appears once in system", 1, AskTools.SYSTEM.split(OPENUI_PROMPT).size - 1)
    }


}
