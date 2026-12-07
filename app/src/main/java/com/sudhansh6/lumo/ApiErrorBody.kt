package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * A provider's own error body, parsed — shared by Gemini (generateContent, Interactions, models list), Gemini Live
 * (T: [fromLiveClose]) and OpenAI. Google: `{"error":{"code":503,"status":"UNAVAILABLE","message":…,"details":[{"@type":…,
 * "reason":…}]}}` (sometimes wrapped in an array); Interactions/OpenAI: a string `code` ("invalid_request",
 * "credit_balance_exhausted") and `type`. Only the provider's words are kept — never the request — and capped.
 */
data class ApiErrorBody(
    val code: Int? = null,
    /** google.rpc status ("UNAVAILABLE", "FAILED_PRECONDITION") or a string code ("credit_balance_exhausted"). */
    val status: String? = null,
    val message: String? = null,
    /** details[].reason (ErrorInfo: "API_KEY_INVALID", "SERVICE_DISABLED", …) and OpenAI's `type`. */
    val reasons: List<String> = emptyList(),
    /** details[].@type short names ("ErrorInfo", "RetryInfo", "QuotaFailure", "Help"). */
    val types: List<String> = emptyList()
) {
    /** "UNAVAILABLE · SERVICE_DISABLED: Generative Language API has not been used…" — verbatim, one line, ≤ [MAX]. */
    val summary: String
        get() = listOfNotNull(status, reasons.firstOrNull { it != status }).joinToString(" · ")
            .let { head -> listOf(head, message.orEmpty()).filter(String::isNotEmpty).joinToString(": ") }
            .take(MAX)

    /** OpenAI's account has no API credit (not a bug, nothing to retry). */
    val noCredit: Boolean
        get() = listOfNotNull(status, *reasons.toTypedArray()).any { it in NO_CREDIT }

    companion object {
        const val MAX = 200
        private val NO_CREDIT = setOf("credit_balance_exhausted", "insufficient_quota", "billing_hard_limit_reached", "billing_not_active")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun parse(body: String?): ApiErrorBody? {
            if (body.isNullOrBlank()) return null
            val root = runCatching { json.parseToJsonElement(redact(body.take(32_768))) }.getOrNull() ?: return plain(redact(body))
            val error = when (root) {
                is JsonArray -> (root.firstOrNull() as? JsonObject)?.get("error")
                is JsonObject -> root["error"] ?: root
                else -> null
            } as? JsonObject ?: return null
            val codeField = error["code"] as? JsonPrimitive
            val details = (error["details"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val parsed = ApiErrorBody(
                code = codeField?.intOrNull,
                status = error.text("status") ?: codeField?.takeIf { it.isString }?.content,
                message = error.text("message")?.let(::oneLine),
                reasons = (details.mapNotNull { it.text("reason") } + listOfNotNull(error.text("type"))).distinct(),
                types = details.mapNotNull { it.text("@type")?.substringAfterLast('.')?.substringAfterLast('/') }.distinct()
            )
            return parsed.takeIf { it.status != null || it.message != null || it.code != null }
        }

        /**
         * Gemini Live (T): a WebSocket close carries the same error as text — a JSON body or Google's plain reason
         * ("Service is currently unavailable."). 1011 (internal) / 1013 (try again later) read as UNAVAILABLE.
         */
        fun fromLiveClose(closeCode: Int, reason: String?): ApiErrorBody? {
            val closeStatus = when (closeCode) { 1008 -> "POLICY_VIOLATION"; 1011 -> "INTERNAL"; 1013 -> "UNAVAILABLE"; else -> null }
            val text = reason?.trim().orEmpty()
            if (text.startsWith("{") || text.startsWith("[")) parse(text)?.let { return if (it.status == null) it.copy(status = closeStatus) else it }
            return ApiErrorBody(status = closeStatus, message = oneLine(redact(text)).takeIf(String::isNotEmpty)).takeIf { it.status != null || it.message != null }
        }

        /**
         * Keys never reach the screen or the log, even if a provider echoes one: the caller strips the exact key it
         * sent ([withoutSecrets]); this also masks anything shaped like a Google (AIza…) or OpenAI (sk-…) key.
         */
        fun redact(text: String): String = text.replace(KEY_SHAPES, "[key]")
        fun withoutSecrets(body: String, secrets: Collection<String>): String =
            secrets.map { it.removePrefix("Bearer ").trim() }.filter { it.length >= 8 }.fold(body) { acc, secret -> acc.replace(secret, "[key]") }
        private val KEY_SHAPES = Regex("""AIza[0-9A-Za-z_\-]{20,}|sk-[A-Za-z0-9_\-]{16,}""")

        private fun plain(body: String) = oneLine(body).takeIf { it.isNotEmpty() && !it.startsWith("<") }?.let { ApiErrorBody(message = it.take(MAX)) }
        private fun oneLine(text: String) = text.replace(Regex("\\s+"), " ").trim().take(MAX)
        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
        private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
    }
}
