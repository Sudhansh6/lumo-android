package com.sudhansh6.lumo

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader

/**
 * One streaming interface for every cloud model (docs/INTERFACE.md "AI providers"). Ask and the Orchestrator use only
 * this; OpenRouter ZDR is the active text/decisions transport. Direct text implementations are gated off. Thought
 * summaries arrive as [AiDelta.Thought], separate from answer [AiDelta.Text]; tool calls arrive whole, after their
 * argument deltas were buffered. A stream ends with exactly one [AiDelta.Done] or [AiDelta.Error].
 */
internal interface AiProvider {
    val kind: AiProviderKind
    fun stream(request: AiRequest): Flow<AiDelta>
    /** Optional capability. Only OpenRouter ZDR implements it; null means unavailable and callers abstain. */
    suspend fun decide(state: GuardedText, questions: JsonObject, sources: Set<CloudSource>): JsonObject? = null
}

enum class AiProviderKind(val label: String, val destination: String) {
    GEMINI("Gemini", "Google Gemini API (generativelanguage.googleapis.com)"),
    OPENAI("OpenAI", "OpenAI API (api.openai.com)"),
    OPENROUTER("OpenRouter", "OpenRouter · zero data retention (openrouter.ai)");

    val bit: Int get() = 1 shl ordinal
    val supportsLive: Boolean get() = this != OPENROUTER
}

/** Reasoning effort, weakest first. OpenAI sends [wire] as reasoning.effort; Gemini maps it ([GeminiStream.thinkingConfig]). Settings offers per model only what it supports ([ReasoningChoices]). */
enum class ThinkingLevel(val wire: String, val label: String) {
    NONE("none", "None"), MINIMAL("minimal", "Minimal"), LOW("low", "Low"), MEDIUM("medium", "Medium"), HIGH("high", "High"), XHIGH("xhigh", "Extra high")
}

internal data class AiTool(val name: String, val description: String, val parameters: JsonObject)

internal sealed interface AiMessage {
    /** Only privacy-approved text crosses to a provider. */
    data class User(val text: GuardedText) : AiMessage
    /** A previous model turn; [replay] is the provider's own output (Gemini parts with thoughtSignature, OpenAI output items), sent back unchanged. */
    data class Model(val text: String, val replay: JsonArray? = null, val provider: AiProviderKind? = null) : AiMessage
    /** [approved]: the privacy-checked text [output] was built from; without it the result never leaves the phone. */
    data class ToolResult(val callId: String, val name: String, val output: JsonObject, val approved: GuardedText? = null) : AiMessage
}

internal data class AiRequest(
    val model: String,
    val system: String,
    val messages: List<AiMessage>,
    val tools: List<AiTool> = emptyList(),
    val thinking: ThinkingLevel = ThinkingLevel.LOW,
    val sources: Set<CloudSource> = setOf(CloudSource.ASK),
    /** The reply must be one JSON object (Home's view): Gemini responseMimeType, OpenAI text.format json_object. */
    val json: Boolean = false,
    /** Device-local only; neither wire encoder serializes this. */
    val tag: UsageTag = UsageTag()
) {
    val automatic: Boolean get() = CloudRequestGate.requiresAutomaticRoute(sources) ||
        tag.origin in setOf(UsageOrigin.HOME, UsageOrigin.PROACTIVE, UsageOrigin.BACKGROUND)
}

