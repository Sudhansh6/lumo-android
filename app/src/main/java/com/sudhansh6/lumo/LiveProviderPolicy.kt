package com.sudhansh6.lumo

/** Live never uses the ordered Ask/Home route. A saved choice is not a microphone grant. */
internal object LiveProviderPolicy {
    fun selected(saved: String?): AiProviderKind? = if (saved == null) AiProviderKind.GEMINI
        else AiProviderKind.entries.firstOrNull { it.name == saved && it.supportsLive }

    fun microphoneKey(kind: AiProviderKind): String = when (kind) {
        AiProviderKind.GEMINI -> "live_microphone" // Preserve the original Gemini-only grant.
        AiProviderKind.OPENAI -> "openai_live_microphone"
        AiProviderKind.OPENROUTER -> error("OpenRouter does not support Live voice")
    }

    fun allowed(kind: AiProviderKind, selected: AiProviderKind?, consent: CloudConsent, grant: (String) -> Boolean) =
        kind.supportsLive && kind == selected && consent.allowsLive(kind) && grant(microphoneKey(kind))

    /** Do not give the OpenAI transport Gemini's key, other settings, or require a text model. */
    fun config(kind: AiProviderKind, settings: AiSettings): LumoConfig? = when (kind) {
        AiProviderKind.OPENROUTER -> null
        AiProviderKind.GEMINI -> if (settings.baseUrl.isBlank() || settings.apiKey.isBlank() || settings.model.isBlank()) null
            else LumoConfig(settings.baseUrl, settings.apiKey.trim(), settings.model, settings.transcribeModel, settings)
        AiProviderKind.OPENAI -> settings.openAiKey.trim().takeIf { it.isNotEmpty() }?.let { key ->
            LumoConfig(ProviderPresets.baseUrl("OpenAI"), "", "", settings = AiSettings(openAiKey = key))
        }
    }
}

/** Identity binds a grant and a key to a single session, even across a quick switch away and back. */
internal class LiveRoute(val provider: AiProviderKind, val config: LumoConfig) {
    inline fun active(current: Boolean, screenAvailable: () -> Boolean, granted: () -> Boolean): Boolean =
        current && (provider != AiProviderKind.OPENAI || screenAvailable()) && granted()

    inline fun <T> transport(gemini: () -> T, openAi: () -> T): T = when (provider) {
        AiProviderKind.GEMINI -> gemini()
        AiProviderKind.OPENAI -> openAi()
        AiProviderKind.OPENROUTER -> error("OpenRouter does not support Live voice")
    }
}
