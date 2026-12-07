package com.sudhansh6.lumo

import kotlin.math.abs

/**
 * Which reasoning efforts a model takes, so Settings offers only those (pure, tested). OpenAI's effort
 * (reasoning.effort) varies by family; Gemini 3+ takes a thinking level and Gemini 2.5 a token budget.
 * Unknown models get the common Low/Medium/High.
 */
internal object ReasoningChoices {
    private val COMMON = listOf(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH)
    private val gpt = Regex("""^(?:gpt-)(\d+)(?:\.(\d+))?""")

    fun forModel(kind: AiProviderKind, model: String): List<ThinkingLevel> {
        val id = model.trim().lowercase().substringAfterLast('/')
        return when (kind) {
            AiProviderKind.OPENAI -> openAi(id)
            AiProviderKind.OPENROUTER -> if (model.startsWith("openai/")) openAi(id) else COMMON
            AiProviderKind.GEMINI -> gemini(id)
        }
    }

    private fun openAi(id: String): List<ThinkingLevel> {
        if (id.isEmpty()) return COMMON
        if (Regex("""^o\d""").containsMatchIn(id)) return COMMON // o1, o3, o4-mini
        if (id.startsWith("gpt-4") || id.startsWith("gpt-3") || id.startsWith("chatgpt-")) return emptyList() // no reasoning
        val match = gpt.find(id) ?: return COMMON
        val major = match.groupValues[1].toInt()
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        val pro = Regex("""-pro\b""").containsMatchIn(id)
        return when {
            major < 5 -> emptyList()
            major == 5 && minor == 0 -> if (pro) listOf(ThinkingLevel.HIGH) else listOf(ThinkingLevel.MINIMAL) + COMMON
            major == 5 && minor == 1 && !id.contains("max") -> listOf(ThinkingLevel.NONE) + COMMON
            pro -> listOf(ThinkingLevel.MEDIUM, ThinkingLevel.HIGH, ThinkingLevel.XHIGH)
            else -> listOf(ThinkingLevel.NONE) + COMMON + ThinkingLevel.XHIGH // 5.1 codex-max, 5.2 and later
        }
    }

    private fun gemini(id: String): List<ThinkingLevel> = when {
        id.contains("gemini-2.5-pro") -> COMMON // can't turn thinking off
        id.contains("gemini-2.5") -> listOf(ThinkingLevel.NONE) + COMMON
        id.contains("flash") -> listOf(ThinkingLevel.MINIMAL) + COMMON // 3+ Flash
        else -> listOf(ThinkingLevel.LOW, ThinkingLevel.HIGH) // 3+ Pro and the rest
    }

    /** [current] if [choices] has it, else the nearest (ties go lower); [current] itself when the model takes none. */
    fun coerce(choices: List<ThinkingLevel>, current: ThinkingLevel): ThinkingLevel =
        if (choices.isEmpty() || current in choices) current
        else choices.minWith(compareBy<ThinkingLevel> { abs(it.ordinal - current.ordinal) }.thenBy { it.ordinal })

    /** What the picker says: Gemini 2.5 is a budget, the rest are named efforts. */
    fun label(kind: AiProviderKind, model: String, level: ThinkingLevel): String =
        if (kind == AiProviderKind.GEMINI && model.contains("gemini-2.5")) when (level) {
            ThinkingLevel.NONE -> "Off"
            ThinkingLevel.HIGH -> "Dynamic"
            else -> "${level.label} \u00b7 ${GeminiStream.geminiBudget(level) / 1024}k tokens".replace(" \u00b7 0k", " \u00b7 512")
        } else level.label

    /** The picker's name for the setting. */
    fun title(kind: AiProviderKind): String = if (kind == AiProviderKind.GEMINI) "Thinking" else "Reasoning effort"
}
