package com.sudhansh6.lumo

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One phone tool call in an answer: its line, and what it found (shown when the person taps the line). */
data class AskStep(val label: String, val detail: List<String> = emptyList())

/** Ask's agent loop: what a phone tool call shows the person, and what its result tells the model. */
internal object AskSteps {
    const val MAX_TOOL_ROUNDS = 3

    /** Unlike ordinary search hits, these must remain the terminal native reply with their action intact. */
    fun hasActionableSurface(result: AskTurn?): Boolean = result?.let { it.ui.isNotBlank() || it.cue != null } == true

    /** One visible line per tool call: the tool, its main argument, and how much it found. */
    fun label(request: JsonObject, result: AskTurn?): String {
        val id = (request["id"] as? JsonPrimitive)?.content.orEmpty()
        val args = request["args"] as? JsonObject
        // Every value the call was made with ("SFO · LAS · 2026-12-20"), not only the first.
        val main = args?.values?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotBlank) }?.joinToString(" · ")?.takeIf(String::isNotBlank)
        val found = result?.card?.rows?.size?.let { "$it result${if (it == 1) "" else "s"}" } ?: if (hasActionableSurface(result)) "shown" else if (result?.text.isNullOrBlank()) "nothing found" else "done"
        return listOfNotNull(id.replace('_', ' ').replaceFirstChar { it.uppercase() }, main?.let { "“${it.take(40)}”" }, found).joinToString(" · ")
    }

    /** The line plus the result as the person would read it: the reply's first lines and up to eight result rows. */
    fun step(request: JsonObject, result: AskTurn?): AskStep = AskStep(label(request, result), buildList {
        result?.text?.lineSequence()?.map(String::trim)?.filter(String::isNotBlank)?.take(3)?.forEach { add(clip(it, 160)) }
        result?.card?.rows.orEmpty().take(8).forEach { add(clip(listOf(it.title, it.source).filter(String::isNotBlank).joinToString(" · "), 120)) }
    })

    private fun clip(text: String, max: Int) = if (text.length <= max) text else text.take(max).substringBeforeLast(' ').trimEnd(',', '·', ' ') + "…"

    /** The read result for the model, through the privacy guard; withheld text never leaves the phone. */
    suspend fun output(context: Context, callId: String, result: AskTurn?): AiMessage.ToolResult {
        val text = buildString {
            result?.text?.takeIf(String::isNotBlank)?.let { appendLine(it) }
            result?.card?.rows.orEmpty().take(8).forEach { appendLine("- ${it.title}${if (it.source.isBlank()) "" else " (${it.source})"}") }
        }.trim().ifBlank { "No results." }
        val guard = SemanticPrivacyGuard.forRequest(context)
        val approved = guard.inspect(text, sources = setOf(CloudSource.ASK)).cloudAllow()
            ?: guard.inspect("Withheld on this phone by the privacy guard.").cloudAllow()
        return AiMessage.ToolResult(callId, IntentAgent.tool.name, buildJsonObject { put("result", approved?.value.orEmpty()) }, approved)
    }
}