@kotlinx.serialization.Serializable
internal data class AiUsage(val promptTokens: Int? = null, val outputTokens: Int? = null, val thoughtTokens: Int? = null, val totalTokens: Int? = null,
    val cachedTokens: Int? = null, val cacheWriteTokens: Int? = null, val cost: Double? = null) {
    companion object {
        private fun JsonObject?.number(key: String) = (this?.get(key) as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
        fun gemini(obj: JsonObject?, previous: AiUsage = AiUsage()) = AiUsage(obj.number("promptTokenCount") ?: previous.promptTokens,
            obj.number("candidatesTokenCount") ?: obj.number("responseTokenCount") ?: previous.outputTokens, obj.number("thoughtsTokenCount") ?: previous.thoughtTokens,
            obj.number("totalTokenCount") ?: previous.totalTokens, obj.number("cachedContentTokenCount") ?: previous.cachedTokens)
        fun openAi(obj: JsonObject?) = AiUsage(obj.number("input_tokens"), obj.number("output_tokens"),
            (obj?.get("output_tokens_details") as? JsonObject).number("reasoning_tokens"), obj.number("total_tokens"),
            (obj?.get("input_tokens_details") as? JsonObject).number("cached_tokens"), (obj?.get("input_tokens_details") as? JsonObject).number("cache_write_tokens"), obj.cost())
        fun compatibility(obj: JsonObject?) = AiUsage(obj.number("prompt_tokens") ?: obj.number("input_tokens"), obj.number("completion_tokens") ?: obj.number("output_tokens"),
            ((obj?.get("completion_tokens_details") ?: obj?.get("output_tokens_details")) as? JsonObject).number("reasoning_tokens"), obj.number("total_tokens"),
            ((obj?.get("prompt_tokens_details") ?: obj?.get("input_tokens_details")) as? JsonObject).number("cached_tokens"),
            ((obj?.get("prompt_tokens_details") ?: obj?.get("input_tokens_details")) as? JsonObject).number("cache_write_tokens"), obj.cost())
        private fun JsonObject?.cost() = (this?.get("cost") as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 }
    }
}

internal enum class AiErrorKind { AUTH, QUOTA, BAD_REQUEST, SERVER, NETWORK, BLOCKED, PROVIDER_BLOCKED, MALFORMED }

internal sealed interface AiDelta {
    /** A new thought-summary section begins (OpenAI reasoning_summary_part.added; a bold Gemini heading). */
    data object ThoughtBreak : AiDelta
    data class Thought(val text: String) : AiDelta
    data class Text(val text: String) : AiDelta
    /** One quiet line the surface shows as-is, e.g. "OpenAI: rate-limited (HTTP 429). Trying Gemini." */
    data class Notice(val text: String, val allow: AiProviderKind? = null) : AiDelta
    data class ToolCall(val callId: String, val name: String, val arguments: JsonObject) : AiDelta
    data class Done(val model: String, val usage: AiUsage, val replay: JsonArray, val latencyMs: Long = 0) : AiDelta
    /** [status] is the HTTP status when there was one; [message] is a fixed, user-readable line (never a key or body). */
    /** [provider]: set on PROVIDER_BLOCKED, the provider one tap on Allow would add to Cloud AI's consent. */
    data class Error(val kind: AiErrorKind, val status: Int? = null, val message: String, val provider: AiProviderKind? = null) : AiDelta
}

internal object AiErrors {
    const val OPENAI_NO_CREDIT = "OpenAI has no API credit left. Add credit at platform.openai.com → Billing."

    fun http(provider: AiProviderKind, status: Int, dailyQuota: Boolean = false, error: ApiErrorBody? = null): AiDelta.Error =
        if (provider == AiProviderKind.OPENROUTER) when (status) {
            402 -> AiDelta.Error(AiErrorKind.QUOTA, status, "Add OpenRouter credits. The API account has no credit left (HTTP 402).")
            404 -> AiDelta.Error(AiErrorKind.BAD_REQUEST, status, "This model has no zero-retention endpoint — pick another")
            else -> base(provider, status, dailyQuota)
        }
        else if (error?.noCredit == true) AiDelta.Error(AiErrorKind.QUOTA, status, OPENAI_NO_CREDIT)
        else if (provider == AiProviderKind.GEMINI && "API_KEY_INVALID" in error?.reasons.orEmpty()) base(provider, 401, false).copy(status = status)
            .let { e -> e.copy(message = e.message.replace("(HTTP 401)", "(HTTP $status)")) }
        else base(provider, status, dailyQuota) // A provider error may echo prompt/response text; never persist or display it.

    /** OpenAI's in-stream failure (response.failed / error event): no credit is plain; otherwise its code and message. */
    fun openAiStream(error: JsonObject?, prefix: String): AiDelta.Error {
        val parsed = error?.let { ApiErrorBody.parse(buildJsonObject { put("error", it) }.toString()) }
        if (parsed?.noCredit == true) return AiDelta.Error(AiErrorKind.QUOTA, null, OPENAI_NO_CREDIT)
        return AiDelta.Error(AiErrorKind.SERVER, null, prefix + (parsed?.summary?.let { ": $it" } ?: "") + ".")
    }

    private fun base(provider: AiProviderKind, status: Int, dailyQuota: Boolean): AiDelta.Error = when (status) {
        403 -> if (provider == AiProviderKind.GEMINI) AiDelta.Error(AiErrorKind.AUTH, status, "Gemini: ${GeminiStatus.ACCESS_DENIED_LINE}.")
            else AiDelta.Error(AiErrorKind.AUTH, status, "${provider.label} rejected the API key (HTTP $status). Check it in Settings → AI.")
        401 -> AiDelta.Error(AiErrorKind.AUTH, status, "${provider.label} rejected the API key (HTTP $status). Check it in Settings → AI.")
        429 -> AiDelta.Error(AiErrorKind.QUOTA, status, if (dailyQuota) "${provider.label}'s daily quota is used up (HTTP 429). Try again tomorrow."
            else "${provider.label} is rate-limiting requests (HTTP 429). Try again in a minute.")
        400, 404, 422 -> AiDelta.Error(AiErrorKind.BAD_REQUEST, status, "${provider.label} couldn't use this request or model (HTTP $status). Check the model in Settings → AI.")
        in 500..599 -> AiDelta.Error(AiErrorKind.SERVER, status, "${provider.label} had a server error (HTTP $status). Try again.")
        else -> AiDelta.Error(AiErrorKind.SERVER, status, "${provider.label} request failed (HTTP $status).")
    }
    fun network(provider: AiProviderKind) = AiDelta.Error(AiErrorKind.NETWORK, null, "Couldn't reach ${provider.label}. Check the connection and try again.")
    fun broken(provider: AiProviderKind) = AiDelta.Error(AiErrorKind.NETWORK, null, "The connection to ${provider.label} dropped mid-answer.")
    fun malformed(provider: AiProviderKind) = AiDelta.Error(AiErrorKind.MALFORMED, null, "${provider.label} sent a reply Lumo couldn't read.")
}

/** Server-sent events: `event:`/`data:` lines, multi-line data joined by "\n", dispatched on a blank line; `:` comments ignored. */
internal class SseReader(private val onEvent: (event: String?, data: String) -> Unit) {
    private var event: String? = null
    private val data = StringBuilder()
    private var hasData = false

    fun line(raw: String) {
        val line = raw.removeSuffix("\r")
        when {
            line.isEmpty() -> dispatch()
            line.startsWith(":") -> Unit
            else -> {
                val field = line.substringBefore(':')
                val value = if (':' in line) line.substringAfter(':').removePrefix(" ") else ""
                when (field) {
                    "event" -> event = value
                    "data" -> { if (hasData) data.append('\n'); data.append(value); hasData = true }
                }
            }
        }
    }

    fun end() = dispatch()

    fun readAll(reader: BufferedReader) {
        while (true) { line(reader.readLine() ?: break) }
        end()
    }

    private fun dispatch() {
        if (hasData) onEvent(event, data.toString())
        event = null; data.setLength(0); hasData = false
    }
}

private val aiJson = Json { ignoreUnknownKeys = true; isLenient = true }

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull

/** Gemini native API (v1beta streamGenerateContent?alt=sse): request body and per-frame parser. Pure. */
internal object GeminiStream {
    fun url(model: String) = "https://generativelanguage.googleapis.com/v1beta/models/$model:streamGenerateContent?alt=sse"

    /** Gemini 3+ takes thinkingLevel; 2.5 only thinkingBudget (−1 = dynamic). */
    fun thinkingConfig(model: String, level: ThinkingLevel): JsonObject = buildJsonObject {
        put("includeThoughts", true)
        if (Regex("""gemini-2\.5""").containsMatchIn(model)) put("thinkingBudget", geminiBudget(level))
        else put("thinkingLevel", when (level) { ThinkingLevel.NONE -> "minimal"; ThinkingLevel.XHIGH -> "high"; else -> level.wire })
    }

    /** Gemini 2.5's token budget per level (0 = off, −1 = dynamic). */
    fun geminiBudget(level: ThinkingLevel): Int = when (level) {
        ThinkingLevel.NONE -> 0
        ThinkingLevel.MINIMAL -> 512
        ThinkingLevel.LOW -> 1024
        ThinkingLevel.MEDIUM -> 8192
        ThinkingLevel.HIGH -> -1
        ThinkingLevel.XHIGH -> 24576
    }

    fun body(request: AiRequest): JsonObject = buildJsonObject {
        put("systemInstruction", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", request.system) }) }) })
        put("contents", buildJsonArray {
            request.messages.forEach { message ->
                when (message) {
                    is AiMessage.User -> add(content("user", buildJsonArray { add(buildJsonObject { put("text", message.text.value) }) }))
                    is AiMessage.Model -> add(content("model", message.replay?.takeIf { message.provider == AiProviderKind.GEMINI && it.isNotEmpty() }
                        ?: buildJsonArray { add(buildJsonObject { put("text", message.text) }) }))
                    is AiMessage.ToolResult -> add(content("user", buildJsonArray {
                        add(buildJsonObject { put("functionResponse", buildJsonObject { put("id", message.callId); put("name", message.name); put("response", message.output) }) })
                    }))
                }
            }
        })
        if (request.tools.isNotEmpty()) put("tools", buildJsonArray {
            add(buildJsonObject { put("functionDeclarations", buildJsonArray {
                request.tools.forEach { tool -> add(buildJsonObject { put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters) }) }
            }) })
        })
        put("generationConfig", buildJsonObject {
            put("thinkingConfig", thinkingConfig(request.model, request.thinking))
            if (request.json) put("responseMimeType", "application/json")
        })
    }

    private fun content(role: String, parts: JsonArray) = buildJsonObject { put("role", role); put("parts", parts) }

    /** Each SSE `data:` frame is a whole GenerateContentResponse; parts are kept verbatim (thoughtSignature included) for replay. */
    class Parser(private val model: String) {
        private val replay = mutableListOf<JsonElement>()
        var usage = AiUsage()
            private set
        private var ended = false
        private var malformed = false
        private var blocked: String? = null

        fun frame(data: String): List<AiDelta> {
            val root = runCatching { aiJson.parseToJsonElement(data).obj() }.getOrNull() ?: run { malformed = true; return emptyList() }
            root["usageMetadata"].obj()?.let { usage = AiUsage.gemini(it, usage) }
            if (root["error"] != null) malformed = true
            root["promptFeedback"].obj()?.get("blockReason").str()?.let { blocked = it }
            val candidate = root["candidates"].arr()?.firstOrNull().obj() ?: return emptyList()
            if (candidate["finishReason"].str()?.let { it.isNotBlank() && it != "FINISH_REASON_UNSPECIFIED" } == true) ended = true
            candidate["finishReason"].str()?.takeIf { it in setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII") }?.let { blocked = it }
            val parts = candidate["content"].obj()?.get("parts").arr() ?: return emptyList()
            return parts.mapNotNull { element ->
                val part = element.obj() ?: return@mapNotNull null
                replay += part
                val text = part["text"].str()
                val call = part["functionCall"].obj()
                when {
                    call != null -> AiDelta.ToolCall(call["id"].str() ?: call["name"].str().orEmpty(), call["name"].str().orEmpty(), call["args"].obj() ?: JsonObject(emptyMap()))
                    text != null && (part["thought"] as? JsonPrimitive)?.booleanOrNull == true -> AiDelta.Thought(text)
                    text != null -> AiDelta.Text(text)
                    else -> null
                }
            }
        }

        fun finish(latencyMs: Long): AiDelta =
            if (blocked != null && replay.none { it.obj()?.get("text") != null && it.obj()?.get("thought") == null })
                AiDelta.Error(AiErrorKind.PROVIDER_BLOCKED, null, "Gemini declined to answer this one.")
            else if (malformed) AiErrors.malformed(AiProviderKind.GEMINI)
            else if (!ended) AiErrors.broken(AiProviderKind.GEMINI)
            else AiDelta.Done(model, usage, JsonArray(replay), latencyMs)
    }
}

/** OpenRouter's only request encoder. All callers inherit ZDR; no switch can weaken it. */
internal object OpenRouterStream {
    const val URL = "https://openrouter.ai/api/v1/chat/completions"
    const val DECISIONS_URL = "https://openrouter.ai/api/alpha/decisions"
    // Never set provider.order: OpenRouter's automatic sticky routing keeps provider caches warm.
    private fun policy() = buildJsonObject { put("zdr", true); put("data_collection", "deny") }
    fun body(request: AiRequest): JsonObject = buildJsonObject {
        put("model", request.model)
        put("stream", true)
        put("store", false)
        put("stream_options", buildJsonObject { put("include_usage", true) })
        put("provider", policy())
        put("reasoning", buildJsonObject { put("effort", request.thinking.wire) })
        if (request.json) put("response_format", buildJsonObject { put("type", "json_object") })
        put("messages", buildJsonArray {
            add(buildJsonObject { put("role", "system"); put("content", request.system) })
            request.messages.forEach { message ->
                add(buildJsonObject {
                    when (message) {
                        is AiMessage.User -> { put("role", "user"); put("content", message.text.value) }
                        is AiMessage.Model -> {
                            put("role", "assistant"); put("content", message.text)
                            message.replay?.takeIf { message.provider == AiProviderKind.OPENROUTER && it.isNotEmpty() }?.let { put("tool_calls", it) }
                        }
                        is AiMessage.ToolResult -> { put("role", "tool"); put("tool_call_id", message.callId); put("content", message.output.toString()) }
                    }
                })
            }
        })
        if (request.tools.isNotEmpty()) put("tools", buildJsonArray {
            request.tools.forEach { tool -> add(buildJsonObject {
                put("type", "function")
                put("function", buildJsonObject { put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters) })
            }) }
        })
    }

    /** Questions are the validated skill schema: noul; choice with a criteria object; score with an ordered array. */
    fun decisionsBody(model: String, state: GuardedText, questions: JsonObject): JsonObject = buildJsonObject {
        put("model", model)
        put("provider", policy())
        put("state", state.value)
        put("questions", questions)
    }

    fun decisions(body: String): JsonObject = aiJson.parseToJsonElement(body).jsonObject.also {
        require(it["answers"] is JsonObject) // Skills owns typed answers; keep their recorded envelope intact.
    }

    class Parser(private val model: String) {
        private class Call(var id: String = "", var name: String = "", val arguments: StringBuilder = StringBuilder())
        private val calls = sortedMapOf<Int, Call>()
        private var complete = false
        private var error: AiDelta.Error? = null
        var usage = AiUsage()
            private set

        fun frame(data: String): List<AiDelta> {
            if (data == "[DONE]") { complete = true; return emptyList() }
            val root = runCatching { aiJson.parseToJsonElement(data).jsonObject }.getOrNull()
                ?: return emptyList<AiDelta>().also { error = AiErrors.malformed(AiProviderKind.OPENROUTER) }
            root["error"].obj()?.let {
                val code = it["code"]?.jsonPrimitive?.intOrNull ?: 500
                error = AiErrors.http(AiProviderKind.OPENROUTER, code)
                return emptyList()
            }
            root["usage"].obj()?.let { usage = AiUsage.compatibility(it) }
            val choice = root["choices"].arr()?.firstOrNull().obj() ?: return emptyList()
            if (choice["finish_reason"].str() != null) complete = true
            val delta = choice["delta"].obj() ?: return emptyList()
            return buildList {
                delta["content"].str()?.let { add(AiDelta.Text(it)) }
                delta["reasoning"].str()?.let { add(AiDelta.Thought(it)) }
                delta["tool_calls"].arr()?.forEach { item ->
                    val part = item.obj() ?: return@forEach
                    val index = part["index"]?.jsonPrimitive?.intOrNull ?: return@forEach
                    val call = calls.getOrPut(index) { Call() }
                    part["id"].str()?.let { call.id = it }
                    part["function"].obj()?.let { function ->
                        function["name"].str()?.let { call.name += it }
                        function["arguments"].str()?.let { call.arguments.append(it) }
                    }
                }
            }
        }

        fun finish(): List<AiDelta> {
            error?.let { return listOf(it) }
            if (!complete) return listOf(AiErrors.broken(AiProviderKind.OPENROUTER))
            val tools = calls.values.map { call ->
                val arguments = runCatching { aiJson.parseToJsonElement(call.arguments.toString()).jsonObject }.getOrNull()
                    ?: return listOf(AiErrors.malformed(AiProviderKind.OPENROUTER))
                AiDelta.ToolCall(call.id, call.name, arguments)
            }
            // The assistant turn's tool calls, so a tool result can follow it (chat-completions needs both).
            val replay = JsonArray(calls.values.map { call -> buildJsonObject {
                put("id", call.id); put("type", "function")
                put("function", buildJsonObject { put("name", call.name); put("arguments", call.arguments.toString()) })
            } })
            return tools + AiDelta.Done(model, usage, replay)
        }
    }
}

/** Restores only on the phone, after wire parsing. Handles placeholders split across SSE chunks. */
internal class AnswerRestorer(private val messages: List<AiMessage>, private val jsonResponse: Boolean = false) {
    private val pendingText = StringBuilder()
    private val pendingThought = StringBuilder()
    private fun restore(value: String, jsonEscaped: Boolean) = messages.filterIsInstance<AiMessage.User>().fold(value) { text, message -> message.text.restore(text, jsonEscaped) }
    private fun text(value: String, pending: StringBuilder, flush: Boolean = false, jsonEscaped: Boolean = false): String {
        pending.append(value)
        val open = pending.lastIndexOf("[")
        val end = if (!flush && open >= 0 && pending.indexOf("]", open) < 0 && pending.length - open <= 20) open else pending.length
        return restore(pending.substring(0, end), jsonEscaped).also { pending.delete(0, end) }
    }
    private fun json(element: JsonElement): JsonElement = messages.filterIsInstance<AiMessage.User>().fold(element) { value, message -> message.text.restore(value) }
    fun apply(delta: AiDelta): List<AiDelta> = when (delta) {
        is AiDelta.Text -> listOfNotNull(text(delta.text, pendingText, jsonEscaped = jsonResponse).takeIf(String::isNotEmpty)?.let(AiDelta::Text))
        is AiDelta.Thought -> listOfNotNull(text(delta.text, pendingThought).takeIf(String::isNotEmpty)?.let(AiDelta::Thought))
        is AiDelta.ToolCall -> listOf(delta.copy(arguments = json(delta.arguments).jsonObject))
        is AiDelta.Done, is AiDelta.Error -> buildList {
            text("", pendingText, flush = true, jsonEscaped = jsonResponse).takeIf(String::isNotEmpty)?.let { add(AiDelta.Text(it)) }
            text("", pendingThought, true).takeIf(String::isNotEmpty)?.let { add(AiDelta.Thought(it)) }
            add(delta)
        }
        else -> listOf(delta)
    }
}

/** OpenAI Responses API (POST /v1/responses, stream: true, store: false): request body and event parser. Pure. */
internal object OpenAiStream {
    const val URL = "https://api.openai.com/v1/responses"

    fun body(request: AiRequest): JsonObject = buildJsonObject {
        put("model", request.model)
        put("instructions", request.system)
        put("stream", true)
        put("store", false)
        put("reasoning", buildJsonObject { put("effort", request.thinking.wire); put("summary", "auto") })
        if (request.json) put("text", buildJsonObject { put("format", buildJsonObject { put("type", "json_object") }) })
        // store=false: the encrypted reasoning items come back so a tool loop can pass them in again.
        put("include", buildJsonArray { add(JsonPrimitive("reasoning.encrypted_content")) })
        put("input", buildJsonArray {
            request.messages.forEach { message ->
                when (message) {
                    is AiMessage.User -> add(buildJsonObject {
                        put("role", "user")
                        put("content", buildJsonArray { add(buildJsonObject { put("type", "input_text"); put("text", message.text.value) }) })
                    })
                    is AiMessage.Model -> {
                        val items = message.replay?.takeIf { message.provider == AiProviderKind.OPENAI && it.isNotEmpty() }
                        if (items != null) items.forEach { add(it) } else add(buildJsonObject {
                            put("role", "assistant")
                            put("content", buildJsonArray { add(buildJsonObject { put("type", "output_text"); put("text", message.text) }) })
                        })
                    }
                    is AiMessage.ToolResult -> add(buildJsonObject {
                        put("type", "function_call_output"); put("call_id", message.callId)
                        put("output", aiJson.encodeToString(JsonObject.serializer(), message.output))
                    })
                }
            }
        })
        if (request.tools.isNotEmpty()) put("tools", buildJsonArray {
            request.tools.forEach { tool -> add(buildJsonObject {
                put("type", "function"); put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters)
            }) }
        })
    }

    class Parser(private val fallbackModel: String) {
        private class Call(val callId: String, val name: String, val args: StringBuilder = StringBuilder())
        private val calls = mutableMapOf<String, Call>()
        private val replay = mutableListOf<JsonElement>()
        private var thoughtParts = 0
        private var finished: AiDelta? = null

        val terminal: AiDelta? get() = finished
        var usage = AiUsage()
            private set

        fun event(type: String?, data: String): List<AiDelta> {
            if (data == "[DONE]") return emptyList()
            val root = runCatching { aiJson.parseToJsonElement(data).obj() }.getOrNull() ?: return listOf(AiErrors.malformed(AiProviderKind.OPENAI).also { finished = it })
            if (finished is AiDelta.Error) return emptyList()
            root["response"].obj()?.get("usage").obj()?.let { usage = AiUsage.openAi(it) }
            return when (type ?: root["type"].str()) {
                "response.reasoning_summary_part.added" -> if (thoughtParts++ > 0) listOf(AiDelta.ThoughtBreak) else emptyList()
                "response.reasoning_summary_text.delta" -> listOfNotNull(root["delta"].str()?.let(AiDelta::Thought))
                "response.output_text.delta" -> listOfNotNull(root["delta"].str()?.let(AiDelta::Text))
                "response.output_item.added" -> {
                    val item = root["item"].obj()
                    if (item?.get("type").str() == "function_call") {
                        val id = item?.get("id").str() ?: root["output_index"].str().orEmpty()
                        calls[id] = Call(item?.get("call_id").str().orEmpty(), item?.get("name").str().orEmpty())
                    }
                    emptyList()
                }
                "response.function_call_arguments.delta" -> { calls[root["item_id"].str()]?.args?.append(root["delta"].str().orEmpty()); emptyList() }
                "response.function_call_arguments.done" -> {
                    val call = calls.remove(root["item_id"].str()) ?: return emptyList()
                    val raw = root["arguments"].str() ?: call.args.toString()
                    val args = runCatching { aiJson.parseToJsonElement(raw).obj() }.getOrNull() ?: return listOf(AiErrors.malformed(AiProviderKind.OPENAI).also { finished = it })
                    listOf(AiDelta.ToolCall(call.callId, call.name, args))
                }
                "response.output_item.done" -> { root["item"]?.let { replay += it }; emptyList() }
                "response.completed" -> {
                    val response = root["response"].obj()
                    listOf(AiDelta.Done(response?.get("model").str() ?: fallbackModel, usage, JsonArray(replay)).also { finished = it })
                }
                "response.failed", "response.incomplete" -> {
                    val error = root["response"].obj()?.get("error").obj()
                    listOf(AiErrors.openAiStream(error, "OpenAI couldn't finish the answer").also { finished = it })
                }
                "error" -> listOf(AiErrors.openAiStream((root["error"].obj() ?: root), "OpenAI reported an error").also { finished = it })
                else -> emptyList()
            }
        }
    }
}
